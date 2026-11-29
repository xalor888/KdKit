package dev.xalor.kdkit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.shape.MochiRoundedRectangle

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
