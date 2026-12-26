package dev.xalor.kdkit.features.web

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.NavFilter
import dev.xalor.kdkit.util.RateLimit
import dev.xalor.kdkit.util.Xp

/**
 * Shared WebView injection plumbing.
 *
 * Every userscript is concatenated and injected on each page load. `onPageFinished` is hooked on
 * the *concrete* client captured from `setWebViewClient`, because the host's client overrides it
 * without calling super — hooking the base class silently never fires.
 *
 * ### 2026-10-25
 *  * **注入去重**：同一 (WebView, url) 在同一页面生命周期里只注入一次。此前 `loadUrl` 与
 *    `onPageFinished` 都会调 `inject()`（带 300ms 延迟），于是每次页面加载实际注入两遍 ——
 *    PK 脚本有 `__kdkit` 守卫所以看不出来，但 eruda / xhr recorder 会各初始化两套。
 *  * **空载荷不注入**：所有 provider 都关着时 `payload()` 是空串，旧实现仍会 post 一个空
 *    `evaluateJavascript` —— 每个页面一次无意义跨进程调用。
 *  * **页面自有请求**改为走共享 [Capture]，并复用 [NavFilter.isAsset]（原来这里有一份自己的正则）。
 */
object WebInjector {

    private val providers = mutableListOf<Pair<String, () -> String>>()

    /**
     * 已注入过的 `webviewIdentity@url`。
     *
     * 用**有界** LRU 集合而不是 WeakHashMap：键是新建的 String，弱引用挂在字符串上永远不回收
     * ⇒ 反而会无界增长（这一点是写完才发现并改的）。容量取 256，覆盖一次会话里所有页面绰绰有余。
     */
    private val injected = object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > MAX_INJECT_MEMORY
    }

    private const val MAX_INJECT_MEMORY = 256

    /**
     * 宿主的 WebView 包装类。是 `FrameLayout` 子类，**不是** `android.webkit.WebView`。
     *
     * 必须是对象级 `const val`：签名门禁（`check_hook_signatures.py`）只展开文件里的
     * `const val` 字面量，写成 `install()` 内的局部 `val` 会让这条钩子被记成
     * `MISSING-CLASS HOST_WV` —— 假红，而且掩盖真实目标是否还在。
     */
    const val HOST_WV = "com.zuoyebang.common.web.WebView"

    /** 当前注册了哪些 provider —— 供 `BaseFeature` 判断"注册型功能确实注册了"。 */
    fun providerNames(): List<String> = synchronized(providers) { providers.map { it.first } }

    fun register(name: String, provider: () -> String) {
        providers.removeAll { it.first == name }
        providers.add(name to provider)
    }

    private fun payload(): String =
        providers.joinToString("\n;\n") { (_, p) ->
            runCatching { p() }.getOrElse { "" }
        }

    fun install(): Int {
        val main = Handler(Looper.getMainLooper())
        var n = 0

        /**
         * @param settled `onPageFinished` 触发的注入为 true。
         *
         * 这个参数是 2026-11-29 真机漏注入的根因修复，不能省：
         * `loadUrl()` 钩子**先于**页面加载执行，此时文档还没建立，`evaluateJavascript`
         * 注进去的脚本会被随后到达的文档覆盖掉；但去重表已经写下了 `identityHash@url`，
         * 于是 `onPageFinished` 那次（唯一有效的一次）被去重挡掉 —— 表现就是
         * "nav_log 有、`__kdkit` 永远 undefined"。
         *
         * 现在的语义：早注入只做一次尝试，**不占用**去重名额；`onPageFinished` 才是
         * 权威注入点，它成功后才记账。同一页面重复 `onPageFinished` 仍然只注入一次。
         */
        fun inject(raw: Any?, url: String?, settled: Boolean) {
            val wv = realWebView(raw)
            if (wv == null && raw != null && url != null) {
                // 宁可吵一句，也不要再出现"nav_log 有、__kdkit 没有"这种静默漏注入。
                KdLog.w("inject: no android.webkit.WebView in ${raw.javaClass.name} @ $url")
            }
            if (wv == null || url == null || url.startsWith("javascript:")) return
            // page_js 的开关必须在这里判：`PageJs` 自己没有钩子（只贡献一个配置字符串），
            // 所以"关掉 page_js"曾经没有任何效果 —— 只要 page_js_script 非空就注入。
            val userJs = if (KdConfig.isOn("page_js", false)) {
                runCatching { KdConfig.getString("page_js_script", "") }.getOrDefault("")
            } else {
                ""
            }
            val code = InjectPlan.compose(payload(), userJs)
            // 设置页入口要靠 JS 桥直连原生：`location.href='kdkit://...'` 会被宿主 WebView
            // 当成普通 URL 加载成错误页（ERR_UNKNOWN_URL_SCHEME），回来还要重进设置页。
            val wantBridge = KdConfig.isOn("settings_entry", true)
            if (code.isBlank() && !wantBridge) return  // 全部关闭：不做任何跨进程调用
            val token = InjectPlan.dedupeKey(System.identityHashCode(wv), url)
            if (settled) {
                synchronized(injected) {
                    if (injected.put(token, true) != null) return   // 同一页面已注入过
                }
            }
            main.postDelayed({
                if (wantBridge) {
                    runCatching { dev.xalor.kdkit.features.host.SettingsEntry.attachBridge(wv) }
                        .onFailure { KdLog.w("inject: attach settings bridge failed: ${it.message}") }
                }
                if (code.isNotBlank()) {
                    runCatching { wv.evaluateJavascript(code, null) }
                        .onFailure { KdLog.e("inject failed", it) }
                }
            }, 300)
        }

        val hookedClients = HashSet<String>()
        fun hookClient(client: Any?) {
            val name = client?.javaClass?.name ?: return
            if (!hookedClients.add(name)) return
            val c = Xp.hookAllAfter(name, "onPageFinished", onAfterCb = { p ->
                // 不要在这里 `as? WebView`：宿主的客户端签名是
                // `onPageFinished(com.zuoyebang.common.web.WebView, String)`，
                // 那个包装类不是 android WebView ⇒ 强转成 null ⇒ 页面被"观测到"但从未注入。
                val wv = p.args.getOrNull(0)
                val url = p.args.getOrNull(1) as? String
                if (KdConfig.isOn("nav_log", true) && url != null) KdLog.d("page: $url")
                inject(wv, url, settled = true)
            })
            KdLog.d("client $name onPageFinished hooks=$c")
            // 页面**自己**发的请求（WebView 原生 XHR / 资源加载）不经过宿主的 OkHttp，因此抓取里看不到。
            // 挂 shouldInterceptRequest 才能把它们记下来 —— 由功能 web_request_log 控制（默认关）。
            val r = Xp.hookAllBefore(name, "shouldInterceptRequest") { p ->
                if (!KdConfig.isOn("web_request_log", false)) return@hookAllBefore
                val req = p.args.getOrNull(1) ?: return@hookAllBefore
                val url = runCatching {
                    req.javaClass.getMethod("getUrl").invoke(req)?.toString()
                }.getOrNull() ?: return@hookAllBefore
                if (!url.startsWith("http")) return@hookAllBefore
                if (!RateLimit.firstN("webreq", 3_000)) return@hookAllBefore
                // 静态资源只记 URL；**非静态**（接口/埋点）多记一层请求头摘要 —— 回答"页面自己的接口怎么鉴权"。
                if (NavFilter.isAsset(url)) {
                    Capture.append("WEBREQ $url")
                } else {
                    val hdrs = runCatching {
                        req.javaClass.getMethod("getRequestHeaders").invoke(req) as? Map<*, *>
                    }.getOrNull()
                    val brief = hdrs?.entries
                        ?.filter { (k, _) -> !k.toString().equals("Accept-Encoding", true) }
                        ?.take(12)
                        ?.joinToString(", ") { (k, v) -> "$k=${v.toString().take(48)}" }
                        ?: ""
                    Capture.append("WEBREQ $url | $brief")
                }
            }
            if (r > 0) KdLog.d("client $name shouldInterceptRequest hooks=$r")
        }

        if (Xp.hook(
                "android.webkit.WebView", "setWebViewClient",
                android.webkit.WebViewClient::class.java,
                onAfter = { p -> hookClient(p.args.getOrNull(0)) },
            )
        ) n++
        if (Xp.hook(
                "android.webkit.WebView", "loadUrl", String::class.java,
                onAfter = { p -> inject(p.thisObject, p.args.getOrNull(0) as? String, settled = false) },
            )
        ) n++
        if (Xp.hook(
                "android.webkit.WebView", "loadUrl", String::class.java, java.util.Map::class.java,
                onAfter = { p -> inject(p.thisObject, p.args.getOrNull(0) as? String, settled = false) },
            )
        ) n++
        if (Xp.hook(
                "android.webkit.WebView", "loadDataWithBaseURL",
                String::class.java, String::class.java, String::class.java, String::class.java, String::class.java,
                onAfter = { p -> inject(p.thisObject, p.args.getOrNull(0) as? String, settled = false) },
            )
        ) n++

        // 宿主的 `com.zuoyebang.common.web.WebView` 是包着真 WebView 的 FrameLayout 包装类，
        // 不是 `android.webkit.WebView` 的子类，所以上面四个钩子对它是**静默失效**的：
        // `onPageFinished(com.zuoyebang.common.web.WebView, String)` 的 args[0] 强转成
        // android WebView 得到 null，`inject()` 第一行就 return。
        //
        // 症状（2026-11-29 真机）：PK 首页（cdn.kuaiduizuoye.com）注入成功，真实对局页
        // （ptactivity.zuoyebang.com，走 CacheHybridWebView）nav_log 有记录但 `__kdkit`
        // 不存在 ⇒ 听力 PK 不自动作答。日志看起来"页面被观测到了"，实际脚本一次都没进。
        //
        // 包装类自带同名方法（内部转发给 `_kit`），所以按名字挂全部重载即可。
        if (Xp.hookAllAfter(HOST_WV, "setWebViewClient") { p ->
                hookClient(p.args.getOrNull(0))
            } > 0
        ) n++
        // **不要**再挂包装类的 loadUrl / loadDataWithBaseURL。
        //
        // 包装类的方法体只是 `_kit.loadUrl(url)` —— 也就是最终一定会走到真
        // `android.webkit.WebView.loadUrl`，上面那四个钩子已经覆盖。而包装类这一层**先执行**，
        // 会先拿到 `identityHash@url` 的去重标记；如果那次 evaluateJavascript 落在一个
        // 即将被替换的 WebView 上，后面的真钩子就被去重挡掉 ⇒ 整页一次都注入不进去。
        // 2026-11-29 真机复现：pk-home.html 有 nav_log、`__kdkit` 为 undefined。
        return n
    }

    /**
     * 从钩子参数里取出**真正的** `android.webkit.WebView`。
     *
     * 三种形态都要认：
     *  * 直接就是 android WebView（大多数页面）；
     *  * 宿主包装类 `com.zuoyebang.common.web.WebView`（FrameLayout，字段 `_kit` 是
     *    `WebView$WebViewDelegate`，而它 `.super Landroid/webkit/WebView;`）；
     *  * `CacheHybridWebView` 这类再包一层的子类 —— 所以按字段类型递归向上找，
     *    而不是写死字段名。
     *
     * 返回 null 时调用方必须**记一条日志**，否则又会变成"看起来注入了、其实没有"。
     */
    private fun realWebView(any: Any?): WebView? {
        if (any == null) return null
        if (any is WebView) return any
        var c: Class<*>? = any.javaClass
        while (c != null) {
            for (f in c.declaredFields) {
                if (!WebView::class.java.isAssignableFrom(f.type)) continue
                try {
                    f.isAccessible = true
                    val v = f.get(any)
                    if (v is WebView) return v
                } catch (_: Throwable) {
                    // hidden API / 反射被拦：继续找下一个字段，不要中断整条链
                }
            }
            c = c.superclass
        }
        return null
    }
}
