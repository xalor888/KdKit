package dev.xalor.kdkit.features.host

import android.app.Activity
import android.content.ContentValues
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdOption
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
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 视频讲解下载（默认开：在播放页挂「下载视频」按钮，热开关）。
 *
 * ### 2.0.7 修复的三个真问题
 *
 * 1. **抓不到 URL / 抓到错 URL**：旧版钩子①写 `getUrl` 的 `onBefore = { take(p.result) }`，
 *    而 `onBefore` 里 `p.result` **恒为 null**（方法还没执行），这条钩子从来没抓到过一次 URL；
 *    钩子②只在 `mask.d` 构造时读 bean 初始 `url`（常常是未解析的入口串）。
 *    现在直接钩 **`BaseVideoView.setUrl`**（播放器拿到真实可播 m3u8 地址传给 ExoPlayer 的唯一入口，
 *    `DownloadComponent` 解出 `decryptedUrl` 后走的就是这里），参数 `args[0]` 就是真实流地址；
 *    `getUrl` 改到 `onAfter` 读 `p.result` 作兜底，并缓存当前 `MultipleVideoBean` 供手动下载取兜底 URL。
 *
 * 2. **没有下载按钮**：旧版只能「播放时自动下载」（开关默认还是关的），用户点了视频只能干等
 *    Toast。现在在播放器画面右上角（顶栏下方）挂一个原生 **「下载视频」按钮**，
 *    点一下才下当前正在播的这条流；`video_explain_auto_download` 子选项（默认关）才控制自动下载。
 *
 * 3. **把试看片源当完整正片、把部分成功报成成功**：非会员服务端通常只下发一段试看 m3u8
 *    （带 `#EXT-X-ENDLIST`，例如 3 段约 30 秒，而正片 1:49），客户端改 `hasBuy` 改不了服务端下发的流。
 *    现在从播放列表 `#EXTINF` 汇总**实得时长**，按**段数 + 秒数 + 文件大小**如实 Toast，
 *    部分分片没下全时明确标为「部分下载」而不是成功。
 *
 * ### 流与解密
 *
 * 播放列表可能是明文 `#EXTM3U` 或 base64+RC4（[HlsCipher]），叶子列表里的 `.ts` 分片可能是
 * AES-128-CBC（[HlsAes]）。分片解密拼好后，若是 MPEG-TS 会用 [TsMp4Muxer] **无损重封装成标准 `.mp4`**
 * 存进 `MediaStore` 的 `Movies/KdKit`（`video/mp4`），避免手机自带相册/文件管理因 `.ts` 后缀过滤不显示；
 * 非 H.264/AAC 等无法重封装的情况才回退存 `.ts` 并在 Toast 里明确说明。
 */
object VideoExplainDownload : SwitchFeature(
    id = "video_explain_download",
    title = "视频讲解下载",
    summary = "在播放页加「下载视频」按钮，把当前视频流无损存为 MP4 放进相册 Movies/KdKit（非会员多为试看片段）",
    category = Category.VIDEO,
    defaultOn = true,
    hot = true,
) {
    private const val BEAN = "com.zybang.sdk.player.ui.model.MultipleVideoBean"
    private const val MASK = "com.zybang.sdk.player.ui.component.mask.d"
    private const val BASE_VIDEO_VIEW = "com.zybang.sdk.player.base.videoview.BaseVideoView"
    private const val ALBUM = "KdKit"
    private const val BTN_TAG = "kdkit_video_download_btn"

    /** 子列表最多再钻一层：这家的流是「主 → 码率列表 → 分片」，再深就不是 HLS 了。 */
    private const val MAX_DEPTH = 2

    private const val POLL_MS = 6_000L
    private const val MAX_POLLS = 40
    private const val STALL_ROUNDS = 4
    private const val MAX_TOTAL_MS = 5 * 60_000L

    /** 自动下载已排队的 URL，避免同一支视频被重复下载（手动点按钮不受它限制）。 */
    private val autoQueued = ConcurrentHashMap<String, Boolean>()

    private val pool by lazy { Executors.newFixedThreadPool(4) }

    /** 主 Handler：只在点击/回调时懒创建，避免 JVM 单测加载 object 时碰 `Looper.getMainLooper()`。 */
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /** 播放器 `BaseVideoView.setUrl` 给的**实际正在播放**的流地址（最优先下载这条）。 */
    @Volatile
    var playableUrl: String? = null
        private set

    /** 最近一次见过的 URL（兜底显示/排障）。 */
    @Volatile
    var lastUrl: String? = null
        private set

    @Volatile
    private var lastBeanUrl: String? = null

    @Volatile
    private var currentBean: Any? = null

    /** 最近一次下载结果（供宿主内设置/诊断查看；进程内有效）。 */
    data class LastResult(
        val ok: Boolean,
        val fileName: String,
        val bytes: Long,
        val at: Long,
        val reason: String? = null,
        val segments: Int = 0,
        val durationSec: Int = 0,
        val isMp4: Boolean = false,
    )

    @Volatile
    var lastResult: LastResult? = null
        private set

    @Volatile
    var downloading: Boolean = false
        private set

    private val manualRunning = AtomicBoolean(false)

    override val options: List<KdOption> = listOf(
        KdOption(
            key = "video_explain_auto_download",
            title = "播放时自动下载",
            summary = "开启后每次播放讲解自动保存；关闭时点播放页「下载视频」按钮才保存",
            kind = KdOption.Kind.BOOLEAN,
            default = "false",
        ),
    )

    override fun install() {
        val g = id
        var n = 0

        // ① 真实可播流地址：播放器把解密/解析后的 URL 交给 VideoView 的地方。
        //    onBefore 里 args[0] 是即将传入的 String（不是返回值，所以能读到）。
        n += Xp.hookAllBefore(BASE_VIDEO_VIEW, "setUrl", gate = g) { p ->
            val url = p.args.getOrNull(0) as? String
            onStreamBound(url, p.thisObject as? View)
        }

        // ② 兜底：bean.getUrl() 改到 onAfter 读返回值（旧版在 onBefore 读恒为 null 的 p.result）。
        if (Xp.hook(BEAN, "getUrl", gate = g, onAfter = { p ->
                val u = p.result as? String
                if (!u.isNullOrBlank()) {
                    lastBeanUrl = u
                    if (lastUrl == null) lastUrl = u
                }
            })
        ) n++

        // ③ 蒙层控制器构造器带 bean：缓存 bean 引用（手动下载兜底用它取最新 url / tid）。
        val ctorHooked = runCatching {
            Xp.hookAllBefore(MASK, "<init>", gate = g) { p ->
                val bean = p.args.getOrNull(1) ?: return@hookAllBefore
                currentBean = bean
                val u = beanUrl(bean)
                if (u != null) {
                    lastBeanUrl = u
                    if (playableUrl == null) lastUrl = u
                }
                if (KdConfig.isOn("video_explain_auto_download", false)) {
                    (playableUrl ?: u)?.let { enqueueAuto(it) }
                }
            }
        }.getOrElse {
            KdLog.w("VideoExplainDownload: mask ctor hook threw: ${it.message}")
            0
        }
        if (ctorHooked > 0) n++

        KdLog.i("VideoExplainDownload installed ($n hook calls; button defaultOn=$defaultOn)")
    }

    // ── URL 捕获与按钮 ─────────────────────────────────────────────────────

    private fun onStreamBound(url: String?, view: View?) {
        if (!url.isNullOrBlank() && url.startsWith("http")) {
            val firstForThis = lastUrl != url
            playableUrl = url
            lastUrl = url
            if (firstForThis && RateLimit.firstN("vedl.stream.log.$url", 2)) {
                pool.execute { runCatching { Capture.append("VEDL stream ${url.take(160)}") } }
            }
            if (KdConfig.isOn("video_explain_auto_download", false)) {
                enqueueAuto(url)
            }
        }
        if (view != null) {
            mainHandler.post {
                runCatching { attachPlayerButton(view) }
            }
            // 播放器组件可能晚于 setUrl 才完成挂载/换层，补两次幂等检查确保按钮在。
            mainHandler.postDelayed({ runCatching { attachPlayerButton(view) } }, 1000)
            mainHandler.postDelayed({ runCatching { attachPlayerButton(view) } }, 3000)
        }
    }

    private fun beanUrl(bean: Any?): String? {
        if (bean == null) return null
        return runCatching { bean.javaClass.getMethod("getUrl").invoke(bean) as? String }.getOrNull()
    }

    /** 供宿主内设置页/排障手动触发当前视频下载；返回是否已启动。 */
    fun startManualDownload(button: TextView? = null): Boolean {
        if (!manualRunning.compareAndSet(false, true)) {
            toast("正在下载中，请稍候…")
            return false
        }
        val url = (playableUrl?.takeIf { it.startsWith("http") })
            ?: beanUrl(currentBean)?.takeIf { it.startsWith("http") }
            ?: lastBeanUrl
            ?: lastUrl
        if (url.isNullOrBlank()) {
            manualRunning.set(false)
            toast("还没抓到视频流，请先播放一下讲解视频再点「下载视频」")
            Capture.append("VEDL manual abort: no stream url")
            return false
        }
        downloading = true
        button?.let { b -> mainHandler.post { b.text = "下载中…" } }
        pool.execute {
            try {
                download(url, manual = true)
            } catch (t: Throwable) {
                lastResult = LastResult(false, "", 0, System.currentTimeMillis(), reason = t.message ?: "下载异常")
                Capture.append("VEDL failed ${t.javaClass.simpleName}: ${t.message}")
                toast("视频下载失败：${t.message ?: "未知错误"}")
            } finally {
                downloading = false
                manualRunning.set(false)
                button?.let { b -> mainHandler.post { b.text = "下载视频" } }
            }
        }
        return true
    }

    private fun enqueueAuto(url: String) {
        if (autoQueued.putIfAbsent(url, true) != null) return
        pool.execute {
            runCatching { download(url, manual = false) }
                .onFailure {
                    KdLog.w("VideoExplainDownload failed: ${it.javaClass.simpleName} ${it.message}")
                    Capture.append("VEDL failed ${it.message}")
                }
                .also { autoQueued.remove(url) }
        }
    }

    private fun attachPlayerButton(view: View) {
        if (!KdConfig.isOn(id, defaultOn)) return
        val act = contextActivity(view) ?: return
        if (act.isFinishing || act.isDestroyed) return
        val root = (act.window?.decorView as? ViewGroup) ?: (view.rootView as? ViewGroup) ?: return
        val existing = root.findViewWithTag<View>(BTN_TAG)
        if (existing != null) {
            existing.visibility = View.VISIBLE
            return
        }
        val ctx = act
        fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
        val btn = TextView(ctx).apply {
            tag = BTN_TAG
            text = "下载视频"
            setTextColor(Color.WHITE)
            textSize = 13f
            isClickable = true
            isFocusable = false
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(0xE61F6FEB.toInt())
            }
            elevation = dp(16).toFloat()
            setOnClickListener {
                val tv = it as? TextView
                startManualDownload(tv)
            }
        }
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            // 放在播放器顶栏下方右侧，避开左上角返回键与右上角既有按钮。
            topMargin = dp(72)
            marginEnd = dp(18)
        }
        runCatching {
            root.addView(btn, lp)
            btn.bringToFront()
            KdLog.i("VideoExplainDownload: 下载视频 button attached to ${root.javaClass.simpleName} in ${act.javaClass.simpleName}")
            if (RateLimit.firstN("vedl.btn.capture", 10)) {
                Capture.append("VEDL button attached")
            }
        }.onFailure { KdLog.w("VideoExplainDownload: attach button failed: ${it.message}") }
    }

    private fun contextActivity(view: View?): Activity? {
        var c = view?.context
        var guard = 0
        while (c != null && guard++ < 10) {
            if (c is Activity) return c
            c = (c as? android.content.ContextWrapper)?.baseContext
        }
        return null
    }

    // ── HLS 下载与拼装 ─────────────────────────────────────────────────────

    private fun download(masterUrl: String, manual: Boolean) {
        Capture.append("VEDL start ${if (manual) "manual " else "auto "}${masterUrl.take(200)}")
        val leaf = runCatching { collectSegments(masterUrl, 0) }
            .onFailure { Capture.append("VEDL playlist-error ${it.javaClass.simpleName} ${it.message}") }
            .getOrNull()
        if (leaf == null || leaf.segmentsWithDur.isEmpty()) {
            lastResult = LastResult(false, "", 0, System.currentTimeMillis(), reason = "拿不到播放列表或分片（链接可能过期）")
            Capture.append("VEDL abort: 没有拿到任何分片")
            toast("下载失败：拿不到播放列表或分片（链接可能已过期）")
            return
        }

        // 去重按**去掉查询串的路径**：分片 URL 的 `q-signature` 每轮回访都会重签。
        val segments = LinkedHashMap<String, String>()
        val segDur = LinkedHashMap<String, Double>()
        for ((key, pair) in leaf.segmentsWithDur) {
            segments.putIfAbsent(key, pair.first)
            segDur[key] = pair.second
        }
        val firstCount = segments.size
        val deadline = System.currentTimeMillis() + MAX_TOTAL_MS
        var stall = 0
        var polls = 0
        while (!leaf.complete &&
            polls < MAX_POLLS && stall < STALL_ROUNDS && System.currentTimeMillis() < deadline
        ) {
            polls++
            Thread.sleep(POLL_MS)
            val plain = runCatching { fetchPlaylist(leaf.playlistUrl) }.getOrNull()
            if (plain == null) {
                stall++
                continue
            }
            val fresh = parseLeafSegments(plain, leaf.playlistUrl)
            val before = segments.size
            for ((key, pair) in fresh) {
                segments.putIfAbsent(key, pair.first)
                segDur[key] = pair.second
            }
            if (segments.size == before) stall++ else stall = 0
            if (plain.contains("#EXT-X-ENDLIST")) {
                Capture.append("VEDL endlist after polls=$polls")
                break
            }
        }
        Capture.append("VEDL segments=${segments.size} (first=$firstCount polls=$polls)")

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
        val totalDur = segments.keys.sumOf { segDur[it] ?: 0.0 }
        saveSegments(segments.values.toList(), key, totalDur.toInt(), leaf.keyUri != null)
    }

    private class Leaf(
        /** `segKey(url) -> (url, extinf秒数)`，保留顺序。 */
        val segmentsWithDur: LinkedHashMap<String, Pair<String, Double>>,
        val keyUri: String?,
        val playlistUrl: String,
        val complete: Boolean,
    )


    private fun collectSegments(playlistUrl: String, depth: Int): Leaf? {
        val text = fetchPlaylist(playlistUrl) ?: return null
        val segs = parseLeafSegments(text, playlistUrl)
        if (segs.isNotEmpty()) return Leaf(segs, HlsAes.keyUri(text), playlistUrl, text.contains("#EXT-X-ENDLIST"))

        if (depth + 1 > MAX_DEPTH) {
            Capture.append("VEDL abort: 子列表层数超过 $MAX_DEPTH")
            return null
        }
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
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
        return collectSegments(children.first(), depth + 1)
    }

    /** 解析叶子列表：`(segKey, (完整分片URL, EXTINF秒数))` 有序对列表转 LinkedHashMap。 */
    internal fun parseLeafSegments(playlist: String, baseUrl: String): LinkedHashMap<String, Pair<String, Double>> {
        val out = LinkedHashMap<String, Pair<String, Double>>()
        var pendingExtinf = 0.0
        for (raw in playlist.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF:")) {
                val num = line.removePrefix("#EXTINF:").substringBefore(',').trim()
                pendingExtinf = num.toDoubleOrNull() ?: 0.0
                continue
            }
            if (line.startsWith("#")) continue
            if (!isSegment(line)) {
                pendingExtinf = 0.0
                continue
            }
            val full = resolve(baseUrl, line)
            val key = full.substringBefore('?')
            out[key] = Pair(full, pendingExtinf)
            pendingExtinf = 0.0
        }
        return out
    }

    /** `.ts` / `.m4s` / 带查询串的 `.mp4` 分片都算。 */
    private fun isSegment(line: String): Boolean {
        val path = line.substringBefore('?')
        return path.endsWith(".ts") || path.endsWith(".m4s") || path.endsWith(".mp4")
    }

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
                val head = runCatching { String(body, Charsets.UTF_8) }.getOrNull()?.take(80) ?: "<binary>"
                Capture.append("VEDL decrypt-failed bytes=${body.size} head=$head")
                return null
            }
            val n = plain.lineSequence().count { it.trim().isNotEmpty() && !it.startsWith("#") }
            val end = if (plain.contains("#EXT-X-ENDLIST")) "ENDLIST" else "LIVE"
            Capture.append("VEDL playlist segments=$n $end aes=${HlsAes.keyUri(plain) != null}")
            plain
        } finally {
            c.disconnect()
        }
    }.getOrNull()

    private fun saveSegments(segments: List<String>, aesKey: ByteArray?, durationSec: Int, hasAes: Boolean) {
        // 本模块临时缓存文件与相册目录名都含 "kdkit"，不能被我们自己的 AntiDetect 骗成 isFile/exists=false
        AntiDetect.runUnfiltered { saveSegmentsInternal(segments, aesKey, durationSec, hasAes) }
    }

    private fun saveSegmentsInternal(segments: List<String>, aesKey: ByteArray?, durationSec: Int, hasAes: Boolean) {
        val baseName = "kdkit_${System.currentTimeMillis()}"
        val tmp = File(cacheDir(), "$baseName.ts").also { it.parentFile?.mkdirs() }
        var ok = 0
        var badKey = 0
        var missing = 0
        tmp.outputStream().buffered().use { out ->
            for ((i, seg) in segments.withIndex()) {
                val raw = fetchBytes(seg)
                if (raw == null) {
                    missing++
                    continue
                }
                val bytes = if (aesKey == null) raw else HlsAes.decrypt(aesKey, raw)
                if (bytes == null) {
                    badKey++
                    continue
                }
                out.write(bytes)
                ok++
                if (i % 10 == 0) Capture.append("VEDL progress $ok/${segments.size}")
            }
        }
        val durTxt = if (durationSec > 0) "${durationSec / 60}分${durationSec % 60}秒" else "未知时长"
        if (ok == 0) {
            tmp.delete()
            val reason = if (badKey > 0) "分片 AES 解密失败（密钥可能已过期）" else "所有分片都拉取失败"
            lastResult = LastResult(ok = false, fileName = "", bytes = 0,
                at = System.currentTimeMillis(), reason = reason, segments = 0, durationSec = durationSec)
            Capture.append("VEDL abort: $reason")
            toast("下载失败：$reason")
            return
        }

        // 无损重封装为通用 MP4（小米/HyperOS 相册与文件管理视频分类只稳定索引 .mp4，不显示 .ts）
        val mp4Tmp = File(cacheDir(), "$baseName.mp4")
        val remux = runCatching { TsMp4Muxer.remux(tmp, mp4Tmp) }
            .getOrElse { TsMp4Muxer.Result(false, reason = it.message ?: "重封装异常") }
        val useMp4 = remux.success && mp4Tmp.isFile && mp4Tmp.length() > 0L
        val toSave = if (useMp4) mp4Tmp else tmp
        val fileName = if (useMp4) "$baseName.mp4" else "$baseName.ts"
        val mime = if (useMp4) "video/mp4" else "video/mp2t"
        val size = toSave.length()
        val saved = saveToMovies(toSave, fileName, mime)
        tmp.delete()
        mp4Tmp.delete()

        val fullSegments = missing == 0 && badKey == 0 && ok == segments.size
        val complete = saved && fullSegments
        val reason: String? = when {
            !saved -> "写入相册失败（MediaStore 未成功落盘）"
            !fullSegments -> "只下全 $ok/${segments.size} 段（缺失 $missing 段、解密失败 $badKey 段），可能非完整视频"
            !useMp4 -> "未转成 MP4（${remux.reason.ifBlank { "非 H.264/AAC 流" }}），已保留原始 .ts"
            else -> null
        }
        lastResult = LastResult(
            ok = saved && fullSegments,
            fileName = if (saved) fileName else "",
            bytes = if (saved) size else 0,
            at = System.currentTimeMillis(),
            reason = reason,
            segments = ok,
            durationSec = durationSec,
            isMp4 = useMp4,
        )
        val msg = when {
            !saved -> "下载失败：写入相册失败"
            !useMp4 -> "已存为 TS 文件（部分相册不显示）：文件管理进 Movies/KdKit 打开 $fileName"
            fullSegments -> "已存 MP4 到 相册/Movies/KdKit：$ok/${segments.size}段 · 约$durTxt"
            else -> "已保存部分视频（MP4）到 相册/Movies/KdKit：$ok/${segments.size}段 · 约$durTxt（$reason）"
        }
        toast(msg)
        Capture.append("VEDL done $ok/${segments.size} bytes=$size dur=${durationSec}s complete=$complete aes=$hasAes saved=$saved mp4=$useMp4")
    }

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

    private fun toast(msg: String) {
        runCatching {
            val ctx = appContext() ?: return
            mainHandler.post {
                runCatching { android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show() }
            }
        }
    }

    /**
     * 打开相册查看已下载的视频。
     *
     * 旧实现用 `ACTION_VIEW` 打开 `content://media/external/video/media?bucketDisplayName=KdKit`
     * （没有相册应用接这种 URI），而 `.onFailure` 里 new 了一个 `ACTION_VIDEO_CAPTURE`（拍视频相机）
     * **却根本没调 `startActivity`**，于是点下去什么都没发生。
     * 现在依次尝试：系统视频列表 → SAF 文件管理器打开 `Movies/KdKit` 目录 → Toast 告知手动路径。
     */
    fun openDownloadsFolder(ctx: android.content.Context): Boolean {
        val tries = listOf<() -> android.content.Intent>(
            { android.content.Intent(android.content.Intent.ACTION_VIEW, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).apply { type = "video/*" } },
            { android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("content://com.android.externalstorage.documents/document/primary%3AMovies%2FKdKit")) },
        )
        for (make in tries) {
            val ok = runCatching {
                ctx.startActivity(make().addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    private fun cacheDir(): File =
        File(appContext()?.cacheDir ?: File("/data/local/tmp"), "vedl")

    private fun appContext(): android.content.Context? = runCatching {
        Class.forName("android.app.ActivityThread").getMethod("currentApplication")
            .invoke(null) as? android.content.Context
    }.getOrNull()
}
