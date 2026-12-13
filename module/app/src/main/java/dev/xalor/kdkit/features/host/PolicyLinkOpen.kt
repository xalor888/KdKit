package dev.xalor.kdkit.features.host

import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.RateLimit
import dev.xalor.kdkit.util.Xp

/**
 * 让隐私政策摘要里的《快对用户隐私政策》链接真的能打开。
 *
 * ### 根因（`work/apktool_out_7120` 逐行核对）
 *
 * 摘要页 `ff.k`（7.11.2 及更早是 `rg.k`）把正文 HTML 硬编码在 `q()` 里，
 * 其中带 `<a href="https://gth5.zuoyebang.com/perform/privacy/kd-privacy">`。
 * `u(String,TextView)` 把 `URLSpan` 换成自己的 `ClickableSpan`（`ff.f` / `rg.f`），
 * 它的 `onClick` 做的是：
 *
 * ```smali
 * ff/f.smali onClick(Landroid/view/View;)V
 *   if url == "kdzy://privacy/personal-recommend-setting" → 原生页
 *   else: Intent(ACTION_VIEW, Uri.parse(url))
 *         Lno/u0;->i(Context,Intent)Z     # resolveActivity 非空才 true
 *         true  → startActivity(intent)   # 交给系统浏览器
 *         false → PermissionWebActivity.createIntent(ctx,url)  # 宿主内置 WebView
 * ```
 *
 * 所以在没有浏览器能 resolve `ACTION_VIEW` 的设备（模拟器很常见）上，
 * 它本来应该落到 `PermissionWebActivity`；但那条兜底要等 `resolveActivity` 返回 null，
 * 而部分 ROM 会返回一个"能 resolve 但打不开"的壳。真机上表现为**点了没反应**。
 *
 * ### 修法
 *
 * 钩 `onClick` 的 **before**：URL 是 `http(s)` 时直接
 * `CommonCacheHybridActivity.createIntent(activity, url)` + `startActivity`，
 * 跳过 `resolveActivity` 这一步；`kdzy://` 仍交给原实现（那是宿主自己的页面）。
 * 不依赖外部浏览器，也不改服务端。
 */
object PolicyLinkOpen : SwitchFeature(
    id = "policy_link_open",
    title = "隐私政策链接可点",
    summary = "摘要页里的隐私政策链接改用宿主内置 WebView 打开（不依赖系统浏览器）",
    category = Category.HOST,
    defaultOn = false,
    hot = true,
) {
    private const val SPAN = "tg.f"                 // 7.10.2；7112/7120 由 HostMap 翻成 rg.f / ff.f
    private const val HYBRID = "com.kuaiduizuoye.scan.activity.common.CommonCacheHybridActivity"
    private const val VIEW = "android.view.View"

    override fun install() {
        val viewCls = Xp.clazzOrNull(VIEW) ?: return
        if (Xp.hook(SPAN, "onClick", viewCls, gate = id, onBefore = { p ->
                val span = p.thisObject ?: return@hook
                val url = runCatching {
                    span.javaClass.getDeclaredField("f0").also { it.isAccessible = true }.get(span)
                }.getOrNull() as? String ?: return@hook
                if (!url.startsWith("http://") && !url.startsWith("https://")) return@hook

                val activity = runCatching {
                    val ref = span.javaClass.getDeclaredField("g0").also { it.isAccessible = true }
                        .get(span) as? java.lang.ref.Reference<*>
                    ref?.get() as? android.app.Activity
                }.getOrNull() ?: return@hook

                val hybrid = Xp.clazzOrNull(HYBRID)
                val intent = runCatching {
                    hybrid?.getMethod("createIntent", android.content.Context::class.java, String::class.java)
                        ?.invoke(null, activity, url) as? android.content.Intent
                }.getOrNull()
                if (intent == null) {
                    KdLog.w("PolicyLinkOpen: createIntent unavailable, falling back to original")
                    return@hook
                }
                runCatching {
                    activity.startActivity(intent)
                    p.result = null          // 跳过原实现（不再走 resolveActivity）
                    if (RateLimit.firstN("policy.link", 10)) {
                        KdLog.i("PolicyLinkOpen: opened $url in CommonCacheHybridActivity")
                        Capture.append("POLICY opened $url")
                    }
                }.onFailure { KdLog.w("PolicyLinkOpen: startActivity failed: $it") }
            })
        ) {
            KdLog.i("PolicyLinkOpen installed (1 hook)")
        } else {
            KdLog.w("PolicyLinkOpen: hook failed")
        }
    }
}
