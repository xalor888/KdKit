package dev.xalor.kdkit.features.ads

import dev.xalor.kdkit.HostMap
import dev.xalor.kdkit.config.KdOption
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.Xp

/**
 * 7.13.0 新增推广位的清理 + 整张清理清单的汇总。
 *
 * ### 为什么单独一个功能
 *
 * 7.12.0 之前，"去广告"的每个钩点都很直白（开屏控制器、广告位读取、页签广告……），
 * 一个 object 一类。7.13.0 重新设计首页后新增了一个**顶栏 VIP 标签页**：
 * `MainAiTitleTabView` 里第 3 个 tab（`TAG_VIP_TAB = 2`），由
 * `AiVipTabConfig.isEnabled()` 决定显示与否；它是 H5 页 `AiVipPageFragment` 的入口，
 * 既不经过广告位读取，也不经过会员支付弹窗，所以旧功能一个都盖不到。
 *
 * 这里只做两件事：
 *  1. 钩 `AiVipTabConfig.isEnabled()` → `false`：顶栏入口不显示，`ViewPager` 也不加
 *     第 3 页（`MainAiFragStateAdapter.d(enabled, …)` 同时收 false）；
 *  2. 把 [CleanupList] 作为**可编辑配置**暴露出来，并在启动时打印一行"这次清哪些"，
 *     这样功能核查表里"广告/VIP 清理"是**一张清单**而不是十几个互不相干的开关。
 */
object PromoClean : SwitchFeature(
    id = "promo_clean",
    title = "推广清理清单",
    summary = "统一管理要清掉的推广位；7.13 新增首页顶栏 VIP 入口，清单里可逐项关闭",
    category = Category.ADS,
    defaultOn = true,
    hot = true,
) {
    private const val VIP_TAB_CONFIG = "com.kuaiduizuoye.scan.viptab.api.AiVipTabConfig"

    override val options: List<KdOption> = listOf(
        KdOption(
            key = "promo_clean_list",
            title = "清理清单",
            summary = "逗号分隔：要清掉哪些推广位。留空=全部保留。改完需重开快对",
            kind = KdOption.Kind.STRING,
            default = CleanupList.DEFAULT_RAW,
        ),
    )

    override fun install() {
        val g = id
        var n = 0

        val keys = CleanupList.keys()
        KdLog.i("PromoClean list=${keys.joinToString(",")}")
        Capture.mark("PROMO clean list=${keys.joinToString(",")}")
        CleanupList.unknownKeys().takeIf { it.isNotEmpty() }?.let {
            KdLog.w("PromoClean: unknown entries in ${CleanupList.KEY}: ${it.joinToString(",")}")
        }

        // 首页顶栏 VIP 入口（7.13.0 新增）。`isEnabled()` 是唯一判定点：
        // `MainAiContainFragment.v0()` / `w0()` 都先问它，再决定 `setVipTabState(...)`
        // 与 `MainAiFragmentStateAdapter.d(...)` 的第 3 页。返回 false 时两处一起收。
        // `AiVipTabConfig` 是 **7.13.0 才新增**的类。7.12 及更早的宿主里没有它，
        // `clazzOrNull` 返回 null、钩子静默不装 —— 之前只有一行 warn，
        // 用户看到"功能已启用"但实际什么都没发生（2026-12-20 收尾时发现）。
        //
        // 现在按版本分流：老宿主直接跳过这一项（不算失败），
        // 因为**顶栏 VIP 入口本来就是 7.13 才有的东西**，老版本上不存在可清的目标。
        val newerHost = HostMap.side() in setOf(
            HostMap.HostSide.SEVEN130,
            HostMap.HostSide.SEVEN140,
            HostMap.HostSide.BETA62413,
        )
        val cfg = if (newerHost) Xp.clazzOrNull(VIP_TAB_CONFIG) else null
        if (!newerHost) {
            KdLog.i("PromoClean: 宿主早于 7.13，没有顶栏 VIP 入口，跳过（不是失败）")
        } else if (cfg == null) {
            KdLog.w("PromoClean: $VIP_TAB_CONFIG not found（7.13 上不应出现，检查混淆名）")
        } else if (CleanupList.allows("vip.homeTab") && Xp.hook(
                VIP_TAB_CONFIG, "isEnabled", gate = g, onBefore = { p ->
                    if (Xp.returnsBoolean(p)) {
                        p.result = false
                        if (dev.xalor.kdkit.util.RateLimit.firstN("promo.vipTab", 5)) {
                            KdLog.i("PromoClean: hid home title VIP tab")
                            Capture.append("PROMO hid home title VIP tab")
                        }
                    }
                },
            )
        ) n++

        KdLog.i("PromoClean installed ($n hooks)")
    }
}
