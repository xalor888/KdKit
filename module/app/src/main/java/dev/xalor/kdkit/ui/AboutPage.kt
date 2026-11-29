package dev.xalor.kdkit.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private sealed interface Ui {
    data object Checking : Ui
    data object Latest : Ui
    data class Newer(val tag: String) : Ui
    data class Failed(val why: String) : Ui
}

/** 关于 + 更新（Miuix）：与设置页同一套 `Scaffold` + `SmallTitle` + `Card`。 */
@Composable
fun AboutPage(onBack: () -> Unit, onReplayOobe: () -> Unit = {}) {
    val ctx = LocalContext.current
    val selfVer = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?" }
            .getOrDefault("?")
    }
    var state by remember { mutableStateOf<Ui>(Ui.Checking) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(reload) {
        state = Ui.Checking
        val tag = withContext(Dispatchers.IO) { UpdateApi.fetchLatestTag() }
        state = when {
            tag == null -> Ui.Failed("连不上 GitHub，点这里重试")
            UpdateApi.isNewer(tag, selfVer) -> Ui.Newer(tag)
            else -> Ui.Latest
        }
    }

    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        topBar = {
            KdTopBar(
                title = "关于",
                subtitle = "版本 $selfVer · MIT · 作者 xalor",
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = KdIcons.Back,
                            contentDescription = "返回",
                            modifier = Modifier.size(24.dp),
                            tint = MiuixTheme.colorScheme.onBackground,
                        )
                    }
                },
            )
        },
        // 与设置页保持同一个底色（MIUIX 默认 surface），否则「关于」页整页会白一档。
        containerColor = MiuixTheme.colorScheme.surface,
    ) { padding ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .scrollEndHaptic()
                    .overScrollVertical(),
                contentPadding = PaddingValues(
                    top = padding.calculateTopPadding() + 4.dp,
                    bottom = padding.calculateBottomPadding() + 16.dp,
                ),
            ) {
                item(key = "about-update") {
                    KdSection(title = "更新") {
                        KdNavRow(
                            icon = Icons.Default.Refresh,
                            title = when (val s = state) {
                                Ui.Checking -> "正在检查更新…"
                                Ui.Latest -> "已是最新版本"
                                is Ui.Newer -> "有新版本 ${s.tag}"
                                is Ui.Failed -> "检查失败：${s.why}"
                            },
                            summary = "当前 $selfVer · 远端读取 GitHub Releases",
                            onClick = {
                                if (state is Ui.Newer) UpdateApi.openReleases(ctx)
                                else if (state !is Ui.Checking) reload++
                            },
                        )
                    }
                }
                item(key = "about-oobe") {
                    KdSection(title = "引导") {
                        KdNavRow(
                            icon = Icons.Default.Star,
                            title = "重看引导",
                            summary = "重新走一遍首次启动的四步说明",
                            onClick = onReplayOobe,
                        )
                    }
                }
                item(key = "about-project") {
                    KdSection(title = "项目") {
                        KdNavRow(
                            icon = Icons.Default.Info,
                            title = "项目主页",
                            summary = UpdateApi.repoUrl,
                            onClick = { UpdateApi.openReleases(ctx) },
                        )
                        KdDivider()
                        KdNavRow(
                            icon = Icons.Default.Info,
                            title = "全部版本",
                            summary = "GitHub Releases 历史",
                            onClick = { UpdateApi.openReleases(ctx) },
                        )
                    }
                }
                item(key = "about-compat") {
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        BasicComponent(
                            title = "基线 快对 ${dev.xalor.kdkit.HostVersion.BASELINE_VERSION_NAME}" +
                                "（${dev.xalor.kdkit.HostVersion.BASELINE_VERSION_CODE}）",
                            summary = "兼容 7.10.0 / 7.9.0 / 内测 1865；需 root + Xposed 框架",
                        )
                    }
                }
                item(key = "about-footer") {
                    KdFooter("KdKit 只在本机修改快对 App 的行为，不改服务器数据。")
                }
            }
        }
    }
}
