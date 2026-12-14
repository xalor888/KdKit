package dev.xalor.kdkit

import dev.xalor.kdkit.features.host.RemoveVipTabPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VipTabPolicyTest {

    @Test
    fun `vip tab is forced off only when the switch is on`() {
        assertTrue(RemoveVipTabPolicy.forceDisabled(true))
        assertFalse(RemoveVipTabPolicy.forceDisabled(false))
    }
}
