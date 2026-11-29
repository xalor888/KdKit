package dev.xalor.kdkit.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import ui.feice.mochi.theme.MochiMaterials
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.theme.animateMochiColorScheme
import ui.feice.mochi.theme.darkColorScheme
import ui.feice.mochi.theme.lightColorScheme
import ui.feice.mochi.theme.mochiGlassMaterials

val LocalKdDark = staticCompositionLocalOf { false }

/**
 * 品牌种子色。Mochi 从它生成整套 MD3 Expressive 配色（浅色 / 深色各一套），
 * 所以我们不再手写任何色值 —— 换品牌色只改这一个常量。
 */
private val KdSeedColor = Color(0xFF2B6A5A)

/**
 * 主题入口 —— **全应用唯一**一次 `MochiTheme`。
 *
 * 这里只做两件事：
 *  1. `themeMode`（跟随系统 / 浅色 / 深色）→ 一套配色，切换时 420ms 平滑过渡，不瞬切；
 *  2. `glass`（设置里的「液态玻璃」）→ `mochiGlassMaterials()` 或纯色 `MochiMaterials()`。
 *
 * 玻璃配方（折射、边光、模糊、投影）全部由 Mochi 通过 Kyant backdrop 渲染；
 * 页面代码里不允许再出现 `if (glass)` / `if (dark)` 分支，否则就会出现「一半玻璃一半塑料」。
 *
 * 状态栏 / 导航栏图标明暗由 MochiTheme 自己按 `colors.isDark` 写窗口，
 * 所以 MainActivity 里那套 `WindowInsetsControllerCompat` 已经删掉了。
 */
@Composable
fun KdTheme(
    themeMode: String = UiPrefs.THEME_AUTO,
    glass: Boolean = true,
    content: @Composable () -> Unit,
) {
    val sysDark = isSystemInDarkTheme()
    val dark = when (themeMode) {
        UiPrefs.THEME_DARK -> true
        UiPrefs.THEME_LIGHT -> false
        else -> sysDark
    }
    val target = if (dark) darkColorScheme(keyColor = KdSeedColor) else lightColorScheme(keyColor = KdSeedColor)
    // 只有开启玻璃时才提供材料；关掉就整套退回纯色，组件外观不变、只是没有折射
    val materials = if (glass) mochiGlassMaterials() else MochiMaterials()

    CompositionLocalProvider(LocalKdDark provides dark) {
        MochiTheme(
            colors = animateMochiColorScheme(target),
            materials = materials,
            content = content,
        )
    }
}
