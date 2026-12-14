package dev.xalor.kdkit

import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.HookAudit
import dev.xalor.kdkit.util.HookHandles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * `enable()` 失败时必须“回滚 + 记整体失败”，而不是留一半钩子继续跑。
 *
 * 这条路径在真机上极难构造（要某个 feature 装到一半抛异常），但它一旦错了，
 * 症状是宿主行为被改了一半、UI 显示"安装失败"，且没有任何日志能对上号。
 */
class BaseFeatureRollbackTest {

    private class Fragile : SwitchFeature(
        id = "fragile_feature",
        title = "t",
        summary = "s",
        category = dev.xalor.kdkit.features.Category.HOST,
    ) {
        override fun install() {
            // 模拟"装了两条，第三条炸了"。
            HookHandles.add(id, { mark("first") })
            HookHandles.add(id, { mark("second") })
            throw IllegalStateException("third hook target vanished")
        }
    }

    private class Healthy : SwitchFeature(
        id = "healthy_feature",
        title = "t",
        summary = "s",
        category = dev.xalor.kdkit.features.Category.HOST,
    ) {
        override fun install() {
            HookHandles.add(id, { mark("healthy") })
        }
    }

    @Before fun reset() {
        HookAudit.reset()
        HookHandles.reset()
        undone.clear()
    }

    @After fun cleanup() {
        HookAudit.reset()
        HookHandles.reset()
    }

    @Test fun `failed install rolls back only its own hooks`() {
        val healthy = Healthy()
        healthy.enable()
        val fragile = Fragile()
        fragile.enable()

        assertEquals("自己的两条必须撤掉", 0, HookHandles.count("fragile_feature"))
        assertEquals("别的功能的钩子不能动", 1, HookHandles.count("healthy_feature"))
        assertFalse(fragile.isInstalled)
        assertTrue(healthy.isInstalled)
        assertTrue(HookAudit.isFeatureFailed("fragile_feature"))
        assertFalse(HookAudit.isFeatureFailed("healthy_feature"))
    }

    @Test fun `retry drops stale hooks from the failed attempt`() {
        HookHandles.add("fragile_feature", { mark("stale") })
        HookAudit.markFeatureFailed("fragile_feature")

        // 第二次安装成功（这里用"已经能装上"的同类对象模拟）。
        val ok = object : SwitchFeature(
            id = "fragile_feature",
            title = "t",
            summary = "s",
            category = dev.xalor.kdkit.features.Category.HOST,
        ) {
            override fun install() {
                HookHandles.add(id, { mark("fresh") })
            }
        }
        ok.enable()
        assertTrue(ok.isInstalled)
        assertEquals("旧的一批必须先撤掉，只剩这次装上的", 1, HookHandles.count("fragile_feature"))
    }

    companion object {
        private val undone = java.util.Collections.synchronizedList(mutableListOf<String>())
        private fun mark(what: String) {
            undone += what
        }
    }
}
