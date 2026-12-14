package dev.xalor.kdkit

import dev.xalor.kdkit.features.host.ImeFocusPolicy
import org.junit.Assert.assertTrue
import org.junit.Test

class ImeFocusPolicyTest {

    @Test
    fun `ime action never steals focus in either direction`() {
        assertTrue(ImeFocusPolicy.preserveFocus(true))
        assertTrue(ImeFocusPolicy.preserveFocus(false))
    }
}
