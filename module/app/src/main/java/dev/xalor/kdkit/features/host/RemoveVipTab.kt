package dev.xalor.kdkit.features.host

import android.view.View
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.Xp

/**
 * 隐藏首页顶栏的 VIP tab（默认开）。
 *
 * 只改 `AiVipTabConfig.isEnabled()`：返回 false 后宿主自己就会
 *  1. 不把 VIP 页加进 `MainAiFragmentStateAdapter`（页数仍是 0/1 两页，页码不会错位）；
 *  2. 在 `setVipTabState(false, …)` 里把 `titleVip` 设为 GONE（不占位）。
 *
 * 因此不需要额外去动 `currentTab` / `ViewPager` 映射 —— 页数从源头就是对的。
 * 关掉开关后 `isEnabled()` 原样返回，tab 与页面都恢复。
 */
object RemoveVipTab : SwitchFeature(
    id = "rm_vip_tab",
    title = "首页 VIP 标签",
    summary = "隐藏首页顶栏的 VIP tab；同时让 ViewPager 不创建 VIP 页，页码不会错位",
    category = Category.HOST,
    defaultOn = true,
    hot = true,
) {
    // 调用点写**基线字面量**，7.12/7.13 的包搬移交给 HostMap：
    //   activity.main.viptab.AiVipTabConfig -> viptab.api.AiVipTabConfig
    //   activity.main.widget.homeai.MainAiTitleTabView -> main.pages.MainAiTitleTabView
    private const val CONFIG = "com.kuaiduizuoye.scan.activity.main.viptab.AiVipTabConfig"
    private const val TITLE = "com.kuaiduizuoye.scan.activity.main.widget.homeai.MainAiTitleTabView"

    override fun install() {
        val g = id
        var n = 0

        // 页数 + tab 的**共同源头**：配置关闭后，Adapter 只建 Home/Mine 两页，
        // setVipTabState(false) 也会自己把 titleVip 设为 GONE。
        if (Xp.hook(CONFIG, "isEnabled", gate = g, onBefore = { p ->
                if (RemoveVipTabPolicy.forceDisabled(KdConfig.isOn(g, defaultOn))) {
                    p.result = false
                }
            })
        ) n++

        // 兜底：某些版本可能先 inflate 再异步 setVipTabState；初始化后直接按类型找
        // `AiVipTabItemView` 并 GONE（view id 全是 R.id.zyb，不能靠 id）。
        if (Xp.hook(TITLE, "initView", gate = g, onAfter = { p ->
                if (!KdConfig.isOn(g, defaultOn)) return@hook
                val root = p.thisObject as? View ?: return@hook
                val vip = findVip(root) ?: return@hook
                vip.visibility = View.GONE
                vip.isClickable = false
                vip.isFocusable = false
                KdLog.i("RemoveVipTab: hid titleVip")
                Capture.append("VIPTAB hidden")
            })
        ) n++

        KdLog.i("RemoveVipTab installed ($n hooks)")
    }

    private fun findVip(root: View): View? {
        if (root.javaClass.name == "com.kuaiduizuoye.scan.viptab.components.AiVipTabItemView") return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                findVip(root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
}

/** 纯逻辑：开关开着时才强制关闭 VIP 配置。 */
object RemoveVipTabPolicy {
    fun forceDisabled(switchOn: Boolean): Boolean = switchOn
}
