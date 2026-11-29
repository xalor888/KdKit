package dev.xalor.kdkit.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * MIUIX 原生图标（本地复刻）。
 *
 * 为什么不用 `miuix-icons`：0.9.4 的图标库依赖 Compose 1.12，而本模块用的是 AGP 自带的
 * Compose，直接升版本会牵动整条依赖链。这里把官方 `MiuixIcons.Back`（Regular 字重）的
 * 路径数据原样搬过来 —— 24dp 画布、1330.8 viewport、y 轴镜像，和库里生成的完全一致，
 * 只是不再额外引入一个包。
 *
 * 换成它的原因：Material 的 `ArrowBack` 是 24dp 直角箭头，笔画细、收笔平；MIUIX 的 Back
 * 笔画更粗、端点圆、箭头更宽，放在 MIUIX 的 `TopAppBar` 里才不会"一眼看出是 Material"。
 */
object KdIcons {

    val Back: ImageVector by lazy {
        ImageVector.Builder(
            name = "MiuixBack",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 1330.8f,
            viewportHeight = 1330.8f,
        ).apply {
            addGroup(name = "back", scaleY = -1f, translationY = 1330.8f)
            addPath(
                pathData = PathParser().parsePathString(PATH_BACK).toNodes(),
                fill = SolidColor(Color.Black),
            )
            clearGroup()
        }.build()
    }

    private const val PATH_BACK =
        "M255.9,622.4 H1187.9 " +
            "Q1203.9,622.4 1211.9,630.4 Q1219.9,638.4 1219.9,653.4 " +
            "V680.4 " +
            "Q1219.9,693.4 1211.4,700.9 Q1202.9,708.4 1187.9,708.4 " +
            "H255.9 " +
            "L539.9,992.4 " +
            "Q549.9,1002.4 549.9,1012.4 Q549.9,1022.4 537.9,1034.4 " +
            "L520.9,1051.4 " +
            "Q508.9,1063.4 498.9,1063.4 Q488.9,1063.4 476.9,1051.4 " +
            "L129.9,703.4 " +
            "Q111.9,685.4 111.4,665.9 Q110.9,646.4 130.9,626.4 " +
            "L476.9,280.4 " +
            "Q488.9,268.4 498.4,267.9 Q507.9,267.4 520.9,280.4 " +
            "L539.9,299.4 " +
            "Q550.9,310.4 550.9,318.9 Q550.9,327.4 538.9,339.4 Z"
}
