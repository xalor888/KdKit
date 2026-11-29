package dev.xalor.kdkit.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ui.feice.mochi.theme.MochiTheme

/**
 * 自绘图标集（24×24 网格，2px 圆头描边）。
 *
 * 为什么不用图标库：Ionicons / Material 的线性图标在 28dp 色块里、以及 16–18sp 的
 * 小尺寸下笔画太细，`color-palette` / `bug` 这种多细节图形会糊成一团灰点。
 * 这里每个图标都只有 2–4 条笔画，线宽固定 2（可调），圆头圆角，
 * 缩到 14dp 仍然认得出是什么。
 */
@Immutable
internal object KdPaths {
    /** name → SVG path data（`M/L/H/V/C/A/Z` 及其相对形式）。 */
    val icons: Map<String, String> = mapOf(
        // 去广告
        "ban" to "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20M4.93 4.93l14.14 14.14",
        // 内容与会员
        "star" to "M12 2.6l2.9 5.9l6.5 1l-4.7 4.6l1.1 6.5l-5.8-3.1l-5.8 3.1l1.1-6.5l-4.7-4.6l6.5-1z",
        // 省心开关
        "zap" to "M13 2L4.5 13.5h6L11 22l8.5-11.5h-6z",
        // 答题助手
        "bulb" to "M9 18h6M10 21.5h4M15.5 14.5c.2-1 .8-1.8 1.5-2.5c1-1 1.5-2.3 1.5-3.5a6 6 0 1 0-12 0c0 1.2.5 2.5 1.5 3.5c.7.7 1.3 1.5 1.5 2.5z",
        // 界面外观
        "palette" to "M12 21.5a1 1 0 0 1 0-19.5a9.5 9.5 0 0 1 9.5 9a4.5 4.5 0 0 1-4.5 4.5h-2.2a1.6 1.6 0 0 0-1.2 2.7a1.6 1.6 0 0 1-1.3 2.8zM8 7.5v.01M6 12v.01M9 16v.01M13 6.5v.01M17 9.5v.01",
        // 诊断
        "bug" to "M12 20v-6M14.5 7.5a4 4 0 0 1 4 4v1a6.5 6.5 0 0 1-13 0v-1a4 4 0 0 1 4-4zM9 7.5V6a3 3 0 0 1 6 0v1.5M2.5 13h3M18.5 13h3M4 5.5l2.5 2M20 5.5l-2.5 2M4 20.5l2.5-2M20 20.5l-2.5-2",

        // 操作
        "sparkles" to "M12 2.5l1.9 5.6l5.6 1.9l-5.6 1.9L12 17.5l-1.9-5.6L4.5 10l5.6-1.9zM19 16.5l.9 2.6l2.6.9l-2.6.9l-.9 2.6l-.9-2.6l-2.6-.9l2.6-.9z",
        "reset" to "M3.5 12a8.5 8.5 0 1 0 8.5-8.5a8.6 8.6 0 0 0-6.4 2.9M3 3.5v5h5",
        "refresh" to "M3.5 12a8.5 8.5 0 0 1 8.5-8.5a8.6 8.6 0 0 1 6.4 2.9M20.5 3.5v5h-5M20.5 12a8.5 8.5 0 0 1-8.5 8.5a8.6 8.6 0 0 1-6.4-2.9M3.5 20.5v-5h5",
        "close" to "M6 6l12 12M18 6L6 18",
        "check" to "M12 2.5a9.5 9.5 0 1 0 0 19a9.5 9.5 0 1 0 0-19M7.8 12.2l2.9 2.9l5.5-5.8",
        "warning" to "M10.3 3.6L2.6 17a2 2 0 0 0 1.7 3h15.4a2 2 0 0 0 1.7-3L13.7 3.6a2 2 0 0 0-3.4 0M12 8.5v4.5M12 16.5v.01",
        "sync" to "M20.5 12a8.5 8.5 0 1 1-3.2-6.6",
        "info" to "M12 2.5a9.5 9.5 0 1 0 0 19a9.5 9.5 0 1 0 0-19M12 16.5v-4.5M12 8v.01",
        "github" to "M9 19c-4.5 1.4-4.5-2.2-6-2.8M15 21v-3.5c0-1 .1-1.4-.5-2c2.3-.3 4.5-1.2 4.5-5a4 4 0 0 0-1.1-2.8a3.7 3.7 0 0 0-.1-2.8s-1-.3-3.3 1.3a11.6 11.6 0 0 0-6 0C6.2 3.8 5.2 4.1 5.2 4.1a3.7 3.7 0 0 0-.1 2.8A4 4 0 0 0 4 9.7c0 3.8 2.2 4.7 4.5 5c-.6.6-.6 1.2-.5 2V21",
        "tags" to "M13.2 2.5H20a1.5 1.5 0 0 1 1.5 1.5v6.8a1.5 1.5 0 0 1-.4 1.1l-8.4 8.4a1.5 1.5 0 0 1-2.1 0L2.6 12.3a1.5 1.5 0 0 1 0-2.1l8.4-8.4a1.5 1.5 0 0 1 1.1-.4zM17 6.5v.01",
        "phone" to "M7 2.5h10a2 2 0 0 1 2 2v15a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-15a2 2 0 0 1 2-2M11 18.5h2",
        "wrench" to "M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l2.8-2.8a6 6 0 0 1-7.8 7.8l-6.9 6.9a2.1 2.1 0 0 1-3-3l6.9-6.9a6 6 0 0 1 7.8-7.8z",
        "toggle" to "M8 5.5h8a6.5 6.5 0 0 1 0 13H8a6.5 6.5 0 0 1 0-13M15.5 12a3 3 0 1 0 0 .01",
        "circle" to "M12 2.5a9.5 9.5 0 1 0 0 19a9.5 9.5 0 1 0 0-19",
        "code" to "M8.5 6.5L2.5 12l6 5.5M15.5 6.5l6 5.5l-6 5.5",
        "pencil" to "M17.5 2.9a2.4 2.4 0 0 1 3.4 3.4L7.5 19.7l-4.5 1.1l1.1-4.5zM15 5.4l3.4 3.4",
        "home" to "M3 10.2a2 2 0 0 1 .7-1.5l7-6a2 2 0 0 1 2.6 0l7 6a2 2 0 0 1 .7 1.5V19a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zM9.2 21v-6.6a1 1 0 0 1 1-1h3.6a1 1 0 0 1 1 1V21",
        "options" to "M3 8.5h18M3 15.5h18M8.5 8.5a2 2 0 1 0 0 .01M15.5 15.5a2 2 0 1 0 0 .01",
        "search" to "M11 3.5a7.5 7.5 0 1 0 0 15a7.5 7.5 0 1 0 0-15M16.5 16.5l4.5 4.5",
        "shield" to "M12 2.5l7.5 3v6.5c0 4.5-3.2 7.5-7.5 9c-4.3-1.5-7.5-4.5-7.5-9V5.5zM8.7 11.8l2.3 2.3l4.3-4.5",
        "rocket" to "M12 15.5V21s2.6-.6 3.4-1.8c.9-1.4 0-4.2 0-4.2M4.5 16.5c-1.4 1.2-2 5-2 5s3.6-.5 5-2c.7-.8.7-2-.1-2.8a2 2 0 0 0-2.9-.2M9.3 12a20 20 0 0 1 1.9-3.7A12 12 0 0 1 21.5 2.5c0 2.6-.7 7.1-5.7 10.4a20 20 0 0 1-3.8 1.9zM9.3 12H4.5s.5-2.9 1.9-3.8c1.5-1 4.7 0 4.7 0",
        "branch" to "M15.5 6a9 9 0 0 0-9 9V3.5M18 3.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5M6 15.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5",
    )

    /**
     * 选中态的实心版本。只用偶数填充规则挖洞（`fillType = EvenOdd`），
     * 所以门、滑杆槽这类"镂空"直接写第二条子路径就行。
     */
    val filled: Map<String, String> = mapOf(
        "home" to "M3 10.2a2 2 0 0 1 .7-1.5l7-6a2 2 0 0 1 2.6 0l7 6a2 2 0 0 1 .7 1.5V19a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zM9.4 21v-6.4a1 1 0 0 1 1-1h3.2a1 1 0 0 1 1 1V21z",
        "options" to "M5.4 5.6h13.2a2.6 2.6 0 0 1 0 5.2H5.4a2.6 2.6 0 0 1 0-5.2zM5.4 13.2h13.2a2.6 2.6 0 0 1 0 5.2H5.4a2.6 2.6 0 0 1 0-5.2z",
    )
}

/**
 * 把 SVG path data 追加到 [Path]。
 *
 * 只支持图标用得到的子集：`M m L l H h V v C c S s Q q T t A a Z z`（含隐式重复），
 * 圆弧按标准 endpoint → center 参数换算后拆成三次贝塞尔。
 */
internal fun Path.svgPath(d: String) {
    val tokens = TOKEN.findAll(d).map { it.value }.toList()
    if (tokens.isEmpty()) return
    var i = 0
    var cmd = 'M'
    var x = 0f
    var y = 0f
    var startX = 0f
    var startY = 0f
    var ctrlX = 0f
    var ctrlY = 0f
    var prev = ' '

    fun next(): Float = tokens[i++].toFloat()
    fun isCommand(s: String) = s.length == 1 && s[0].isLetter()
    fun abs(v: Float, cur: Float, relative: Boolean) = if (relative) cur + v else v

    while (i < tokens.size) {
        if (isCommand(tokens[i])) {
            cmd = tokens[i][0]
            i++
        }
        val rel = cmd.isLowerCase()
        when (cmd.uppercaseChar()) {
            'M' -> {
                val nx = abs(next(), x, rel)
                val ny = abs(next(), y, rel)
                moveTo(nx, ny)
                x = nx; y = ny; startX = nx; startY = ny
                cmd = if (rel) 'l' else 'L'
            }
            'L' -> {
                val nx = abs(next(), x, rel)
                val ny = abs(next(), y, rel)
                lineTo(nx, ny)
                x = nx; y = ny
            }
            'H' -> {
                val nx = abs(next(), x, rel)
                lineTo(nx, y)
                x = nx
            }
            'V' -> {
                val ny = abs(next(), y, rel)
                lineTo(x, ny)
                y = ny
            }
            'C' -> {
                val x1 = abs(next(), x, rel)
                val y1 = abs(next(), y, rel)
                val x2 = abs(next(), x, rel)
                val y2 = abs(next(), y, rel)
                val nx = abs(next(), x, rel)
                val ny = abs(next(), y, rel)
                cubicTo(x1, y1, x2, y2, nx, ny)
                ctrlX = x2; ctrlY = y2; x = nx; y = ny
            }
            'S' -> {
                val x1 = if (prev.uppercaseChar() == 'C' || prev.uppercaseChar() == 'S') 2 * x - ctrlX else x
                val y1 = if (prev.uppercaseChar() == 'C' || prev.uppercaseChar() == 'S') 2 * y - ctrlY else y
                val x2 = abs(next(), x, rel)
                val y2 = abs(next(), y, rel)
                val nx = abs(next(), x, rel)
                val ny = abs(next(), y, rel)
                cubicTo(x1, y1, x2, y2, nx, ny)
                ctrlX = x2; ctrlY = y2; x = nx; y = ny
            }
            'Q' -> {
                val x1 = abs(next(), x, rel)
                val y1 = abs(next(), y, rel)
                val nx = abs(next(), x, rel)
                val ny = abs(next(), y, rel)
                quadraticTo(x1, y1, nx, ny)
                ctrlX = x1; ctrlY = y1; x = nx; y = ny
            }
            'T' -> {
                val x1 = if (prev.uppercaseChar() == 'Q' || prev.uppercaseChar() == 'T') 2 * x - ctrlX else x
                val y1 = if (prev.uppercaseChar() == 'Q' || prev.uppercaseChar() == 'T') 2 * y - ctrlY else y
                val nx = abs(next(), x, rel)
                val ny = abs(next(), y, rel)
                quadraticTo(x1, y1, nx, ny)
                ctrlX = x1; ctrlY = y1; x = nx; y = ny
            }
            'A' -> {
                val rx = next()
                val ry = next()
                val rot = next()
                val large = next() != 0f
                val sweep = next() != 0f
                val nx = abs(next(), x, rel)
                val ny = abs(next(), y, rel)
                arcTo(x, y, rx, ry, rot, large, sweep, nx, ny)
                x = nx; y = ny
            }
            'Z' -> {
                close()
                x = startX; y = startY
            }
            else -> i++
        }
        prev = cmd
    }
}

private val TOKEN = Regex("[MmLlHhVvCcSsQqTtAaZz]|[-+]?(?:\\d*\\.\\d+|\\d+\\.?)(?:[eE][-+]?\\d+)?")

/** SVG 圆弧 → 三次贝塞尔（标准 endpoint → center 参数换算，每段不超过 90°）。 */
private fun Path.arcTo(
    sx: Float,
    sy: Float,
    rxIn: Float,
    ryIn: Float,
    rotationDeg: Float,
    largeArc: Boolean,
    sweep: Boolean,
    ex: Float,
    ey: Float,
) {
    if (rxIn == 0f || ryIn == 0f) {
        lineTo(ex, ey)
        return
    }
    var rx = kotlin.math.abs(rxIn)
    var ry = kotlin.math.abs(ryIn)
    val phi = Math.toRadians(rotationDeg.toDouble())
    val cosPhi = kotlin.math.cos(phi)
    val sinPhi = kotlin.math.sin(phi)

    val dx2 = (sx - ex) / 2.0
    val dy2 = (sy - ey) / 2.0
    val x1 = cosPhi * dx2 + sinPhi * dy2
    val y1 = -sinPhi * dx2 + cosPhi * dy2

    val lambda = (x1 * x1) / (rx * rx) + (y1 * y1) / (ry * ry)
    if (lambda > 1) {
        val k = kotlin.math.sqrt(lambda).toFloat()
        rx *= k
        ry *= k
    }

    val rx2 = (rx * rx).toDouble()
    val ry2 = (ry * ry).toDouble()
    val num = rx2 * ry2 - rx2 * y1 * y1 - ry2 * x1 * x1
    val den = rx2 * y1 * y1 + ry2 * x1 * x1
    var coef = if (den == 0.0) 0.0 else kotlin.math.sqrt(kotlin.math.max(0.0, num / den))
    if (largeArc == sweep) coef = -coef

    val cxp = coef * (rx * y1) / ry
    val cyp = coef * -(ry * x1) / rx
    val cx = cosPhi * cxp - sinPhi * cyp + (sx + ex) / 2.0
    val cy = sinPhi * cxp + cosPhi * cyp + (sy + ey) / 2.0

    fun angle(ux: Double, uy: Double, vx: Double, vy: Double): Double {
        val dot = ux * vx + uy * vy
        val len = kotlin.math.sqrt(ux * ux + uy * uy) * kotlin.math.sqrt(vx * vx + vy * vy)
        if (len == 0.0) return 0.0
        var a = kotlin.math.acos((dot / len).coerceIn(-1.0, 1.0))
        if (ux * vy - uy * vx < 0) a = -a
        return a
    }

    val ux = (x1 - cxp) / rx
    val uy = (y1 - cyp) / ry
    val vx = (-x1 - cxp) / rx
    val vy = (-y1 - cyp) / ry
    val theta1 = angle(1.0, 0.0, ux, uy)
    var delta = angle(ux, uy, vx, vy)
    if (!sweep && delta > 0) delta -= 2 * Math.PI
    if (sweep && delta < 0) delta += 2 * Math.PI

    val segments = kotlin.math.ceil(kotlin.math.abs(delta) / (Math.PI / 2)).toInt().coerceAtLeast(1)
    val step = delta / segments
    val k = 4.0 / 3.0 * kotlin.math.tan(step / 4.0)
    var a = theta1
    repeat(segments) {
        val b = a + step
        val cosA = kotlin.math.cos(a)
        val sinA = kotlin.math.sin(a)
        val cosB = kotlin.math.cos(b)
        val sinB = kotlin.math.sin(b)

        fun mapX(c: Double, s: Double) = cx + cosPhi * rx * c - sinPhi * ry * s
        fun mapY(c: Double, s: Double) = cy + sinPhi * rx * c + cosPhi * ry * s

        val c1x = mapX(cosA - k * sinA, sinA + k * cosA)
        val c1y = mapY(cosA - k * sinA, sinA + k * cosA)
        val c2x = mapX(cosB + k * sinB, sinB - k * cosB)
        val c2y = mapY(cosB + k * sinB, sinB - k * cosB)
        val nx = mapX(cosB, sinB)
        val ny = mapY(cosB, sinB)
        cubicTo(c1x.toFloat(), c1y.toFloat(), c2x.toFloat(), c2y.toFloat(), nx.toFloat(), ny.toFloat())
        a = b
    }
}

/**
 * 一个图标。[name] 取 [KdPaths.icons] 的键；未知名字画一个空心圆，
 * 免得拼错一个字符串就让行首空一块。
 */
@Composable
fun KdIcon(
    name: String,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    size: Dp = 22.dp,
    strokeWidth: Float = 2f,
    filled: Boolean = false,
) {
    val color = if (tint == Color.Unspecified) MochiTheme.colorScheme.onSurface else tint
    val d = if (filled) KdPaths.filled[name] else null
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension / 24f
        scale(s, s, pivot = Offset.Zero) {
            val path = Path().apply {
                if (d != null) {
                    fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                    svgPath(d)
                } else {
                    svgPath(KdPaths.icons[name] ?: KdPaths.icons.getValue("circle"))
                }
            }
            if (d != null) {
                drawPath(path, color = color)
            } else {
                drawPath(
                    path,
                    color = color,
                    style = Stroke(
                        width = strokeWidth,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
        }
    }
}
