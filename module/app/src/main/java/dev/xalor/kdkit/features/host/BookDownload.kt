package dev.xalor.kdkit.features.host

import android.app.Activity
import android.content.ContentValues
import android.graphics.Color
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.Xp
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 书籍（答案页 / 整本图片浏览页）**整本下载**。
 *
 * ### 数据从哪来（不是自己拼 URL）
 *
 * 两个页面都已经把"这一本有哪几页、每页的图 URL 是什么"握在手里，本功能只是把它们取出来：
 *
 *  * 整本图片浏览页 `BookCompleteDetailsPictureBrowseActivity`
 *    —— 字段 `Z0:ArrayList<String>`（页图 URL 列表）与 `H0:String`（bookId）。
 *    三棵树（1860/7112/7120）字段名与行号一致（`Z0` 在 `:94`、`H0` 在 `:38`），
 *    只有类名搬包（`activity.scan.activity` → `bookdetail.pages.picture`）。
 *  * 答案页 `CheckHomeworkAdapter.f(List, String)`（`bookdetail/pages/answer`）
 *    —— 第一个形参就是这一本的页图 URL 列表，第二个是 bookId。
 *
 * **不改服务端鉴权**：下载的就是 App 自己正在显示的那张图。服务端给低清/带水印，
 * 落盘的也是那一张 —— 这一点写进 README，不做任何"换 URL 拿原图"的事。
 *
 * ### 落盘
 *
 * `MediaStore.Images` + `RELATIVE_PATH=Pictures/KdKit`，文件名 `<bookId>_<page>.jpg`。
 * 走 MediaStore 而不是直接写 `/sdcard`：Android 10+ 的分区存储下前者不需要任何权限，
 * 后者要 `WRITE_EXTERNAL_STORAGE`（在 Android 16 上已无效）。
 *
 * ### 入口
 *
 * 页面 `onResume` 后往 decorView 上挂一个「下载整本」悬浮按钮（仅这两个页面）。
 * 点一次按顺序下载全部页，进度写在按钮上，结果同时进 logcat 与抓取文件。
 */
object BookDownload : SwitchFeature(
    id = "book_download",
    title = "书籍整本下载",
    summary = "在书籍答案页/整本图片浏览页加「下载整本」按钮，把 App 正在显示的每页图存到 Pictures/KdKit",
    category = Category.HOST,
    defaultOn = true,
    hot = true,
) {
    private const val BOOK_ACTIVITY =
        "com.kuaiduizuoye.scan.activity.scan.activity.BookCompleteDetailsPictureBrowseActivity"
    private const val ANSWER_ADAPTER = "com.kuaiduizuoye.scan.adapter.CheckHomeworkAdapter"
    private const val ALBUM = "KdKit"
    private const val BTN_TAG = "kdkit_download_book"

    // 两个都必须是 lazy：`object` 的初始化在 JVM 单测里也会跑，而 `Looper.getMainLooper()`
    // 在 android.jar 的桩实现里直接抛 `RuntimeException("Stub!")` —— 一旦写成字段初始化，
    // `FeatureRegistry` 的静态初始化就会连带炸掉（`SettingsCopyTest` 全体 NoClassDefFoundError）。
    private val io: java.util.concurrent.ExecutorService by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "kdkit-book-download").apply { isDaemon = true }
        }
    }
    private val main: Handler by lazy { Handler(Looper.getMainLooper()) }

    override fun install() {
        val g = id
        var n = 0

        // 1) 整本图片浏览页：onResume 之后挂按钮（此时 Z0/H0 已经由 onCreate 填好）。
        //
        // **必须钩具体页面类，不能钩 `android.app.Activity`** —— 宿主自己重写了
        // `onResume()` 且不调 `super.onResume()`（`BookCompleteDetailsPictureBrowseActivity:14712`），
        // 钩基类永远不会触发。这是 WebInjector 里同一个坑（见它的类注释）。
        val onResume: (dev.xalor.kdkit.hook.HookParam) -> Unit = { p ->
            val act = p.thisObject as? Activity
            if (act != null) {
                val urls = readStringList(act, "Z0")
                KdLog.i("BookDownload: onResume ${act.javaClass.simpleName} urls=${urls.size}")
                if (urls.isNotEmpty()) attachButton(act, readString(act, "H0"), urls)
            } else {
                KdLog.w("BookDownload: onResume without Activity (${p.thisObject?.javaClass?.name})")
            }
        }
        if (Xp.hook(BOOK_ACTIVITY, "onResume", gate = g, onAfter = onResume)) n++
        // `onResume` 在本页面实测**没有触发**（2026-12-07 00:01 真机：钩子装上、日志无回调，
        // 同一次启动里 `onCreate` 明确跑过 —— `Bundle` 栈里有 `onCreate(SourceFile:66)`）。
        // 所以再挂一条 `onCreate` 的 after：`Z0`/`H0` 正是在 `onCreate` 里从 Intent 填的，
        // 这个时机比 `onResume` 更早也更可靠。
        if (Xp.hook(BOOK_ACTIVITY, "onCreate", android.os.Bundle::class.java, gate = g, onAfter = onResume)) n++
        // HD 子类（`...ActivityHD`）**没有**重写 `onResume`（三棵树都只多一个字段），
        // 所以钩基类那一条对它同样生效 —— 不需要也不应该再钩一个不存在的重写。

        // 2) 答案页：adapter 拿到 URL 列表时记下来，并在它的 RecyclerView 上挂按钮。
        val listCls = java.util.List::class.java
        if (Xp.hook(ANSWER_ADAPTER, "f", listCls, String::class.java, gate = g, onAfter = { p ->
                val urls = (p.args.getOrNull(0) as? List<*>)?.mapNotNull { it as? String } ?: return@hook
                if (urls.isEmpty()) return@hook
                val bookId = p.args.getOrNull(1) as? String
                val adapter = p.thisObject ?: return@hook
                val view = runCatching {
                    adapter.javaClass.getField("itemView").get(adapter)
                }.getOrNull() as? View
                val root = rootOf(adapter) ?: view?.rootView ?: return@hook
                val act = contextActivity(root) ?: return@hook
                attachButton(act, bookId, urls, anchor = root)
            })
        ) n++

        KdLog.i("BookDownload installed ($n hooks)")
    }

    // ── 宿主字段读取（字段名三棵树一致，见类注释） ──────────────────────────────

    private fun readStringList(act: Activity, field: String): List<String> = runCatching {
        @Suppress("UNCHECKED_CAST")
        (act.javaClass.getField(field).get(act) as? ArrayList<String>)?.toList()
    }.getOrNull() ?: emptyList()

    private fun readString(act: Activity, field: String): String? =
        runCatching {
            val f = runCatching { act.javaClass.getField(field) }
                .getOrElse { act.javaClass.getDeclaredField(field).apply { isAccessible = true } }
            f.get(act) as? String
        }.getOrNull()

    private fun rootOf(adapter: Any): View? = runCatching {
        adapter.javaClass.getField("itemView").get(adapter) as? View
    }.getOrNull()?.rootView

    private fun contextActivity(v: View): Activity? {
        var c = v.context
        while (c is android.content.ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return c as? Activity
    }

    /** 只有这两个页面（含 HD 子类）才挂按钮。 */
    private fun isBookActivity(act: Activity): Boolean {
        var c: Class<*>? = act.javaClass
        while (c != null) {
            if (c.name == "com.kuaiduizuoye.scan.bookdetail.pages.picture.BookCompleteDetailsPictureBrowseActivity" ||
                c.name == "com.kuaiduizuoye.scan.activity.scan.activity.BookCompleteDetailsPictureBrowseActivity"
            ) return true
            c = c.superclass
        }
        return false
    }

    // ── 按钮 ────────────────────────────────────────────────────────────────

    private fun attachButton(
        act: Activity,
        bookId: String?,
        urls: List<String>,
        anchor: View? = null,
    ) {
        val root = anchor ?: (act.window?.decorView as? ViewGroup) ?: return
        if (root.findViewWithTag<View>(BTN_TAG) != null) return
        val ctx = act
        val btn = TextView(ctx).apply {
            tag = BTN_TAG
            text = "下载整本 (${urls.size} 页)"
            setTextColor(Color.WHITE)
            textSize = 13f
            setBackgroundColor(0xCC1F6FEB.toInt())
            gravity = Gravity.CENTER
            setPadding(36, 22, 36, 22)
            setOnClickListener { v -> startDownload(v as TextView, bookId, urls) }
        }
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            setMargins(0, 0, 32, 220)
        }
        runCatching { (root as ViewGroup).addView(btn, lp) }
            .onFailure { KdLog.w("BookDownload: addView failed: $it") }
    }

    private fun startDownload(btn: TextView, bookId: String?, urls: List<String>) {
        if (!downloading.compareAndSet(false, true)) return
        val safeId = (bookId ?: "book").ifBlank { "book" }
        btn.text = "下载中 0/${urls.size}"
        Capture.append("BOOKDL start book=$safeId pages=${urls.size}")
        io.execute {
            var ok = 0
            urls.forEachIndexed { i, url ->
                val done = save(url, "${safeId}_${i + 1}.jpg")
                if (done) ok++
                main.post { btn.text = "下载中 ${i + 1}/${urls.size}" }
            }
            downloading.set(false)
            val msg = "已保存 $ok/${urls.size} → Pictures/$ALBUM"
            KdLog.i("BookDownload: $msg")
            Capture.append("BOOKDL done $msg")
            main.post { btn.text = msg }
        }
    }

    private val downloading = AtomicBoolean(false)

    /** 单页落盘：MediaStore（API 29+ 免权限）。 */
    private fun save(url: String, name: String): Boolean = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "KdKit")
        }
        try {
            if (conn.responseCode !in 200..299) {
                KdLog.w("BookDownload: HTTP ${conn.responseCode} for $name")
                return false
            }
            val resolver = appContext()?.contentResolver ?: return false
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            resolver.openOutputStream(uri)?.use { out ->
                conn.inputStream.use { it.copyTo(out, 64 * 1024) }
            } ?: return false
            resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            true
        } finally {
            conn.disconnect()
        }
    }.getOrElse {
        KdLog.w("BookDownload: $name failed: ${it.javaClass.simpleName} ${it.message}")
        false
    }

    private fun appContext(): android.content.Context? = runCatching {
        Class.forName("android.app.ActivityThread").getMethod("currentApplication")
            .invoke(null) as? android.content.Context
    }.getOrNull()
}
