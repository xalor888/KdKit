package dev.xalor.kdkit.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.xalor.kdkit.HostVersion
import dev.xalor.kdkit.ui.theme.UiPrefs
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiPageControl
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

private enum class Step(val title: String, val caption: String) {
    Welcome("KdKit", "快对 的去广告 / 界面 / 稳定性增强模块"),
    Check("环境检查", "先确认模块在框架里已经生效"),
    Notice("使用说明", "四条约定，先说清楚边界"),
    Done("准备就绪", "全部开关就在下一页，随时可以改回来"),
}

/**
 * 引导页：一步一屏，横向弹簧转场 + iOS 页面指示器。
 *
 * 转场：进 220ms 弹簧（damping .92 / stiffness 500）+ 淡入，出 180ms 滑出 + 淡出；
 * 前进/后退方向由 `forward` 决定，所以返回是反向滑。
 */
@Composable
fun OobeFlow(onDone: () -> Unit) {
    val ctx = LocalContext.current
    var step by remember { mutableStateOf(Step.Welcome) }
    var forward by remember { mutableStateOf(true) }
    var agreed by remember { mutableStateOf(false) }
    val go: (Step) -> Unit = { n -> forward = n.ordinal >= step.ordinal; step = n }
    val next: () -> Unit = {
        when (step) {
            Step.Welcome -> go(Step.Check)
            Step.Check -> go(Step.Notice)
            Step.Notice -> if (agreed) go(Step.Done)
            Step.Done -> { UiPrefs.setOobeDone(ctx, true); onDone() }
        }
    }
    val prev: () -> Unit = {
        if (step.ordinal > 0) go(Step.entries[step.ordinal - 1])
    }
    val swipeThreshold = with(LocalDensity.current) { 56.dp.toPx() }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        // 进度点看起来像 Pager，用户会本能地左右滑；这里补上横向滑动翻页，
        // 与按钮走同一套 next/prev，保证「使用说明」未勾选时滑不过去。
        Box(
            Modifier.weight(1f).pointerInput(step, agreed) {
                var drag = 0f
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (drag <= -swipeThreshold) next() else if (drag >= swipeThreshold) prev()
                        drag = 0f
                    },
                    onDragCancel = { drag = 0f },
                    onHorizontalDrag = { _, delta -> drag += delta },
                )
            },
        ) {
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    val dir = if (forward) 1 else -1
                    ContentTransform(
                        targetContentEnter = slideInHorizontally(
                            spring(dampingRatio = 0.92f, stiffness = 500f), { it * dir / 5 },
                        ) + fadeIn(tween(160)),
                        initialContentExit = slideOutHorizontally(tween(180), { -it * dir / 7 }) + fadeOut(tween(140)),
                    )
                },
                label = "oobe",
                modifier = Modifier.fillMaxSize(),
            ) { s ->
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                ) {
                    Spacer(Modifier.height(36.dp))
                    ui.feice.mochi.basic.Text(
                        s.title,
                        style = if (s == Step.Welcome) MochiTheme.textStyles.largeTitle else MochiTheme.textStyles.headlineSmall,
                        color = MochiTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    ui.feice.mochi.basic.Text(
                        s.caption,
                        style = MochiTheme.textStyles.subhead,
                        color = MochiTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(24.dp))
                    when (s) {
                        Step.Welcome -> {
                            MochiListSection(header = "默认") {
                                MochiListRow(
                                    title = "配置偏向「少广告、少打扰」",
                                    subtitle = "每个开关都能单独关掉；即时生效的不用重启快对",
                                    leading = { KdTileIcon("sparkles", GroupEaseColor) },
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            // 首屏不放大段说明，直接把「能关掉什么」摊开：六组 + 项数，
                            // 用户一眼就知道这模块管多大范围，也免得首屏中间空一大块。
                            MochiListSection(
                                header = "能做什么",
                                footer = "全部 ${Group.entries.sumOf { SettingsCopy.items(it).size }} 项，可在设置页逐项开关。",
                            ) {
                                Group.entries.forEach { g ->
                                    val (icon, color) = groupVisual(g)
                                    MochiListRow(
                                        title = g.label,
                                        subtitle = g.blurb,
                                        value = "${SettingsCopy.items(g).size}",
                                        leading = { KdTileIcon(icon, color) },
                                    )
                                }
                            }
                        }
                        Step.Check -> CheckCard()
                        Step.Notice -> {
                            MochiListSection(header = "四条约定") {
                                MochiListRow(
                                    title = "只改快对 App 自身的界面与广告加载",
                                    subtitle = "不修改服务器数据",
                                    leading = { KdTileIcon("shield", GroupEaseColor) },
                                )
                                MochiListRow(
                                    title = "会员标识与讲解视频只改客户端判定",
                                    subtitle = "服务端仍按真实会员状态鉴权，付费内容不伪造票据",
                                    leading = { KdTileIcon("info", GroupDiagColor) },
                                )
                                MochiListRow(
                                    title = "需要 root + Xposed 框架",
                                    subtitle = "LSPosed / Vector",
                                    leading = { KdTileIcon("wrench", GroupPkColor) },
                                )
                                MochiListRow(
                                    title = "出问题请带 logcat 到 GitHub Issues",
                                    leading = { KdTileIcon("github", GroupDiagColor) },
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            MochiListSection {
                                MochiListRow(
                                    title = "我已阅读并理解以上说明",
                                    onClick = { agreed = !agreed },
                                    leading = {
                                        MochiCheckbox(checked = agreed, onCheckedChange = null)
                                    },
                                )
                            }
                        }
                        Step.Done -> {
                            CheckCard()
                            Spacer(Modifier.height(16.dp))
                            MochiListSection {
                                MochiListRow(
                                    title = "下一步：开启「去广告」组",
                                    subtitle = "然后重启一次快对",
                                    leading = { KdTileIcon("rocket", GroupContentColor) },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }

        Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
            MochiPageControl(
                pageCount = Step.entries.size,
                position = { step.ordinal.toFloat() },
                onPageSelect = { i -> go(Step.entries[i.coerceIn(0, Step.entries.lastIndex)]) },
            )
        }

        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
            MochiButton(
                onClick = next,
                enabled = step != Step.Notice || agreed,
                modifier = Modifier.fillMaxWidth(),
            ) {
                ui.feice.mochi.basic.Text(
                    when (step) {
                        Step.Welcome -> "开始"
                        Step.Check -> "我已在框架里启用，继续"
                        Step.Notice -> "继续"
                        Step.Done -> "进入设置"
                    },
                    style = MochiTheme.textStyles.body,
                )
            }
            if (step == Step.Check) {
                MochiButton(
                    onClick = { go(Step.Notice) },
                    style = ui.feice.mochi.basic.MochiButtonStyle.Text,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ui.feice.mochi.basic.Text(
                        "先跳过检查",
                        style = MochiTheme.textStyles.footnote,
                        color = MochiTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun CheckCard() {
    val ctx = LocalContext.current
    // 引导页通常在服务绑定之前就显示了；只在首帧算一次会永久停在「✕」。
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(ctx) {
        val l: () -> Unit = { tick++ }
        dev.xalor.kdkit.config.KdConfigBridge.addStateListener(l)
        onDispose { dev.xalor.kdkit.config.KdConfigBridge.removeStateListener(l) }
    }
    val health = remember(tick) { channelHealth(ctx) }
    MochiListSection(header = "环境") {
        MochiListRow(
            title = "快对版本",
            value = "${HostVersion.BASELINE_VERSION_NAME} / ${HostVersion.BASELINE_VERSION_CODE}",
            leading = { KdTileIcon("phone", GroupPkColor) },
        )
        MochiListRow(
            title = "配置通道",
            subtitle = if (health.ok) null else health.line,
            leading = { KdTileIcon("branch", GroupEaseColor) },
            status = {
                MochiListStatusChip(
                    text = if (health.ok) "已就绪" else "未就绪",
                    containerColor = if (health.ok) GroupEaseColor else GroupContentColor,
                )
            },
        )
    }
}
