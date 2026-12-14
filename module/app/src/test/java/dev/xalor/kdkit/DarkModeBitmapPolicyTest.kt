package dev.xalor.kdkit

import dev.xalor.kdkit.features.host.DarkMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 深色模式位图压暗的边界（纯函数，不依赖 Android View）。
 *
 * 旧判据 `mean > 0.45 && (spread < 0.45 || flatStrip)` 的 spread 上限是 0.45，
 * 而插画/图标底图的方差通常就落在这条带里 ⇒ 整块被 MULTIPLY 压黑（2026-12-13 真机截图）。
 * 新判据只接受"纯色条"或"近纯白"；这三条断言分别代表真机上的一类背景。
 */
class DarkModeBitmapPolicyTest {

    @Test fun `flat strip is always safe to darken`() {
        // 1px 高的白色 tab 条：均值/方差受采样影响，但语义一定是"底色"。
        assertTrue(DarkMode.shouldDarkenBitmap(mean = 0.51f, spread = 0.40f, flatStrip = true))
    }

    @Test fun `near white background is darkened`() {
        assertTrue(DarkMode.shouldDarkenBitmap(mean = 0.93f, spread = 0.08f, flatStrip = false))
        assertTrue(DarkMode.shouldDarkenBitmap(mean = 0.60f, spread = 0.11f, flatStrip = false))
    }

    @Test fun `illustration like bitmap is not darkened`() {
        // 旧判据下 spread=0.25、mean=0.75 会被压暗；新判据必须放过。
        assertFalse(DarkMode.shouldDarkenBitmap(mean = 0.75f, spread = 0.25f, flatStrip = false))
    }

    @Test fun `already dark or low contrast bitmap is not darkened`() {
        assertFalse(DarkMode.shouldDarkenBitmap(mean = 0.30f, spread = 0.05f, flatStrip = false))
        assertFalse(DarkMode.shouldDarkenBitmap(mean = 0.54f, spread = 0.10f, flatStrip = false))
    }
}
