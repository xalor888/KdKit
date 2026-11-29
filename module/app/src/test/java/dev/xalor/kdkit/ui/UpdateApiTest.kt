package dev.xalor.kdkit.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「检查更新」的版本比较。
 *
 * 2026-11-29 之前有两个连在一起的缺陷，都只有真机点一次才发现：
 *   1. 查的是个人仓库（停在 1.4.3），正式版发在官方仓库 ⇒ 永远"已是最新"；
 *   2. 官方仓库的 tag 是 `17-1.5.4`，旧实现按 `.` 切分后拿 `17` 比 `1.5.4`
 *      ⇒ 一旦改指向官方仓库，又会永远"有新版本"。
 */
class UpdateApiTest {

    @Test
    fun `official tag is normalized to version name`() {
        assertTrue(UpdateApi.versionOf("17-1.5.4") == "1.5.4")
        assertTrue(UpdateApi.versionOf("v1.4.3") == "1.4.3")
        assertTrue(UpdateApi.versionOf("1.5.4") == "1.5.4")
    }

    @Test
    fun `official tag compares by version not versionCode`() {
        assertFalse("同版本不能提示更新", UpdateApi.isNewer("17-1.5.4", "1.5.4"))
        assertTrue("高版本要提示", UpdateApi.isNewer("18-1.5.5", "1.5.4"))
        assertFalse("低版本不能提示", UpdateApi.isNewer("16-1.5.3", "1.5.4"))
    }

    @Test
    fun `legacy v tags still compare`() {
        assertTrue(UpdateApi.isNewer("v1.4.3", "1.4.2"))
        assertFalse(UpdateApi.isNewer("v1.4.3", "1.4.3"))
        assertFalse(UpdateApi.isNewer("v1.4.3", "1.5.0"))
    }

    @Test
    fun `numeric comparison is per segment`() {
        assertTrue("1.10 比 1.9 新（按数字不是按字符串）", UpdateApi.isNewer("20-1.10.0", "1.9.9"))
        assertTrue(UpdateApi.isNewer("17-2.0", "1.99.99"))
    }
}
