package dev.xalor.kdkit.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme as miuixDark
import top.yukonga.miuix.kmp.theme.lightColorScheme as miuixLight

/**
 * 三套界面引擎各自的主题入口。
 *
 * 为什么需要它：Mochi 自带一套 MD3 Expressive 配色、MIUIX 自带 HyperOS 配色、
 * Material 3 用官方配色。三套的 `CompositionLocal` 不通用，所以**每套引擎各包一层**，
 * 页面代码只认自己那套的 token（Mochi 页面写 `MochiTheme`，MIUIX 页面写 `MiuixTheme`，
 * M3 页面写 `MaterialTheme`），互不越界。
 *
 * 引擎选择存在 [UiPrefs]（本应用私有），与发给宿主的 `KdConfig` 完全无关。
 */
@Composable
fun KdEngineTheme(
    engine: String,
    themeMode: String,
    glass: Boolean,
    content: @Composable () -> Unit,
) {
    when (engine) {
        UiPrefs.ENGINE_MIUIX -> MiuixEngineTheme(themeMode, content)
        UiPrefs.ENGINE_M3 -> M3EngineTheme(themeMode, content)
        else -> KdTheme(themeMode = themeMode, glass = glass, content = content)
    }
}

@Composable
private fun MiuixEngineTheme(themeMode: String, content: @Composable () -> Unit) {
    val dark = resolveDark(themeMode)
    MiuixTheme(
        colors = if (dark) miuixDark() else miuixLight(),
        content = content,
    )
}

@Composable
private fun M3EngineTheme(themeMode: String, content: @Composable () -> Unit) {
    val dark = resolveDark(themeMode)
    val ctx = LocalContext.current
    // Android 12+ 用壁纸取色；取不到（模拟器 / 老系统）就退回种子色。
    val scheme = runCatching {
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    }.getOrElse {
        if (dark) darkColorScheme(primary = M3Seed) else lightColorScheme(primary = M3Seed)
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
private fun resolveDark(themeMode: String): Boolean = when (themeMode) {
    UiPrefs.THEME_DARK -> true
    UiPrefs.THEME_LIGHT -> false
    else -> isSystemInDarkTheme()
}

private val M3Seed = Color(0xFF2B6A5A)
