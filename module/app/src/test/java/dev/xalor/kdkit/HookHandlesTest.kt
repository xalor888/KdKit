package dev.xalor.kdkit

import dev.xalor.kdkit.util.HookHandles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * 功能级回滚的底座：每个 feature 只撤自己的钩子，单条失败不影响其余条。
 *
 * 为什么这层必须单测：真机上"install 抛异常"很难构造，而回滚错了的表现是
 * **其他功能的钩子被一起撤掉**（症状完全不相关，且只在启动时出现一次）。
 */
class HookHandlesTest {

    @Before fun reset() = HookHandles.reset()
    @After fun cleanup() = HookHandles.reset()

    @Test fun `unhookAll only removes its own owner`() {
        val undone = mutableListOf<String>()
        HookHandles.add("a", { undone += "a1" })
        HookHandles.add("a", { undone += "a2" })
        HookHandles.add("b", { undone += "b1" })

        assertEquals(2, HookHandles.unhookAll("a"))
        assertEquals(listOf("a1", "a2"), undone)
        assertEquals(0, HookHandles.count("a"))
        assertEquals(1, HookHandles.count("b"))
    }

    @Test fun `one failing unhook does not stop the rest`() {
        val undone = mutableListOf<String>()
        HookHandles.add("f", { undone += "one" })
        HookHandles.add("f", { throw IllegalStateException("framework refused") })
        HookHandles.add("f", { undone += "three" })

        assertEquals(2, HookHandles.unhookAll("f"))
        assertEquals(listOf("one", "three"), undone)
        assertEquals(0, HookHandles.count("f"))
    }

    @Test fun `unhookAll on unknown owner is a no-op`() {
        assertEquals(0, HookHandles.unhookAll("never-installed"))
    }

    @Test fun `second unhook is a no-op`() {
        var n = 0
        HookHandles.add("g", { n++ })
        assertEquals(1, HookHandles.unhookAll("g"))
        assertEquals(0, HookHandles.unhookAll("g"))
        assertEquals(1, n)
    }
}
