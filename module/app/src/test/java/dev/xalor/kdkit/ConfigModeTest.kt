package dev.xalor.kdkit

import dev.xalor.kdkit.config.ConfigChannel
import dev.xalor.kdkit.config.ConfigMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 设置入口/配置通道选择：内置注入模式必须固定走宿主内设置页，不能被独立模块应用截走。 */
class ConfigModeTest {

    @Test fun `embedded frameworks always prefer in-app settings`() {
        for (name in listOf("LSPatch", "LSPatch 1.2", "lspatch", "KdKit Zygisk", "")) {
            assertEquals("framework=$name", ConfigChannel.EMBEDDED_LOCAL, ConfigMode.channelFor(name))
            assertTrue("framework=$name", ConfigMode.preferInApp(name))
        }
    }

    @Test fun `missing framework name is treated as embedded local`() {
        assertEquals(ConfigChannel.EMBEDDED_LOCAL, ConfigMode.channelFor(null))
        assertTrue(ConfigMode.preferInApp(null))
    }

    @Test fun `root framework daemons keep remote channel and standalone app path`() {
        for (name in listOf("LSPosed", "LSPosed 2.0", "Vector", "Vector 2.2")) {
            assertEquals("framework=$name", ConfigChannel.FRAMEWORK_REMOTE, ConfigMode.channelFor(name))
            assertFalse("framework=$name", ConfigMode.preferInApp(name))
        }
    }
}
