package dev.xalor.kdkit.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.xalor.kdkit.features.FeatureRegistry
import dev.xalor.kdkit.ui.theme.UiPrefs

/**
 * Material 3 引擎下的设置页。
 *
 * 这一档刻意用最"安卓原生"的构件：`TopAppBar` + `ListItem` + `Switch` +
 * `NavigationBar` / `TabRow`。和 MIUIX 那档的区别不只是配色 —— 布局节奏、
 * 行高、分隔线都按 Material 3 的规格来，而不是把 MIUIX 换个颜色。
 *
 * 底栏形态同样读 [UiPrefs.barStyle]：悬浮/贴底时用 `NavigationBar`，顶部标签时用 `TabRow`。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun M3SettingsScreen(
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
            Column {
                TopAppBar(
                    title = { Text(if (page == 0) "KdKit" else "选项") },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                )
                // 顶部标签形态：把「概览 / 选项」放到标题栏下方，底部不放任何东西。
                if (barStyle == UiPrefs.BAR_TABS) {
                    TabRow(selectedTabIndex = page) {
                        listOf("概览", "选项").forEachIndexed { i, label ->
                            Tab(
                                selected = i == page,
                                onClick = { page = i },
                                text = { Text(label) },
                            )
                        }
                    }
                }
            }
        },
        bottomBar = {
            if (barStyle == UiPrefs.BAR_FLOATING || barStyle == UiPrefs.BAR_DOCKED) {
                NavigationBar {
                    listOf("概览" to "home", "选项" to "options").forEachIndexed { i, (label, icon) ->
                        NavigationBarItem(
                            selected = i == page,
                            onClick = { page = i },
                            icon = { KdIcon(icon, size = 22.dp) },
                            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).twoPageSwipe(page) { page = it }) {
            when (page) {
                0 -> M3Overview(listState, mode, onSetTheme, engine, barStyle, onSetEngine, onSetBar, onOpenAbout) { page = 1 }
                else -> M3Options(listState, states, onSet)
            }
        }
    }
}

@Composable
private fun M3Overview(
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
    val all = remember { FeatureRegistry.all }
    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
        item { M3Header("外观") }
        item {
            M3Choice("界面引擎", UiPrefs.ENGINE_LABELS, UiPrefs.ENGINE_KEYS.indexOf(engine)) {
                onSetEngine(UiPrefs.ENGINE_KEYS[it])
            }
        }
        item {
            M3Choice("底栏形态", UiPrefs.BAR_LABELS, UiPrefs.BAR_KEYS.indexOf(barStyle)) {
                onSetBar(UiPrefs.BAR_KEYS[it])
            }
        }
        item {
            M3Choice(
                "外观模式",
                listOf("跟随系统", "浅色", "深色"),
                listOf(UiPrefs.THEME_AUTO, UiPrefs.THEME_LIGHT, UiPrefs.THEME_DARK).indexOf(mode),
            ) {
                onSetTheme(listOf(UiPrefs.THEME_AUTO, UiPrefs.THEME_LIGHT, UiPrefs.THEME_DARK)[it])
            }
        }
        item { M3Header("快捷") }
        item {
            ListItem(
                headlineContent = { Text("进入选项") },
                supportingContent = { Text("全部 ${all.size} 个开关") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                    .clickable { onOpenOptions() },
            )
        }
        item {
            ListItem(
                headlineContent = { Text("关于与更新") },
                supportingContent = { Text("版本、兼容表、GitHub Releases") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                    .clickable { onOpenAbout() },
            )
        }
    }
}

@Composable
private fun M3Options(listState: LazyListState, states: Map<String, Boolean>, onSet: (String, Boolean) -> Unit) {
    val groups = remember { Group.values().toList() }
    var groupIndex by remember { mutableIntStateOf(0) }
    val group = groups.getOrElse(groupIndex) { groups.first() }
    val items = remember(group) { SettingsCopy.items(group) }

    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = groupIndex) {
            groups.forEachIndexed { i, g ->
                Tab(selected = i == groupIndex, onClick = { groupIndex = i }, text = { Text(g.label) })
            }
        }
        LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
            items(items.size) { idx ->
                val c = items[idx]
                val f = FeatureRegistry.byId(c.id)
                if (f != null) {
                    ListItem(
                        headlineContent = { Text(c.label) },
                        supportingContent = { Text(c.blurb) },
                        trailingContent = {
                            Switch(
                                checked = states[f.id] ?: f.defaultOn,
                                onCheckedChange = { onSet(f.id, it) },
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun M3Header(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun M3Choice(title: String, labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { open = true }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = labels.getOrElse(selected) { labels.first() },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            labels.forEachIndexed { i, label ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = { onSelect(i); open = false },
                    trailingIcon = if (i == selected) {
                        { Icon(Icons.Default.Check, contentDescription = null) }
                    } else null,
                )
            }
        }
    }
}
