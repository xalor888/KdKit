package dev.xalor.kdkit.config

/**
 * 宿主进程实际可用的配置通道。
 *
 * 同一个模块会以三种方式跑在快对进程里：
 *  * **LSPatch 内嵌 / Zygisk**：模块代码与宿主同进程，没有框架守护进程，框架 remote prefs
 *    恒为空；只有宿主自己的 `kdkit_host` 才代表**当前这个快对实例**的配置
 *    （双开 / 应用分身「数据独立」时各自是不同实例，也各写各的）。
 *  * **LSPosed / Vector**：配置在框架的 remote prefs 里，独立设置应用通过 XposedService 写。
 */
enum class ConfigChannel {
    FRAMEWORK_REMOTE,
    EMBEDDED_LOCAL,
}

object ConfigMode {
    /** 框架名 → 配置通道。空名（框架没上报）按内置本地处理，绝不让配置写丢。 */
    fun channelFor(frameworkName: String?): ConfigChannel {
        val name = frameworkName?.trim().orEmpty()
        if (name.isEmpty()) return ConfigChannel.EMBEDDED_LOCAL
        val lower = name.lowercase()
        if (lower.contains("lspatch") || lower.contains("kdkit zygisk")) {
            return ConfigChannel.EMBEDDED_LOCAL
        }
        return ConfigChannel.FRAMEWORK_REMOTE
    }

    /**
     * 设置入口是否固定走宿主内内置设置页。
     *
     * 免 root 内置模式没有跨进程配置通道：独立 KdKit 设置应用写的是它自己的 prefs，
     * 再通过 Intent 拉起宿主去推送 —— 双开 / 应用分身「数据独立」时它拉起的是另一个
     * 用户/实例，对当前宿主毫无作用。所以内置模式下永远不跳独立应用，直接改当前宿主。
     */
    fun preferInApp(frameworkName: String?): Boolean =
        channelFor(frameworkName) == ConfigChannel.EMBEDDED_LOCAL
}
