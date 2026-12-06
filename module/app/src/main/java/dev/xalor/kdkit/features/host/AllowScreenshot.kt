package dev.xalor.kdkit.features.host

import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.RateLimit
import dev.xalor.kdkit.util.Xp

/**
 * 去掉宿主的**应用内截屏限制**（`FLAG_SECURE`）。
 *
 * ### 症状
 *
 * 在书籍整本图片浏览 / 通用网页大图浏览页截图，得到的是**全黑图**；录屏同样黑。
 * 这不是 DRM 也不是服务端下发，是宿主自己在窗口上加 `WindowManager.LayoutParams.FLAG_SECURE`。

 * ### 根因（逐行可复查，两棵树各一份）
 *
 * ```smali
 * # 7.12.0 / 1890 —— work/apktool_out_7120
 * bookdetail/pages/picture/BookCompleteDetailsPictureBrowseActivity.smali:854  .method private E3()V
 *   :936  const/16 v1, 0x2000 → :938 invoke-virtual {v0,v1,v1}, Window->setFlags(II)V
 *
 * activity/common/CommonWebPictureBrowseActivity.smali:882                    .method private M1()V
 *   :943  const/16 v1, 0x2000 → :945 invoke-virtual {v0,v1}, Window->addFlags(I)V
 *
 * # 7.11.2 / 1880 —— work/apktool_out_7112（同一段代码，混淆名不同）
 * activity/scan/activity/BookCompleteDetailsPictureBrowseActivity.smali:7212  .method private i4()V
 *   :7294 const/16 v1, 0x2000 → :7298 Window->setFlags(II)V
 * activity/common/CommonWebPictureBrowseActivity.smali:1106                   .method private q2()V
 *   :1167 const/16 v1, 0x2000 → :1171 Window->addFlags(I)V
 * ```
 *
 * `0x2000` 就是 `FLAG_SECURE`。两条路径分别用 `setFlags` 与 `addFlags`，
 * 所以兜底也要两条都盖。
 *
 * ### 三层钩法（前两层精确，第三层兜底）
 *
 * 1. 两个 Activity 的私有方法都是 **void**（除了 Robust 补丁代理就是 `getWindow()` +
 *    `setFlags`/`addFlags`）⇒ `onBefore { result = null }` 直接跳过原实现。
 * 2. `android.view.Window.setFlags(flags, mask)` / `addFlags(flags)` 的 before 钩：
 *    命中 `0x2000` 就清掉该位。**任何页面**（包括以后新增的）都盖得到 —— 这条是真正的兜底，
 *    因为它拦的是平台方法本身。
 * 3. 两个 Activity 在 7.12.0 里**都搬了包**（`activity.scan.activity` → `bookdetail.pages.picture`，
 *    `CommonWebPictureBrowseActivity` 没搬），方法名也从 `i4`/`q2` 变成 `E3`/`M1`。
 *    调用点照基线字面量写，翻译交给 `HostMap.RENAMES` / `HostMap.MEMBERS`。
 *
 * ### 验收（真机，见 `REPORT.md`）
 *
 * 开：`adb shell screencap -p /sdcard/x.png` 拿到非黑图；关：同样操作拿到全黑图。
 */
object AllowScreenshot : SwitchFeature(
    id = "allow_screenshot",
    title = "允许截屏",
    summary = "去掉书籍阅读页与网页大图浏览页的 FLAG_SECURE（截屏/录屏不再全黑）",
    category = Category.HOST,
    defaultOn = false,
    hot = true,
) {
    private const val BOOK =
        "com.kuaiduizuoye.scan.activity.scan.activity.BookCompleteDetailsPictureBrowseActivity"
    private const val WEB =
        "com.kuaiduizuoye.scan.activity.common.CommonWebPictureBrowseActivity"
    private const val FLAG_SECURE = 0x2000

    override fun install() {
        val g = id
        var n = 0

        // ① 整本书图片浏览页：`i4()V`（≤1880）/ `E3()V`（1890），方法体同为
        //    `DebugPreference 开关 → getWindow().setFlags(0x2000, 0x2000)`；调用点写基线名，
        //    类名与方法的版本侧翻译都交给 `HostMap`。
        if (Xp.hook(BOOK, "i4", gate = g, onBefore = {
                it.result = null
                note("book")
            })
        ) n++

        // ② 通用网页大图浏览页：7.12.0 是 M1()V，旧版是 q2()V（`HostMap.MEMBERS` 里平移）。
        //    调用点照基线名写，运行时由 `Xp` 翻到当前宿主那一侧。
        if (Xp.hook(WEB, "q2", gate = g, onBefore = {
                it.result = null
                note("web")
            })
        ) n++

        // ③ 兜底：平台方法 Window.setFlags(flags, mask)。任何页面加 FLAG_SECURE 都会经过这里。
        //
        // 注意形参顺序：`setFlags(int flags, int mask)`。要"清掉某一位"必须同时改 flags 与 mask，
        // 否则 `flags & ~mask` 的语义会把别的位也一起改了。这里两个都清 0x2000：
        //   newFlags = flags & ~0x2000；newMask = mask & ~0x2000
        if (Xp.hook("android.view.Window", "setFlags",
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                gate = g, onBefore = { p ->
                    val flags = p.args.getOrNull(0) as? Int ?: return@hook
                    val mask = p.args.getOrNull(1) as? Int ?: return@hook
                    if (flags and FLAG_SECURE != 0 || mask and FLAG_SECURE != 0) {
                        p.args[0] = flags and FLAG_SECURE.inv()
                        p.args[1] = mask and FLAG_SECURE.inv()
                        note("window")
                    }
                })
        ) n++

        // ④ 兜底之二：`Window.addFlags(int)`。7.12.0 的网页大图浏览页走的正是这条
        //    （`:945 addFlags`），只钩 `setFlags` 会漏掉它。
        if (Xp.hook("android.view.Window", "addFlags",
                Int::class.javaPrimitiveType,
                gate = g, onBefore = { p ->
                    val flags = p.args.getOrNull(0) as? Int ?: return@hook
                    if (flags and FLAG_SECURE != 0) {
                        p.args[0] = flags and FLAG_SECURE.inv()
                        note("window.add")
                    }
                })
        ) n++

        KdLog.i("AllowScreenshot installed ($n hooks)")
    }

    private fun note(where: String) {
        if (!RateLimit.firstN("screenshot.$where", 5)) return
        KdLog.i("AllowScreenshot: cleared FLAG_SECURE ($where)")
        Capture.append("SCREENSHOT allow | scope=$where")
    }
}
