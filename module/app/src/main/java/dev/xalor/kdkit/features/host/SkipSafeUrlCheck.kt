package dev.xalor.kdkit.features.host

import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.RateLimit
import dev.xalor.kdkit.util.Xp

/**
 * 关掉宿主自带的 **H5 网址安全检测**（`com.zuoyebang.hybrid.safe.*`）。
 *
 * ### 症状
 *
 * 某些页面会突然变成一张空白页，之后这个 WebView 里的前进/后退全部失效、点哪里都没反应。
 * 不是网络错误，也不是页面自己的 JS 出错 —— 是宿主的 SafeUrlCheck 把页面判成了风险页，
 * 主动 `loadUrl(空页)` 顶掉了原页面。
 *
 * ### 链路（`work/apktool_out_7112`，逐行可复查）
 *
 * ```smali
 * HybridWebView$HybridWebViewClient.onPageStarted / doUpdateVisitedHistory
 *   → WebViewSafeUrlChecker.onPageStart(url)
 *   → WebViewSafeUrlChecker.check(url, url)            # 只处理 "http" 开头的 url
 *   → PageChecker.check(refUrl, requestUrl)
 *   → ConfigChecker → SchemeChecker → LocalWhiteHostChecker → [CustomWhiteHostChecker] → ServerChecker
 * ```
 *
 * `ServerChecker` 联网判定，结果回到 `WebViewSafeUrlChecker$checkCallback$1.onCheckResult`：
 *
 * ```smali
 * instance-of v0, p1, Lcom/zuoyebang/hybrid/safe/SafeUrlCheckResponse$Block;
 * if-eqz v0, :cond_2
 *   access$setBlocked$p(this, true)                    # isBlocked = true
 *   webView.loadUrl(config.getEmptyUrl(...))           # ← 空白页
 * ```

 * 而 `HybridWebView` 里所有 `canGoBack` / `canGoForward` / 加载决策都会先问 `isBlocked()`。
 *
 * ### 钩法：关掉这条链的**总开关**，而不是拦回调
 *
 * `ConfigChecker` 是链上的第一个检查器，它只做一件事：
 *
 * ```smali
 * SafeUrlCheckerConfig.isEnable()Z  →  假 ⇒ 直接回调 SafeUrlCheckResponse$UnBlock
 *                                   →  真 ⇒ checkNext(...) 继续往下走（最终到 ServerChecker 联网）
 * ```
 *
 * 所以把 `isEnable()` 按 false 回答，就等于"这个宿主配置里安全检测是关的"：
 * 不发请求、不产生 `Block`、不执行 `loadUrl(空页)`，且后续 `SchemeChecker` /
 * `LocalWhiteHostChecker` 全部不跑。这是宿主自己认可的关闭方式（服务端配置里
 * `isEnable=false` 走的就是这条路径），不是硬改返回值骗调用方。
 *
 * 第二个钩点 `WebViewSafeUrlChecker.isBlocked()` 恒 false 是**兜底**：
 * 钩子装得比某个 WebView 创建晚、或页面在开功能之前已经被判过一次，
 * `isBlocked` 字段可能已经是 true；此时只靠 `isEnable` 无法把那个 WebView 恢复。
 * 让 `isBlocked()` 回答 false 可以立刻恢复前进/后退与加载决策（已经加载成空白页的
 * 那一页仍需重新进入 —— 本功能不会凭空把旧页面找回来）。
 *
 * 两个目标都是**未混淆的语义类名**（`com.zuoyebang.hybrid.safe` 不在 `HostMap` 里），
 * 7.10.2 / 7.11.0 / 7.11.2 同名；仍需 ④⑤⑥ 门禁在每棵树上重新确认。
 *
 * ### 只影响 WebView 的安全判定
 *
 * 不动下载、登录、支付、桥调用的任何校验；`DebugActivity` 里读到的 `isEnable`
 * 也会显示为关闭（它读的就是同一个配置对象）。
 */
object SkipSafeUrlCheck : SwitchFeature(
    id = "skip_url_check",
    title = "跳过网址安全检测",
    summary = "让宿主的安全检测配置判定为关闭，不再把页面判成风险页换成空白页；isBlocked 兜底恒假",
    category = Category.HOST,
    defaultOn = true,
    hot = true,
) {
    private const val SAFE = "com.zuoyebang.hybrid.safe"

    override fun install() {
        var n = 0
        // ① 总开关：ConfigChecker 看到 false 就直接回调 UnBlock，整条链不再往下走。
        if (Xp.hook("$SAFE.SafeUrlCheckerConfig", "isEnable", gate = id, onBefore = { p ->
                if (!Xp.returnsBoolean(p)) return@hook
                p.result = false
                if (RateLimit.every("skip_url_check", 5_000)) {
                    KdLog.d("SkipSafeUrlCheck: safe-url check reported disabled")
                }
            })
        ) n++
        // ② 兜底：历史上已经被判成 blocked 的 WebView（钩子装得晚）也要能用。
        if (Xp.hook("$SAFE.WebViewSafeUrlChecker", "isBlocked", gate = id, onBefore = { p ->
                if (!Xp.returnsBoolean(p)) return@hook
                p.result = false
            })
        ) n++
        KdLog.i("SkipSafeUrlCheck installed (hooks=$n)")
    }
}
