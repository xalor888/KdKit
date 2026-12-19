package dev.xalor.kdkit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import dev.xalor.kdkit.ui.theme.UiPrefs
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

/**
 * 列表行首的彩色图标块（iOS 26「设置」那种 28×28 圆角方块 + 白色线性图标）。
 *
 * 为什么不用 Mochi 的 `MochiListLeadingStyle.Symbol`：Symbol 是"强调色描边、无底色"，
 * 39 个功能一眼看过去全是同一个绿色线条，分组根本分不出来。色块 + 白图标能靠颜色分组，
 * 也和 iOS 设置页一致。
 *
 * 图标是 [KdIcon]（自绘 24 网格），不是图标库：色块里只有 17dp，细节多的图形会糊。
 */
@Composable
fun KdTileIcon(
    name: String,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = MochiListDefaults.LeadingSize,
) {
    Box(
        modifier
            .size(size)
            .clip(MochiRoundedRectangle(MochiListDefaults.LeadingCorner))
            .background(color),
        contentAlignment = Alignment.Center,
    ) {
        KdIcon(
            name = name,
            tint = Color.White,
            size = size * 0.66f,
            strokeWidth = 2.2f,
        )
    }
}

/* ── 分组色板 ────────────────────────────────────────────────────────────
 * 六个分组各一个固定色：同一个功能的色块在概览、选项、详情弹窗里都是同一个颜色，
 * 用户靠颜色就能把「这是广告类还是诊断类」认出来。
 */
val GroupAdsColor = Color(0xFFE5484D)
val GroupContentColor = Color(0xFFF5A524)
val GroupEaseColor = Color(0xFF30A46C)
val GroupPkColor = Color(0xFF3E63DD)
val GroupLookColor = Color(0xFF8E4EC6)
val GroupDiagColor = Color(0xFF6B7280)

/** 分组 → (图标名, 色块色)。概览、选项、详情共用这一份，改一处全变。 */
fun groupVisual(group: Group): Pair<String, Color> = when (group) {
    Group.ADS -> "ban" to GroupAdsColor
    Group.CONTENT -> "star" to GroupContentColor
    Group.EASE -> "zap" to GroupEaseColor
    Group.PK -> "bulb" to GroupPkColor
    Group.LOOK -> "palette" to GroupLookColor
    Group.DIAG -> "bug" to GroupDiagColor
}

/**
 * 底栏形态对 Mochi 引擎的影响。
 *
 * Mochi 的 `MochiTabScaffold` 只提供"悬浮玻璃胶囊"一种形态，所以另外两种用同一份
 * `DockTabs` 数据在页面内自绘：
 *
 * * [UiPrefs.BAR_DOCKED] —— 贴底整条，背景取分组底色，选中项加一层强调色胶囊；
 * * [UiPrefs.BAR_TABS]   —— 顶部 `MochiChipGroup`，底部不放东西。
 *
 * 这样三套引擎的"底栏形态"语义一致：换引擎不换交互模型。
 */
@Composable
fun KdDockedTabBar(
    tabs: List<Pair<String, String>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MochiDefaults.groupedBackground())
            // 贴底整条会压在手势条上，必须自己让开系统导航区
            .navigationBarsPadding()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEachIndexed { i, (label, icon) ->
            val selected = i == selectedIndex
            val tint = if (selected) MochiTheme.colorScheme.primary else MochiTheme.colorScheme.onSurfaceVariant
            Column(
                modifier = Modifier
                    .clip(MochiRoundedRectangle(16.dp))
                    .clickable { onSelect(i) }
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                KdIcon(icon, size = 22.dp, tint = tint, filled = selected)
                Spacer(Modifier.size(2.dp))
                Text(label, color = tint, fontSize = 11.sp)
            }
        }
    }
}
