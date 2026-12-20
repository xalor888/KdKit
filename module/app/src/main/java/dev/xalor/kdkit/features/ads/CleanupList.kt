package dev.xalor.kdkit.features.ads

import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.util.RawListMemo

/**
 * 广告 / 会员推广清理的**唯一清单**。
 *
 * 为什么要有它：7.13.0 重新加回了大量推广位（开屏、插屏、信息流、首页顶栏 VIP 入口、
 * 「我的」页会员卡/商城横幅/视频特权弹窗）。如果每个版本都在各个功能里硬编码一条
 * 一条新的 `Xp.hook`，下一次 R8 再重排时既找不到、也无法按用户需要关掉。
 * 这里把"清什么"收成一张**命名清单**：
 *
 *  * 配置键 `promo_clean_list`（逗号分隔）决定哪些条目**安装钩子**；
 *  * 条目名是稳定语义 id，不是混淆类名；新增一个推广位只加一条 [Entry]；
 *  * 各功能在自己的 `install()` 里用 [allows] 判断，而不是各自再抄一遍开关。
 *
 * 清单变化在**下次启动快对时**生效（钩子只在进程启动时安装一次）；这是有意的：
 * 清理清单是"装哪些钩子"的集合，不是热开关。每个功能自己的开关仍是热开关。
 */
object CleanupList {

    const val KEY = "promo_clean_list"

    data class Entry(
        /** 稳定 id：出现在配置串、日志与设置页里。 */
        val key: String,
        /** 一句话说明清掉的是什么。 */
        val label: String,
        /** 默认是否启用。 */
        val defaultOn: Boolean = true,
    )

    /**
     * 全部可清理项。**顺序即设置页展示顺序**。
     *
     * 这些键分别由哪些功能消费：
     *  * `ad.*` —— `features/ads/AdFeatures.kt` 的对应 object；
     *  * `popup.server` —— `PopwinGate`；
     *  * `vip.*` —— `VipPromo` 的对应代码块；
     *  * `vip.homeTab` —— `PromoClean`（7.13.0 新增的首页顶栏 VIP 入口）。
     */
    val ENTRIES: List<Entry> = listOf(
        Entry("ad.splash", "开屏广告"),
        Entry("ad.slot", "广告位配置"),
        Entry("ad.tab", "页签广告"),
        Entry("ad.banner", "首页/我的横幅"),
        Entry("ad.popup", "弹窗广告"),
        Entry("ad.feed", "信息流广告"),
        Entry("ad.sdk", "第三方广告 SDK", defaultOn = false),
        Entry("popup.server", "服务端弹窗（广告/销售类）", defaultOn = false),
        Entry("vip.payDialog", "底部会员支付弹窗"),
        Entry("vip.membershipCard", "「我的」页会员卡"),
        Entry("vip.mallBanner", "「我的」页商城横幅"),
        Entry("vip.mineCardLottie", "会员卡动态卡面"),
        Entry("vip.videoPrivilege", "视频页开通 VIP 弹窗"),
        Entry("vip.playerMask", "播放器 VIP 蒙层"),
        Entry("vip.promoH5", "页面内推广容器"),
        Entry("vip.homeTab", "首页顶栏 VIP 入口"),
    )

    /** 默认清单：除"会断第三方 SDK / 服务端业务弹窗"的两项外，其余全开。 */
    val DEFAULT: List<String> = ENTRIES.filter { it.defaultOn }.map { it.key }

    val DEFAULT_RAW: String = DEFAULT.joinToString(",")

    private val memo = RawListMemo()

    /** 当前配置解析出的键集合（保留原始顺序、去重）。 */
    fun keys(): List<String> {
        val raw = KdConfig.getString(KEY, DEFAULT_RAW)
        return memo.get(raw) { s ->
            s.split(',', ';', ' ', '|', '\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }
    }

    /** 某个条目是否被清单选中。清单为空 ⇒ 全部不装（用户明确要求"什么都不清"）。 */
    fun allows(key: String): Boolean = key in keys()

    /** 诊断/设置页：当前清单里未知的键（多半是拼写错误）。 */
    fun unknownKeys(): List<String> {
        val known = ENTRIES.map { it.key }.toSet()
        return keys().filter { it !in known }
    }
}
