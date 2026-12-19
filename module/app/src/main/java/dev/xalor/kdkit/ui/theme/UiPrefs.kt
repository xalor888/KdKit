package dev.xalor.kdkit.ui.theme

import android.content.Context

/**
 * 设置应用**自己的**外观偏好（不是发给宿主的配置）。
 *
 * 为什么不走 `KdConfig`：那是"宿主进程要读的功能开关"，会被发布成 world-readable 文件；
 * 而"我这个设置页长什么样"只属于本应用，混进去会污染宿主配置表，也会让 `allOptions`
 * 门禁多出一堆没人认领的键。
 */
object UiPrefs {

    const val THEME_AUTO = "auto"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"

    const val GLASS_ON = "on"
    const val GLASS_OFF = "off"

    /**
     * 界面引擎。三套都能用，随时切，切完立刻重建（不需要重启应用）。
     *
     * * [ENGINE_MOCHI] —— 默认。iOS 26 分组列表 + 液态玻璃悬浮底栏；
     * * [ENGINE_MIUIX] —— HyperOS / MIUIX 那套 Card + SmallTitle + SwitchPreference；
     * * [ENGINE_M3]    —— 纯 Material 3，最"安卓原生"的一档。
     */
    const val ENGINE_MOCHI = "mochi"
    const val ENGINE_MIUIX = "miuix"
    const val ENGINE_M3 = "m3"

    /**
     * 底栏形态。
     *
     * * [BAR_FLOATING] —— 悬浮胶囊（Mochi 玻璃 / MIUIX FloatingNavigationBar / M3 圆角浮条）；
     * * [BAR_DOCKED]   —— 贴底整条（传统 NavigationBar）；
     * * [BAR_TABS]     —— 顶部 TabRow，底部不放东西。
     */
    const val BAR_FLOATING = "floating"
    const val BAR_DOCKED = "docked"
    const val BAR_TABS = "tabs"

    private const val NAME = "kdkit_ui"
    private const val KEY_THEME = "theme"
    private const val KEY_GLASS = "glass"
    private const val KEY_OOBE = "oobe_done"
    private const val KEY_OOBE_VER = "oobe_version"
    private const val KEY_ENGINE = "ui_engine"
    private const val KEY_BAR = "ui_bar"

    /**
     * 引导的版本号。**改了引导内容就把这个数字 +1** —— 已装用户升级后会再看一次。
     * 只存"完成到第几版"，所以从 1 升到 2 时老用户（存着 1）也会重新触发。
     */
    const val OOBE_VERSION = 2

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun theme(ctx: Context): String =
        prefs(ctx).getString(KEY_THEME, THEME_AUTO) ?: THEME_AUTO

    fun setTheme(ctx: Context, value: String) {
        prefs(ctx).edit().putString(KEY_THEME, value).apply()
    }

    /** 液态玻璃开关。关掉只是把材料换成纯色，布局和控件一个都不变。 */
    fun glass(ctx: Context): Boolean = prefs(ctx).getString(KEY_GLASS, GLASS_ON) != GLASS_OFF

    fun setGlass(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putString(KEY_GLASS, if (on) GLASS_ON else GLASS_OFF).apply()
    }

    fun engine(ctx: Context): String =
        prefs(ctx).getString(KEY_ENGINE, ENGINE_MOCHI) ?: ENGINE_MOCHI

    fun setEngine(ctx: Context, value: String) {
        prefs(ctx).edit().putString(KEY_ENGINE, value).apply()
    }

    fun barStyle(ctx: Context): String =
        prefs(ctx).getString(KEY_BAR, BAR_FLOATING) ?: BAR_FLOATING

    fun setBarStyle(ctx: Context, value: String) {
        prefs(ctx).edit().putString(KEY_BAR, value).apply()
    }

    val ENGINE_LABELS = listOf("Mochi（液态玻璃）", "MIUIX（HyperOS）", "Material 3")
    val ENGINE_KEYS = listOf(ENGINE_MOCHI, ENGINE_MIUIX, ENGINE_M3)
    val BAR_LABELS = listOf("悬浮胶囊", "贴底整条", "顶部标签")
    val BAR_KEYS = listOf(BAR_FLOATING, BAR_DOCKED, BAR_TABS)

    /** 引导是否已看到当前版本。 */
    fun oobeDone(ctx: Context): Boolean =
        prefs(ctx).getInt(KEY_OOBE_VER, 0) >= OOBE_VERSION

    /** 手动"重看引导"（关于页里那个入口）。 */
    fun resetOobe(ctx: Context) {
        prefs(ctx).edit().putInt(KEY_OOBE_VER, 0).apply()
    }

    fun setOobeDone(ctx: Context, done: Boolean) {
        if (done) {
            prefs(ctx).edit().putInt(KEY_OOBE_VER, OOBE_VERSION).apply()
            return
        }
        prefs(ctx).edit().putBoolean(KEY_OOBE, done).apply()
    }

    /** 主题下一档（auto → light → dark → auto），给顶栏那个按钮用。 */
    fun next(ctx: Context): String = when (theme(ctx)) {
        THEME_LIGHT -> THEME_DARK
        THEME_DARK -> THEME_AUTO
        else -> THEME_LIGHT
    }

    fun label(value: String): String = when (value) {
        THEME_LIGHT -> "浅色"
        THEME_DARK -> "深色"
        else -> "跟随系统"
    }
}
