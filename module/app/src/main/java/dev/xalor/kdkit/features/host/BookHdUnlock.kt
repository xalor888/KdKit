package dev.xalor.kdkit.features.host

import dev.xalor.kdkit.HostMap
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.RateLimit
import dev.xalor.kdkit.util.Xp

/**
 * 书籍（答案）图片页的 **HD 特权判定**与**购买弹窗**。
 *
 * ### 判定链（`work/apktool_out_7120/smali_classes5/zg/o.smali`，逐行）
 *
 * ```smali
 * a()Z   : 读 HDPrivilegePreference.HAS_HD_PRIVILEGE          # 本地偏好
 * c()Z   : dj.b.w() || a()                                    # 服务端 vip 字段或本地特权
 * d()Z   : e() && c()      （e() 是 `const/4 v0,0x1; return v0`，恒真）
 * f(String)Z : 读 HD_PRIVILEGE_BUY_DIALOG_SHOW_INFO 里"今天还弹不弹"
 * ```
 *
 * `BookDetailsPictureBrowseLimitFragment`（源码名，R8 后类名 `n`）只在 `c()` 为假时被调起；
 * `BookDetailsPictureBrowseFragment` / `$c` 里所有 `cmpl-float` 与"要不要弹购买窗"也都走这两个方法。
 *
 * ⇒ 最干净的钩点：`c()` 恒 true（等价"有 HD 特权"）、`f(String)` 恒 false（不再弹购买窗）。
 * **不改服务端返回**：如果服务端下发的就是低清/带水印图，这里拿到的仍是那一张。
 *
 * 类名三侧：7.10.2/1860 `qi.p0` → 6.21.11~7.11.2 `oi.p0` → 7.12.0 `zg.o`（`HostMap` id `book.hdPrivilege`）。
 */
object BookHdUnlock : SwitchFeature(
    id = "book_hd_unlock",
    title = "书籍高清解锁",
    summary = "书籍图片页按「有 HD 特权」处理，不再弹高清购买窗；服务端鉴权不变",
    category = Category.HOST,
    defaultOn = false,
    hot = true,
) {
    private const val GATE = "qi.p0"    // 7.10.2/1860 的类名；另外两套由 HostMap 翻译

    override fun install() {
        var n = 0
        if (Xp.hook(GATE, "c", gate = id, onBefore = {
                it.result = true
                note("hd")
            })
        ) n++
        if (Xp.hook(GATE, "f", String::class.java, gate = id, onBefore = {
                it.result = false
                note("buyDialog")
            })
        ) n++
        // 缩放上限是另一条链（`to/c.b = 5.0f`），单独一个开关，见 BookZoomUnlock。
        KdLog.i("BookHdUnlock installed ($n hooks, side=${HostMap.side()})")
    }

    private fun note(where: String) {
        if (!RateLimit.firstN("bookhd.$where", 5)) return
        KdLog.i("BookHdUnlock: $where forced")
        Capture.append("BOOKHD $where forced")
    }
}

/**
 * 书籍图片页的**自由放大**：把全局缩放上限 `to/c.b`（7.10.2/1860 `cn.c`，7112 `an.c`）
 * 从写死的 `5.0f` 抬到 [MAX_ZOOM]。
 *
 * 证据：`to/c.<clinit>` 里 `const/high16 v0, 0x40a00000`（=5.0f）写进 `b:F`；
 * `BookDetailCompleteTouchImageView.<init>(Context)` 用 `sget to/c.b` 赋给 `zoomMax`；
 * `BookDetailsPictureBrowseFragment` 的 4 处 `cmpl-float` 也直接读它。
 *
 * 做法：在 `<clinit>` **之后**把静态字段改写（onAfter），不碰任何调用点。
 */
object BookZoomUnlock : SwitchFeature(
    id = "book_zoom_unlock",
    title = "书籍自由放大",
    summary = "把书籍图片页的缩放上限从 5x 放宽到 12x",
    category = Category.HOST,
    defaultOn = false,
    hot = true,
) {
    private const val VIEW = "com.kuaiduizuoye.scan.activity.scan.widget.BookDetailCompleteTouchImageView"
    private const val MAX_ZOOM = 12.0f

    override fun install() {
        // `<clinit>` 不能用 findAndHookMethod 挂（2026-12-06 真机：`NoSuchMethodException:
        // to.c.<clinit>: no overload matched`）。改成在**视图构造完之后**改实例字段：
        // `BookDetailCompleteTouchImageView.<init>(Context)` 里 `sget to/c.b → iput zoomMax`，
        // 三个构造器（Context / Context+AttributeSet / 三参）都会写这个字段，钩它们更可靠。
        val ctx = Xp.clazzOrNull("android.content.Context")
        if (ctx == null) {
            KdLog.w("BookZoomUnlock: Context class unavailable")
            return
        }
        var n = 0
        if (Xp.hookCtor(VIEW, ctx, gate = id, onAfter = { p -> apply(p.thisObject) })) n++
        if (Xp.hookCtor(VIEW, ctx, android.util.AttributeSet::class.java, gate = id, onAfter = { p -> apply(p.thisObject) })) n++
        if (n == 0) KdLog.w("BookZoomUnlock: no constructor hooked") else KdLog.i("BookZoomUnlock installed ($n hooks)")
    }

    private fun apply(view: Any?) {
        val v = view ?: return
        runCatching {
            val f = v.javaClass.getDeclaredField("zoomMax").also { it.isAccessible = true }
            val before = f.getFloat(v)
            if (before >= MAX_ZOOM) return
            f.setFloat(v, MAX_ZOOM)
            if (RateLimit.firstN("bookzoom", 5)) {
                KdLog.i("BookZoomUnlock: zoomMax $before -> $MAX_ZOOM")
                Capture.append("BOOKZOOM $before -> $MAX_ZOOM")
            }
        }.onFailure { KdLog.w("BookZoomUnlock: zoomMax write failed: $it") }
    }
}
