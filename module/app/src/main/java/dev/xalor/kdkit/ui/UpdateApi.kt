package dev.xalor.kdkit.ui

/**
 * 极简的 GitHub 版本查询（「关于」页与单测共用）。
 *
 * **查自己的仓库**（`xalor888/KdKit`），不依赖 `Xposed-Modules-Repo`。
 * 2026-12-20 之前这里指向官方组织，一旦那边同步延迟或停止更新，
 * 模块就会永远提示"已是最新"—— 发布节奏应该由自己控制。
 *
 * tag 形态是 `<versionCode>-<versionName>`（如 `67-1.7.2`），也兼容历史的 `v1.4.3`。
 * 旧实现只 `removePrefix("v")`，遇到 `67-1.7.2` 会解析成 `67` 与 `1.7.2` 比 ——
 * 67 永远更大，于是又永远提示"有新版本"。
 */
internal object UpdateApi {
    private const val OWNER = "xalor888"
    private const val NAME = "KdKit"
    private const val API = "https://api.github.com/repos/$OWNER/$NAME/releases/latest"
    private const val REPO = "https://github.com/$OWNER/$NAME"
    val repoUrl: String get() = REPO

    private val TAG_RE = Regex("\"tag_name\"\\s*:\\s*\"([^\"]+)\"")
    private val LEADING_CODE_RE = Regex("^[0-9]+-(.+)$")

    fun fetchLatestTag(): String? = runCatching {
        val c = (java.net.URL(API).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 5000; readTimeout = 5000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "KdKit-Android")
        }
        try {
            if (c.responseCode in 200..299)
                TAG_RE.find(c.inputStream.bufferedReader().use { it.readText() })?.groupValues?.get(1)
            else null
        } finally { c.disconnect() }
    }.getOrNull()

    /** 把 `v1.4.3` / `17-1.5.4` 都归一成 `1.4.3` / `1.5.4`。 */
    internal fun versionOf(tag: String): String {
        val t = tag.trim().removePrefix("v").removePrefix("V")
        return LEADING_CODE_RE.find(t)?.groupValues?.get(1) ?: t
    }

    fun isNewer(tag: String, local: String): Boolean {
        val a = versionOf(tag).substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        val b = versionOf(local).substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrNull(i) ?: 0
            val y = b.getOrNull(i) ?: 0
            if (x != y) return x > y
        }
        return false
    }

    fun openReleases(ctx: android.content.Context) {
        runCatching {
            ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("$REPO/releases")))
        }
    }
}
