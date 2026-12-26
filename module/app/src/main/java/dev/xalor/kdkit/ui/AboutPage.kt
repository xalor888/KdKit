package dev.xalor.kdkit.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.xalor.kdkit.HostVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.list.mochiListSection
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.navigation.MochiLazyLargeTitleScaffold

private sealed interface UpdateUi {
    data object Checking : UpdateUi
    data object Latest : UpdateUi
    data class Newer(val tag: String) : UpdateUi
    data class Failed(val why: String) : UpdateUi
}

/**
 * 「关于 / 更新」页：与设置页同一套 Mochi 骨架（大标题 + 分组卡片 + 返回按钮）。
 *
 * 状态机保持原样：进页查一次 GitHub Releases；点「检查失败」重查，点「有新版本」去发布页，
 * 其余状态点一下也只是重查。`selfVer` 只读一次包信息，不随重查变化。
 */
@Composable
fun AboutPage(
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    onReplayOobe: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val selfVer = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?" }
            .getOrDefault("?")
    }
    var state by remember { mutableStateOf<UpdateUi>(UpdateUi.Checking) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        state = UpdateUi.Checking
        val tag = withContext(Dispatchers.IO) { UpdateApi.fetchLatestTag() }
        state = when {
            tag == null -> UpdateUi.Failed("连不上 GitHub，点这里重试")
            UpdateApi.isNewer(tag, selfVer) -> UpdateUi.Newer(tag)
            else -> UpdateUi.Latest
        }
    }

    MochiLazyLargeTitleScaffold(
        modifier = modifier,
        title = "关于",
        subtitle = "版本 $selfVer · MIT · 作者 xalor",
        navigationIcon = { MochiBackButton(onClick = onBack) },
    ) {
        mochiListSection("about-update", header = "更新") {
            row(key = "check") {
                val checking = state is UpdateUi.Checking
                val newer = state as? UpdateUi.Newer
                MochiListRow(
                    title = when (val s = state) {
                        UpdateUi.Checking -> "正在检查更新…"
                        UpdateUi.Latest -> "已是最新版本"
                        is UpdateUi.Newer -> "有新版本 ${s.tag}"
                        is UpdateUi.Failed -> "检查失败"
                    },
                    subtitle = when (val s = state) {
                        is UpdateUi.Failed -> "${s.why} · 当前 $selfVer"
                        else -> "当前 $selfVer · 远端读取 GitHub Releases"
                    },
                    onClick = {
                        when {
                            newer != null -> UpdateApi.openReleases(ctx)
                            !checking -> reload++
                        }
                    },
                    loading = checking,
                    chevron = !checking,
                    leading = { KdTileIcon("refresh", GroupEaseColor) },
                    status = if (newer != null) {
                        { MochiListStatusChip(text = "可更新", containerColor = GroupContentColor) }
                    } else null,
                )
            }
        }

        mochiListSection("about-oobe", header = "引导") {
            row(key = "replay") {
                MochiListRow(
                    title = "重看引导",
                    subtitle = "重新走一遍首次启动的四步说明",
                    onClick = onReplayOobe,
                    chevron = true,
                    leading = { KdTileIcon("sparkles", GroupDiagColor) },
                )
            }
        }

        mochiListSection("about-project", header = "项目") {
            row(key = "home") {
                MochiListRow(
                    title = "项目主页",
                    subtitle = UpdateApi.repoUrl,
                    onClick = { UpdateApi.openReleases(ctx) },
                    chevron = true,
                    leading = { KdTileIcon("github", GroupPkColor) },
                )
            }
            row(key = "releases") {
                MochiListRow(
                    title = "全部版本",
                    subtitle = "GitHub Releases 历史",
                    onClick = { UpdateApi.openReleases(ctx) },
                    chevron = true,
                    leading = { KdTileIcon("tags", GroupPkColor) },
                )
            }
        }

        mochiListSection(
            "about-compat",
            header = "兼容",
            footer = "KdKit 只在本机修改快对 App 的行为，不改服务器数据。",
        ) {
            row(key = "baseline") {
                MochiListRow(
                    title = "基线 快对 ${HostVersion.BASELINE_VERSION_NAME}",
                    subtitle = "（${HostVersion.BASELINE_VERSION_CODE}）；兼容 7.13.x / 7.12.0 / 7.11.x / 7.10.x / 内测 6.24.13",
                    leading = { KdTileIcon("phone", GroupDiagColor) },
                )
            }
            row(key = "requirement") {
                MochiListRow(
                    title = "需要 root + Xposed 框架",
                    subtitle = "LSPosed / Vector；模块只在框架作用域内生效",
                    leading = { KdTileIcon("wrench", GroupDiagColor) },
                )
            }
        }
    }
}
