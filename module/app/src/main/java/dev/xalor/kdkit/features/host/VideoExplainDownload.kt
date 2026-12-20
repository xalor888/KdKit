package dev.xalor.kdkit.features.host

import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.RateLimit
import dev.xalor.kdkit.util.Xp
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 视频讲解下载（默认关闭，热开关）。
 *
 * ### 为什么单独做一个功能
 *
 * `video_explain_unlock` 只解决"能不能看完"，不解决"能不能存下来"。这里把播放器
 * 实际拉的那条流抓出来，按 HLS 规则下完所有分片、按顺序拼成一个文件存进相册。
 *
 * ### 视频流长什么样（2026-12-20 抓包实测）
 *
 * ```
 * https://charge-vip.cdnjtzy.com//hls_<32hex>.m3u8?c=<URL 编码的源站地址>
 * ```
 *
 * 是标准 HLS：主播放列表里可能再套一层子播放列表（不同码率），叶子列表里是
 * 一串 `xxx.ts` 分片。所以要做三步：取列表 → 若有子列表再取一层 → 逐个分片。
 *
 * ### 怎么拿到 URL
 *
 * 不靠猜。播放器把视频参数交给 `MultipleVideoBean`，`getUrl()` 返回的就是流地址。
 * 钩 `MultipleVideoBean.getUrl()` 把它记下来（只读，不改写 —— 改了播放器就拉不到流）。
 * 同一支视频会被调用很多次，用 `RateLimit` 去重。
 *
 * ### 已知限制：这条流需要宿主鉴权
 *
 * 实测（2026-12-20）：直接请求 `apivip.zuoyebang.com` 拿到的不是 m3u8，而是
 * `pJWmjKkzwiva/<base64 串>` —— 子列表路径是**加密的签名串**，要靠宿主
 * `zyb.okhttp3` 那套拦截器补签名头才能解开。模块进程里没有那套拦截器。
 *
 * 所以这个功能当前做的是：**把完整 URL 记进抓取文件**（`VEDL url …`），
 * 并在拉不到时把原因写清楚（`VEDL not-a-playlist …`），
 * 不会"看起来下载成功、其实存了个空文件"。
 *
 * 真正能自动下载的路只有一条：调宿主自己的 `DownloadComponent.M()`，
 * 由它带着鉴权去下 —— 那需要拿到组件实例，留待后续。
 *
 * ### 存哪
 *
 * 能下到分片时，走 MediaStore 存进 `Movies/KdKit`（API 29+ 免权限），
 * 按 `.ts` 存原始流（兼容性最好，主流播放器都能放）。
 */
object VideoExplainDownload : SwitchFeature(
    id = "video_explain_download",
    title = "视频讲解下载",
    summary = "把讲解视频的分片下全、按顺序拼好，存进相册 Movies/KdKit",
    category = Category.VIDEO,
    defaultOn = false,
    hot = true,
) {
    private const val BEAN = "com.zybang.sdk.player.ui.model.MultipleVideoBean"

    /** 播放器蒙层控制器：构造器参数里带 bean，且这个类在 hook 时机一定可见。 */
    private const val MASK = "com.zybang.sdk.player.ui.component.mask.d"
    private const val ALBUM = "KdKit"

    /** 已经排进队列的 URL，避免同一支视频被重复下载。 */
    private val queued = ConcurrentHashMap<String, Boolean>()

    // 懒加载：`Handler(Looper.getMainLooper())` 在 JVM 单测里会拿到 null 并抛异常，
    // 而 `FeatureRegistry` 是 object，静态初始化一炸，所有引用它的单测全红。
    private val pool by lazy { Executors.newFixedThreadPool(4) }

    /** 最近一次拿到的流地址，「关于」页/排障时能看到。 */
    @Volatile
    var lastUrl: String? = null
        private set

    override fun install() {
        val g = id
        var n = 0

        // ① bean 的 getUrl()：只读，不改返回值 —— 改了播放器就拉不到流。
        if (Xp.hook(
                BEAN, "getUrl",
                gate = g, onBefore = { p -> take(p.result as? String) },
            )
        ) n++

        // ② `mask.d` 的构造器：参数里直接带 bean，而且这个类在 hook 时机一定可见
        //    （`video_explain_unlock` 已经成功钩了它的 n()/m()）。
        //    比钩 DownloadComponent 稳 —— 后者在 hook 时机还没被加载。
        val ctorHooked = runCatching {
            Xp.hookAllBefore(MASK, "<init>", gate = g) { p ->
                // (Context, MultipleVideoBean, b, DownloadComponent)
                val bean = p.args.getOrNull(1) ?: return@hookAllBefore
                take(runCatching { bean.javaClass.getMethod("getUrl").invoke(bean) as? String }.getOrNull())
            }
        }.getOrElse {
            KdLog.w("VideoExplainDownload: mask ctor hook threw: ${it.message}")
            0
        }
        Capture.append("VEDL ctor hooks=$ctorHooked")
        KdLog.i("VideoExplainDownload: mask ctor hooks = $ctorHooked")
        if (ctorHooked > 0) n++

        KdLog.i("VideoExplainDownload installed ($n hooks)")
    }

    /** 记录并排队。同一个 URL 只排一次。 */
    private fun take(url: String?) {
        if (url == null || !url.startsWith("http")) return
        lastUrl = url
        if (RateLimit.firstN("vedl.url.$url", 1)) {
            Capture.append("VEDL url ${url.take(160)}")
            enqueue(url)
        }
    }

    private fun enqueue(url: String) {
        if (queued.putIfAbsent(url, true) != null) return
        pool.execute {
            runCatching { download(url) }
                .onFailure {
                    KdLog.w("VideoExplainDownload failed: ${it.javaClass.simpleName} ${it.message}")
                    Capture.append("VEDL failed ${it.message}")
                }
                .also { queued.remove(url) }
        }
    }

    /**
     * 尝试下载。
     *
     * **这条流需要 App 的鉴权头**：直接请求 `apivip.zuoyebang.com` 会被判
     * `AccessDenied`（子列表路径甚至是 base64 编码的签名串）。模块进程里拿不到
     * 宿主那套签名拦截器，所以纯 HTTP 拉流走不通。
     *
     * 当前实现：把 URL 完整记进抓取文件，并尝试一次；拿不到就把原因写清楚，
     * 不做"看起来成功其实存了个空文件"那种事。
     */
    private fun download(masterUrl: String) {
        Capture.append("VEDL start ${masterUrl.take(200)}")
        val text = fetch(masterUrl)
        if (text == null) {
            // fetch() 里已经记了具体原因（http 码 / 非 m3u8 内容）。
            Capture.append("VEDL abort: playlist 需要 App 鉴权，模块侧拉不到")
            KdLog.w("VideoExplainDownload: 需要宿主鉴权，已记录 URL 供手动处理")
            return
        }
        val segments = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && (it.endsWith(".ts") || it.endsWith(".m4s")) }
            .map { resolve(masterUrl, it) }
            .toList()
        if (segments.isEmpty()) {
            Capture.append("VEDL abort: 无分片（可能是子列表，需要鉴权）")
            return
        }
        Capture.append("VEDL segments=${segments.size}")
        saveSegments(segments)
    }

    private fun saveSegments(segments: List<String>) {
        val name = "kdkit_${System.currentTimeMillis()}"
        val tmp = File(cacheDir(), "$name.ts").also { it.parentFile?.mkdirs() }
        var ok = 0
        tmp.outputStream().buffered().use { out ->
            for ((i, seg) in segments.withIndex()) {
                val bytes = fetchBytes(seg) ?: continue
                out.write(bytes)
                ok++
                if (i % 10 == 0) Capture.append("VEDL progress $ok/${segments.size}")
            }
        }
        if (ok == 0) {
            tmp.delete()
            Capture.append("VEDL abort: 所有分片都拉不到")
            return
        }
        val saved = saveToMovies(tmp, "$name.ts", "video/mp2t")
        tmp.delete()
        Capture.append("VEDL done $ok/${segments.size} saved=$saved")
    }

    /** 相对路径 → 绝对 URL。HLS 里常见 `../` 与绝对路径两种写法。 */
    private fun resolve(base: String, ref: String): String = runCatching {
        URL(URL(base), ref).toString()
    }.getOrDefault(ref)

    private fun fetch(url: String): String? = runCatching {
        val c = open(url)
        try {
            val code = c.responseCode
            if (code !in 200..299) {
                Capture.append("VEDL http $code ${url.take(100)}")
                return null
            }
            val body = c.inputStream.bufferedReader().use { it.readText() }
            // CDN 有时用 200 返回 {"code":"AccessDenied"}，按内容再挡一道。
            if (!body.trimStart().startsWith("#EXTM3U")) {
                Capture.append("VEDL not-a-playlist: ${body.take(80)}")
                return null
            }
            body
        } finally {
            c.disconnect()
        }
    }.getOrNull()

    private fun fetchBytes(url: String): ByteArray? = runCatching {
        val c = open(url)
        try {
            if (c.responseCode !in 200..299) return null
            c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }.getOrNull()

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        instanceFollowRedirects = true
        setRequestProperty("User-Agent", "KdKit")
    }

    /** 走 MediaStore 存到 Movies/KdKit（API 29+ 不需要任何权限）。 */
    private fun saveToMovies(file: File, name: String, mime: String): Boolean = runCatching {
        val ctx = appContext() ?: return false
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$ALBUM")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        resolver.openOutputStream(uri)?.use { out ->
            file.inputStream().use { it.copyTo(out, 128 * 1024) }
        } ?: return false
        resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null)
        true
    }.getOrElse {
        KdLog.w("VideoExplainDownload save failed: ${it.message}")
        false
    }

    private fun cacheDir(): File =
        File(appContext()?.cacheDir ?: File("/data/local/tmp"), "vedl")

    private fun appContext(): android.content.Context? = runCatching {
        Class.forName("android.app.ActivityThread").getMethod("currentApplication")
            .invoke(null) as? android.content.Context
    }.getOrNull()
}
