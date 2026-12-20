package dev.xalor.kdkit

import dev.xalor.kdkit.features.ads.CleanupList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 清理清单的**静态契约**（不碰 Xposed / 不读设备配置）。
 *
 * 这些断言盯的是"清单本身"而不是解析器：
 *  * 每个条目必须有稳定 id，且默认清单里不能出现未登记项；
 *  * 7.13.0 新增的首页顶栏 VIP 入口必须在默认清单里（否则默认配置下它不会被清掉）；
 *  * "会改变第三方 SDK / 服务端业务弹窗"的两项必须默认关（避免一装就断登录）。
 */
class PromoCleanListTest {

    @Test
    fun `entry keys are unique and non blank`() {
        val keys = CleanupList.ENTRIES.map { it.key }
        assertEquals("清理项 id 不能重复", keys.size, keys.toSet().size)
        assertTrue("清理项 id 不能为空", keys.all { it.isNotBlank() })
    }

    @Test
    fun `default list only contains known entries`() {
        val known = CleanupList.ENTRIES.map { it.key }.toSet()
        assertTrue("默认清单里出现未登记项：${CleanupList.DEFAULT - known}", known.containsAll(CleanupList.DEFAULT))
    }

    @Test
    fun `home vip tab is cleaned by default`() {
        assertTrue(
            "7.13.0 首页顶栏 VIP 入口（AiVipTabConfig.isEnabled）默认就要清掉",
            "vip.homeTab" in CleanupList.DEFAULT,
        )
    }

    @Test
    fun `sdk and server popup are opt-in`() {
        assertFalse("广告 SDK 阻断默认关（会波及微信/QQ 登录）", "ad.sdk" in CleanupList.DEFAULT)
        assertFalse("服务端业务弹窗默认关（年级/升级提示是业务不是广告）", "popup.server" in CleanupList.DEFAULT)
    }

    @Test
    fun `default entries cover every ad surface the module implements`() {
        val required = listOf(
            "ad.splash", "ad.slot", "ad.tab", "ad.banner", "ad.popup", "ad.feed",
            "vip.payDialog", "vip.membershipCard", "vip.mallBanner", "vip.mineCardLottie",
            "vip.videoPrivilege", "vip.playerMask", "vip.homeTab",
        )
        val missing = required.filterNot { it in CleanupList.DEFAULT }
        assertTrue("默认清单漏了这些清理项：$missing", missing.isEmpty())
    }
}
