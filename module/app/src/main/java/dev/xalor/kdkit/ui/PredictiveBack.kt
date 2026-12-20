package dev.xalor.kdkit.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 跟手的「预测性返回」。
 *
 * 和普通 `BackHandler` 的区别：系统开始手势时**不立刻**回退，而是把当前进度
 * （0→1）交给页面，让页面自己缩、自己位移、自己淡出；手指松开才决定：
 *
 * * 提交（`progress == 1f`）→ 真的执行 `onBack`；
 * * 取消 → 弹回原位。
 *
 * 三套引擎共用这一个实现：它只操作 `graphicsLayer`，不碰任何引擎自己的 token，
 * 所以 Mochi / MIUIX / Material 3 的页面都能直接套。
 *
 * 手势从**屏幕左边缘**开始（`enableOnBackInvokedCallback="true"` 已在 manifest 打开，
 * Android 14+ 默认就是这个行为）。
 */
@Composable
fun Modifier.predictiveBackLayer(
    enabled: Boolean,
    onBack: () -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    // 0 = 原位，1 = 完全退出。手势进行中由系统回调持续写入。
    val progress = remember { Animatable(0f) }
    var settled by remember { mutableStateOf(false) }

    PredictiveBackHandler(enabled = enabled) { events ->
        try {
            events.collect { event ->
                // 系统给的是 0→1 的触摸进度，直接跟手。
                val p = event.progress.coerceIn(0f, 1f)
                android.util.Log.d("KdKit", "predictive back progress=$p swipeEdge=${event.swipeEdge}")
                progress.snapTo(p)
            }
            // 流正常结束 = 用户松手且系统判定"要返回"
            settled = true
            android.util.Log.d("KdKit", "predictive back committed")
            onBack()
        } catch (t: Exception) {
            android.util.Log.d("KdKit", "predictive back cancelled: ${t.message}")
            // 手势被取消：弹回原位。用弹簧而不是 tween，手感接近系统。
            progress.animateTo(
                0f,
                spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
            )
        }
    }

    val p = if (settled) 1f else progress.value
    return this.graphicsLayer {
        // 跟着手指往右挪一点点，同时缩小 + 淡出 —— 和 AOSP 的 predictive back 一致。
        translationX = size.width * 0.28f * p
        scaleX = 1f - 0.08f * p
        scaleY = 1f - 0.08f * p
        alpha = 1f - 0.55f * p
    }
}

/**
 * 左右滑动切换「概览 / 选项」两页。
 *
 * 为什么不用 `HorizontalPager`：三套引擎的页面骨架各自管理滚动，塞进 Pager 之后
 * 纵向滚动和横向翻页会互相抢手势（尤其是 Mochi 的大标题折叠）。这里只做一个
 * **边缘阈值判断**：横向位移超过 72dp 且明显大于纵向位移，就切页；否则完全不拦，
 * 让页面自己滚。
 */
@Composable
fun Modifier.horizontalTabSwipe(
    tabState: ui.feice.mochi.navigation.MochiTabScaffoldState,
    pageCount: Int = 2,
): Modifier {
    val threshold = with(LocalDensity.current) { 72.dp.toPx() }
    return this.pointerInput(tabState, pageCount) {
        var startX = 0f
        var startY = 0f
        var claimed = false
        detectDragGestures(
            onDragStart = { off ->
                startX = off.x
                startY = off.y
                claimed = false
            },
            onDrag = { change, drag ->
                if (claimed) return@detectDragGestures
                val dx = change.position.x - startX
                val dy = change.position.y - startY
                // 横向位移要明显大于纵向，否则交给页面自己滚
                if (abs(dx) > threshold && abs(dx) > abs(dy) * 1.6f) {
                    claimed = true
                    val next = if (dx < 0) {
                        (tabState.selectedIndex + 1).coerceAtMost(pageCount - 1)
                    } else {
                        (tabState.selectedIndex - 1).coerceAtLeast(0)
                    }
                    if (next != tabState.selectedIndex) tabState.select(next)
                }
            },
        )
    }
}

/**
 * 两页左右滑动切换（MIUIX / Material 3 引擎用）。
 *
 * 和 Mochi 版共用同一套阈值判断：横向位移 > 72dp 且明显大于纵向才切页，
 * 否则把手势还给页面自己的滚动。
 */
@Composable
fun Modifier.twoPageSwipe(page: Int, onPage: (Int) -> Unit): Modifier {
    val threshold = with(androidx.compose.ui.platform.LocalDensity.current) { 72.dp.toPx() }
    return this.pointerInput(page) {
        var startX = 0f
        var startY = 0f
        var claimed = false
        detectDragGestures(
            onDragStart = { off -> startX = off.x; startY = off.y; claimed = false },
            onDrag = { change, _ ->
                if (claimed) return@detectDragGestures
                val dx = change.position.x - startX
                val dy = change.position.y - startY
                if (abs(dx) > threshold && abs(dx) > abs(dy) * 1.6f) {
                    claimed = true
                    val next = if (dx < 0) (page + 1).coerceAtMost(1) else (page - 1).coerceAtLeast(0)
                    if (next != page) onPage(next)
                }
            },
        )
    }
}
