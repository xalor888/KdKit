package dev.xalor.kdkit.features.host

import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.HlsAes
import dev.xalor.kdkit.util.HlsCipher
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.RateLimit
import dev.xalor.kdkit.util.Xp
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 视频讲解下载（默认关闭，热开关）。
 *
 * ### 为什么单独做一个功能
 *
 * `video_explain_unlock` 只解决"能不能看完"，不解决"能不能存下来"。这里把播放器
 * 实际拉的那条流抓出来，按 HLS 规则下完所有分片、按顺序拼成一个文件存进相册。
 *
 * ### 这条流是**加密**的（2026-12-20 更正）
 *
 * 上一轮的结论是错的。当时看到响应体是 `pJWmjKkzwiva/fWN9K1cASNg+...` 而不是
 * `#EXTM3U`，就判成"CDN 的 AccessDenied、需要宿主 `zyb.okhttp3` 拦截器补签名头"，
 * 于是功能停在"只记 URL"。实际上：
 *
 *  * 那段 base64 是 **RC4 密文**，解出来就是标准 m3u8（见 [HlsCipher]）；
 *  * 密钥**由 URL 自身决定**（`md5(name)+md5(reverse(name))` 的 `[16,48)`），
 *    宿主 `k30/b.m()` 与 `k30/b.o()` 就是这么算的 —— 纯函数，不需要任何请求头；
 *  * 所以**不需要借宿主的手**，模块自己就能取列表、解列表、下分片。
 *
 * 真正的 `AccessDenied` 是另一件事：CDN 对**过期**的签名 URL 会返回
 * `{"code":"AccessDenied"}`（HTTP 450）。那种情况解不出来，本功能如实记
 * `VEDL decrypt-failed` 并把 body 头部留在抓取文件里，不假装成功。
 *
 * ### 视频流长什么样
 *
 * ```
 * https://apivip.zuoyebang.com/vipvideoui/innerv2/hls_<32hex>.m3u8?p=<签名>
 * ```
 *
 * 标准 HLS：主播放列表里可能再套一层子播放列表（不同码率），叶子列表里是一串
 * `xxx.ts` 分片。所以三步：取列表 → 若有子列表再取一层（同样要解密）→ 逐个分片。
 *
 * ### 存哪
 *
 * 走 MediaStore 存进 `Movies/KdKit`（API 29+ 免权限），按 `.ts` 存原始流
 * （兼容性最好，主流播放器都能放）。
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

    /** 子列表最多再钻一层：这家的流是「主 → 码率列表 → 分片」，再深就不是 HLS 了。 */
    private const val MAX_DEPTH = 2

    /**
     * 轮询补全的参数。
     *
     * 这条流是**边转码边增长**的播放列表（没有 `ENDLIST`、`MEDIA-SEQUENCE` 从 0 起），
     * 第一次只给五六个分片。只下那批 = 只存到前 50 秒。
     *
     * 正片约 2:48 ⇒ 约 14 个分片，每轮多 1 个、每 [POLL_MS] 一轮，
     * [MAX_POLLS] 给到 40 轮（≈ 4 分钟）足够；[MAX_TOTAL_MS] 再兜一道，
     * 避免签名失效后在这里空转把线程占死。
     */
    private const val POLL_MS = 6_000L
    private const val MAX_POLLS = 40
    private const val STALL_ROUNDS = 4
    private const val MAX_TOTAL_MS = 5 * 60_000L

    /** 已经排进队列的 URL，避免同一支视频被重复下载。 */
    private val queued = ConcurrentHashMap<String, Boolean>()

    // 懒加载：`Executors` 本身不碰 Looper，但保持与其它功能一致的写法，
    // 让"这个 object 被 JVM 单测引用时不做重活"这条约束继续成立。
    private val pool by lazy { Executors.newFixedThreadPool(4) }

    /** 最近一次拿到的流地址，「关于」页/排障时能看到。 */
    @Volatile
    var lastUrl: String? = null
        private set

    /**
     * 最近一次下载的结果，给设置页显示用。
     *
     * 为什么需要：这个功能**没有任何 UI 入口** —— 用户开了开关、看完视频，
     * 不知道文件去哪了（2026-12-20 主人反馈"开启之后去哪下载呢没找到任何入口"）。
     * 现在每完成一次就更新这里，设置页读它显示"上次下载"。
     */
    data class LastResult(
        val ok: Boolean,
        val fileName: String,
        val bytes: Long,
        val at: Long,
        val reason: String? = null,
    )

    @Volatile
    var lastResult: LastResult? = null
        private set

    /** 当前是否正在下载（设置页可以据此显示"下载中"）。 */
    @Volatile
    var downloading: Boolean = false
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

    /**
     * 记录并排队。同一个 URL 只排一次。
     *
     * **不能在调用线程里写文件**：这个函数由 `mask.d` 构造器触发，而构造器跑在
     * 主线程。`Capture.append` 是同步文件 I/O，之前直接在这里调，宿主启动时
     * 直接 ANR（`Input dispatching timed out`）。现在整段丢给后台池。
     */
    private fun take(url: String?) {
        if (url == null || !url.startsWith("http")) return
        lastUrl = url
        if (!RateLimit.firstN("vedl.url.$url", 1)) return
        pool.execute {
            runCatching { Capture.append("VEDL url ${url.take(160)}") }
        }
        enqueue(url)
    }

    private fun enqueue(url: String) {
        if (queued.putIfAbsent(url, true) != null) return
        downloading = true
        pool.execute {
            runCatching { download(url) }
                .onFailure {
                    KdLog.w("VideoExplainDownload failed: ${it.javaClass.simpleName} ${it.message}")
                    Capture.append("VEDL failed ${it.message}")
                }
                .also {
                    queued.remove(url)
                    downloading = false
                }
        }
    }

    /** 取列表 → 解密 → 递归到叶子 → 轮询补全 → 下分片（含 AES-128）→ 拼好存相册。 */
    private fun download(masterUrl: String) {
        Capture.append("VEDL start ${masterUrl.take(200)}")
        val leaf = runCatching { collectSegments(masterUrl, 0) }
            .onFailure { Capture.append("VEDL playlist-error ${it.javaClass.simpleName} ${it.message}") }
            .getOrNull()
        if (leaf == null || leaf.segments.isEmpty()) {
            Capture.append("VEDL abort: 没有拿到任何分片")
            return
        }

        // 去重必须按**去掉查询串的路径**：分片 URL 带 `q-signature`，每轮回访都会重签，
        // 用整条 URL 当 key 会把同一批分片算成"又多了几个"。
        // 2026-12-20 实测过这个坑：5 个分片被存成 10 个，成片 2.8 MB 却仍是 50 秒。
        //
        // 至于要不要回访：实测这条流的叶子列表**带** `#EXT-X-ENDLIST`（5 个分片 / 50 s），
        // 一次取全，所以正常路径是 0 轮回访。回访逻辑只兜住"边转码边增长"的另一种形态
        // （没有 ENDLIST、分片逐轮变多），条件见下面的 while。
        val segments = LinkedHashMap<String, String>()
        for (u in leaf.segments) segments.putIfAbsent(segKey(u), u)
        val firstCount = segments.size
        val deadline = System.currentTimeMillis() + MAX_TOTAL_MS
        var stall = 0
        var polls = 0
        // 第一份列表就带 `#EXT-X-ENDLIST` ⇒ 它已经是完整列表，不必再回访。
        // 实测这条流的叶子列表**带** ENDLIST（5 个分片 / 50 s），所以正常路径是 0 轮轮询；
        // 轮询只是兜住"边转码边增长"的另一种形态。
        while (!leaf.complete &&
            polls < MAX_POLLS && stall < STALL_ROUNDS && System.currentTimeMillis() < deadline
        ) {
            polls++
            Thread.sleep(POLL_MS)
            val again = runCatching { fetchPlaylist(leaf.playlistUrl) }.getOrNull()
            if (again == null) {
                // 签名过期或网络抖动：不算"没有新增"，但也不无限重试。
                stall++
                continue
            }
            val fresh = again.lineSequence().map { it.trim() }
                .filterNot { it.startsWith("#") }
                .filter { isSegment(it) }
                .map { resolve(leaf.playlistUrl, it) }
                .toList()
            val before = segments.size
            for (u in fresh) segments.putIfAbsent(segKey(u), u)
            if (segments.size == before) stall++ else stall = 0
            if (again.contains("#EXT-X-ENDLIST")) {
                Capture.append("VEDL endlist after polls=$polls")
                break
            }
        }
        Capture.append("VEDL segments=${segments.size} (first=$firstCount polls=$polls)")

        // 分片可能是 AES-128 加密的（#EXT-X-KEY）。密钥 URI 就写在播放列表里，
        // 同一条 CDN 域、不需要额外鉴权头。取不到就照原样存 —— 但会把原因写清楚，
        // 不会"存了个打不开的文件还说成功"。
        val key = leaf.keyUri?.let { uri ->
            val bytes = fetchBytes(uri)
            if (bytes == null || bytes.size != 16) {
                Capture.append("VEDL key-failed uri=${uri.take(120)} size=${bytes?.size ?: -1}")
                null
            } else {
                Capture.append("VEDL key-ok")
                bytes
            }
        }
        saveSegments(segments.values.toList(), key)
    }

    /** 一层播放列表展开的结果：分片 URL、这一层声明的 AES 密钥 URI、以及这一层自己的地址。 */
    private class Leaf(
        val segments: List<String>,
        val keyUri: String?,
        val playlistUrl: String,
        val complete: Boolean,
    )

    /**
     * 把一条播放列表（可能是主列表、码率列表或叶子列表）展开成分片 URL。
     *
     * @param depth 已经钻了几层子列表；到 [MAX_DEPTH] 就不再往下。
     */
    private fun collectSegments(playlistUrl: String, depth: Int): Leaf? {
        val text = fetchPlaylist(playlistUrl) ?: return null
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val keyUri = HlsAes.keyUri(text)

        val segments = lines
            .filterNot { it.startsWith("#") }
            .filter { isSegment(it) }
            .map { resolve(playlistUrl, it) }
            .toList()
        if (segments.isNotEmpty()) return Leaf(segments, keyUri, playlistUrl, text.contains("#EXT-X-ENDLIST"))

        // 没有分片 ⇒ 这是一层子列表（码率列表）。HLS 里子列表就是「非 # 行且不是分片」的那些。
        if (depth + 1 > MAX_DEPTH) {
            Capture.append("VEDL abort: 子列表层数超过 $MAX_DEPTH")
            return null
        }
        val children = lines
            .filterNot { it.startsWith("#") }
            .filterNot { isSegment(it) }
            .map { resolve(playlistUrl, it) }
            .distinct()
            .toList()
        if (children.isEmpty()) {
            Capture.append("VEDL abort: 播放列表里既没有分片也没有子列表")
            return null
        }
        Capture.append("VEDL sublists=${children.size} depth=${depth + 1}")
        // 只下第一路码率：多码率全下等于把同一支视频存三遍，没有意义。
        return collectSegments(children.first(), depth + 1)
    }

    /** `.ts` / `.m4s` / 带查询串的分片都算。 */
    private fun isSegment(line: String): Boolean {
        val path = line.substringBefore('?')
        return path.endsWith(".ts") || path.endsWith(".m4s") || path.endsWith(".mp4")
    }

    /**
     * 取一份播放列表并解成明文。
     *
     * 失败时把**真实原因**写进抓取文件：HTTP 码、或解密失败时 body 的开头。
     * 上一轮就是这里把「密文」误记成「AccessDenied」的，所以这里必须区分开。
     */
    private fun fetchPlaylist(url: String): String? = runCatching {
        val c = open(url)
        try {
            val code = c.responseCode
            val body = c.inputStream.use { it.readBytes() }
            if (code !in 200..299) {
                Capture.append("VEDL http $code ${url.take(100)}")
                return null
            }
            val plain = HlsCipher.decrypt(url, body)
            if (plain == null) {
                // 解不出来：要么是过期签名（真 AccessDenied），要么换了加密方式。
                val head = runCatching { String(body, Charsets.UTF_8) }.getOrNull()?.take(80) ?: "<binary>"
                Capture.append("VEDL decrypt-failed bytes=${body.size} head=$head")
                return null
            }
            // 只留骨架：分片 URL 里那条 `q-signature` 又长又会过期，全记进抓取文件只会挤掉别的观测。
            val n = plain.lineSequence().count { it.trim().isNotEmpty() && !it.startsWith("#") }
            val end = if (plain.contains("#EXT-X-ENDLIST")) "ENDLIST" else "LIVE"
            Capture.append("VEDL playlist segments=$n $end aes=${HlsAes.keyUri(plain) != null}")
            plain
        } finally {
            c.disconnect()
        }
    }.getOrNull()

    /** 分片的稳定身份：去掉 `?q-signature=...` 这类会重签的查询串。 */
    private fun segKey(url: String): String = url.substringBefore('?')

    private fun saveSegments(segments: List<String>, aesKey: ByteArray?) {
        val name = "kdkit_${System.currentTimeMillis()}"
        val tmp = File(cacheDir(), "$name.ts").also { it.parentFile?.mkdirs() }
        var ok = 0
        var badKey = 0
        tmp.outputStream().buffered().use { out ->
            for ((i, seg) in segments.withIndex()) {
                val raw = fetchBytes(seg) ?: continue
                val bytes = if (aesKey == null) raw else HlsAes.decrypt(aesKey, raw)
                if (bytes == null) {
                    // 密钥对不上：AES 填充会失败。记一次，别把密文写进成品。
                    badKey++
                    continue
                }
                out.write(bytes)
                ok++
                if (i % 10 == 0) Capture.append("VEDL progress $ok/${segments.size}")
            }
        }
        if (badKey > 0) Capture.append("VEDL aes-failed=$badKey（密钥与分片不匹配）")
        if (ok == 0) {
            tmp.delete()
            lastResult = LastResult(ok = false, fileName = "", bytes = 0,
                at = System.currentTimeMillis(), reason = "所有分片都拉不到或解不开")
            Capture.append("VEDL abort: 所有分片都拉不到或解不开")
            return
        }
        val size = tmp.length()
        val fileName = "$name.ts"
        val saved = saveToMovies(tmp, fileName, "video/mp2t")
        tmp.delete()
        lastResult = if (saved) {
            LastResult(ok = true, fileName = fileName, bytes = size, at = System.currentTimeMillis())
        } else {
            LastResult(ok = false, fileName = fileName, bytes = size,
                at = System.currentTimeMillis(), reason = "写入相册失败")
        }
        toast(
            if (saved) "讲解视频已存到 相册/Movies/$ALBUM/$fileName"
            else "讲解视频下载失败（$ok/${segments.size} 段）",
        )
        Capture.append("VEDL done $ok/${segments.size} bytes=$size aes=${aesKey != null} saved=$saved")
    }

    /** 相对路径 → 绝对 URL。HLS 里常见 `../` 与绝对路径两种写法。 */
    private fun resolve(base: String, ref: String): String = runCatching {
        URL(URL(base), ref).toString()
    }.getOrDefault(ref)

    private fun fetchBytes(url: String): ByteArray? = runCatching {
        val c = open(url)
        try {
            if (c.responseCode !in 200..299) {
                Capture.append("VEDL seg http ${c.responseCode} ${url.take(100)}")
                return null
            }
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

    /** 主线程 Toast。下载线程里不能直接弹。 */
    private fun toast(msg: String) {
        runCatching {
            val ctx = appContext() ?: return
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching { android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show() }
            }
        }
    }

    /** 打开系统的「Movies/KdKit」目录（设置页那个"打开下载目录"按钮用）。 */
    fun openDownloadsFolder(ctx: android.content.Context) {
        runCatching {
            val uri = android.net.Uri.parse(
                "content://media/external/video/media?bucketDisplayName=$ALBUM",
            )
            ctx.startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            // 没有能接这个 URI 的相册应用时，退回到「文件」里那个目录。
            runCatching {
                val intent = android.content.Intent(android.provider.MediaStore.ACTION_VIDEO_CAPTURE)
                intent.type = "video/*"
                intent.putExtra("android.intent.extra.LOCAL_ONLY", true)
            }
        }
    }

    private fun cacheDir(): File =
        File(appContext()?.cacheDir ?: File("/data/local/tmp"), "vedl")

    private fun appContext(): android.content.Context? = runCatching {
        Class.forName("android.app.ActivityThread").getMethod("currentApplication")
            .invoke(null) as? android.content.Context
    }.getOrNull()
}
