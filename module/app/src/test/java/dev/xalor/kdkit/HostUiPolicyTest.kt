package dev.xalor.kdkit

import dev.xalor.kdkit.features.host.HostUiPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostUiPolicyTest {

    @Test
    fun `icon containers only get their pure colour background recoloured`() {
        assertTrue(HostUiPolicy.onlyRecolorContainerBackground(true, true))
        assertFalse(HostUiPolicy.onlyRecolorContainerBackground(true, false))
        assertFalse(HostUiPolicy.onlyRecolorContainerBackground(false, true))
    }

    @Test
    fun `page root stays surface while cards use elevated`() {
        val surface = 0xFF10121A.toInt()
        val elevated = 0xFF232734.toInt()
        assertEquals(
            surface,
            HostUiPolicy.targetSurface(isRoot = true, rounded = true, areaFraction = 1f, surface = surface, elevated = elevated),
        )
        assertEquals(
            elevated,
            HostUiPolicy.targetSurface(isRoot = false, rounded = true, areaFraction = 0.2f, surface = surface, elevated = elevated),
        )
        assertEquals(
            elevated,
            HostUiPolicy.targetSurface(isRoot = false, rounded = false, areaFraction = 0.5f, surface = surface, elevated = elevated),
        )
    }

}
