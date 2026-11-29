package dev.xalor.kdkit.ui

/**
 * 极简的 GitHub 版本查询（「关于」页与单测共用）。
 *
 * **查的是官方仓库**，不是个人仓库：正式版只发到 `Xposed-Modules-Repo`，
 * 个人仓库停在 1.4.3。2026-11-29 之前这里指向个人仓库，于是装 1.5.4 也永远
 * 提示"已是最新"。
 *
 * tag 有两种形态：官方仓库的 `17-1.5.4`（`<versionCode>-<versionName>`）与
 * 历史的 `v1.4.3`。旧实现只 `removePrefix("v")`，遇到 `17-1.5.4` 会解析成
 * `17` 与 `1.5.4` 比 —— 17 永远更大，于是又永远提示"有新版本 17-1.5.4"。
 */
internal object UpdateApi {
    private const val OWNER = "Xposed-Modules-Repo"
    private const val NAME = "io.github.xalor888.kdkit"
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
