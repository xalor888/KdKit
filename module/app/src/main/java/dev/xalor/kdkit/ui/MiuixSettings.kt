package dev.xalor.kdkit.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.FloatingNavigationBar
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import dev.xalor.kdkit.HostVersion
import dev.xalor.kdkit.ui.theme.UiPrefs

/**
 * MIUIX（HyperOS）引擎下的设置页。
 *
 * 结构与官方示例一致：`SmallTitle` 分组标题 + `Card` 包一组 `SwitchPreference`，
 * 组内用 `HorizontalDivider` 分隔。底栏用 `FloatingNavigationBar`（悬浮胶囊）
 * 或 `TabRow`（顶部标签）—— 由 [UiPrefs.barStyle] 决定，与 Mochi 引擎共用同一个偏好。
 *
 * 数据来源与 Mochi 版**完全相同**：`FeatureRegistry` + `SettingsCopy`，只换皮。
 */
@Composable
fun MiuixSettingsScreen(
    mode: String,
    onSetTheme: (String) -> Unit,
    engine: String,
    barStyle: String,
    onSetEngine: (String) -> Unit,
    onSetBar: (String) -> Unit,
    onOpenAbout: () -> Unit,
    states: Map<String, Boolean>,
    onSet: (String, Boolean) -> Unit,
) {
    var page by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = if (page == 0) "KdKit" else "选项",
                largeTitle = if (page == 0) "KdKit" else "选项",
                subtitle = if (page == 0) "快对 的去广告 / 界面 / 稳定性增强" else "全部开关",
                scrollBehavior = MiuixScrollBehavior(),
            )
        },
        bottomBar = {
            if (barStyle == UiPrefs.BAR_FLOATING) {
                MiuixFloatingBar(page) { page = it }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).twoPageSwipe(page) { page = it }) {
            when (page) {
                0 -> MiuixOverview(listState, mode, onSetTheme, engine, barStyle, onSetEngine, onSetBar, onOpenAbout) { page = 1 }
                else -> MiuixOptions(listState, states, onSet)
            }
        }
    }
}

@Composable
private fun MiuixFloatingBar(page: Int, onSelect: (Int) -> Unit) {
    FloatingNavigationBar {
        Row(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf("概览" to "home", "选项" to "options").forEachIndexed { i, (label, icon) ->
                val selected = i == page
                val tint = if (selected) MiuixTheme.colorScheme.primary
                else MiuixTheme.colorScheme.onSurfaceVariantSummary
                Column(
                    modifier = Modifier
                        .size(width = 96.dp, height = 56.dp)
                        .selectable(selected = selected, onClick = { onSelect(i) }, role = Role.Tab),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    KdIcon(icon, size = 22.dp, tint = tint)
                    Text(text = label, style = MiuixTheme.textStyles.footnote2, color = tint)
                }
            }
        }
    }
}

@Composable
private fun MiuixOverview(
    listState: LazyListState,
    mode: String,
    onSetTheme: (String) -> Unit,
    engine: String,
    barStyle: String,
    onSetEngine: (String) -> Unit,
    onSetBar: (String) -> Unit,
    onOpenAbout: () -> Unit,
    onOpenOptions: () -> Unit,
) {
    val all = remember { dev.xalor.kdkit.features.FeatureRegistry.all }
    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 96.dp)) {
        item {
            MiuixSection("外观") {
                OverlayDropdownPreference(
                    items = UiPrefs.ENGINE_LABELS,
                    selectedIndex = UiPrefs.ENGINE_KEYS.indexOf(engine).coerceAtLeast(0),
                    title = "界面引擎",
                    summary = "Mochi / MIUIX / Material 3，切换立即生效",
                    onSelectedIndexChange = { onSetEngine(UiPrefs.ENGINE_KEYS[it]) },
                )
                KdDivider()
                OverlayDropdownPreference(
                    items = UiPrefs.BAR_LABELS,
                    selectedIndex = UiPrefs.BAR_KEYS.indexOf(barStyle).coerceAtLeast(0),
                    title = "底栏形态",
                    summary = "悬浮胶囊 / 贴底整条 / 顶部标签",
                    onSelectedIndexChange = { onSetBar(UiPrefs.BAR_KEYS[it]) },
                )
                KdDivider()
                OverlayDropdownPreference(
                    items = listOf("跟随系统", "浅色", "深色"),
                    selectedIndex = listOf(UiPrefs.THEME_AUTO, UiPrefs.THEME_LIGHT, UiPrefs.THEME_DARK)
                        .indexOf(mode).coerceAtLeast(0),
                    title = "外观模式",
                    summary = null,
                    onSelectedIndexChange = {
                        onSetTheme(
                            listOf(UiPrefs.THEME_AUTO, UiPrefs.THEME_LIGHT, UiPrefs.THEME_DARK)[it],
                        )
                    },
                )
            }
        }
        item {
            MiuixSection("快捷") {
                ArrowPreference(title = "进入选项", summary = "全部 ${all.size} 个开关", onClick = onOpenOptions)
                KdDivider()
                ArrowPreference(title = "关于与更新", summary = "版本、兼容表、GitHub Releases", onClick = onOpenAbout)
            }
        }
        item {
            Text(
                text = "KdKit · 适配快对 ${HostVersion.BASELINE_VERSION_NAME} · 仅在本机修改客户端行为",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
        }
    }
}

@Composable
private fun MiuixOptions(listState: LazyListState, states: Map<String, Boolean>, onSet: (String, Boolean) -> Unit) {
    val groups = remember { Group.values().toList() }
    var groupIndex by remember { mutableIntStateOf(0) }
    val group = groups.getOrElse(groupIndex) { groups.first() }
    val items = remember(group) { SettingsCopy.items(group) }

    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 96.dp)) {
        item {
            TabRow(
                tabs = groups.map { it.label },
                selectedTabIndex = groupIndex,
                onTabSelected = { groupIndex = it },
            )
        }
        item {
            MiuixSection(group.label) {
                items.forEachIndexed { i, c ->
                    val f = dev.xalor.kdkit.features.FeatureRegistry.byId(c.id) ?: return@forEachIndexed
                    MiuixToggleRow(
                        title = c.label,
                        summary = c.blurb,
                        checked = states[f.id] ?: f.defaultOn,
                        onChange = { v -> onSet(f.id, v) },
                    )
                    if (i != items.lastIndex) KdDivider()
                }
            }
        }
    }
}

@Composable
private fun MiuixToggleRow(
    title: String,
    summary: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    SwitchPreference(
        checked = checked,
        onCheckedChange = onChange,
        title = title,
        summary = summary,
    )
}

@Composable
private fun MiuixSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        SmallTitle(
            text = title,
            insideMargin = PaddingValues(start = 16.dp, top = 10.dp, bottom = 2.dp),
        )
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
internal fun KdDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 16.dp),
        thickness = 0.75.dp,
        color = MiuixTheme.colorScheme.outline.copy(alpha = 0.35f),
    )
}
