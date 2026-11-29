package dev.xalor.kdkit.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.FloatingNavigationBar
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 设置页的 MIUIX 基元。
 *
 * 这里的结构直接对齐 compose-miuix-ui 官方示例与 FuseHide 的
 * `SettingsItemsMiuix`：`SmallTitle` 分组标题 + `Card` 包住一组
 * `SwitchPreference` / `ArrowPreference`，组内用 1px 分隔线。
 * 不再自绘圆角、描边或玻璃底色 —— 那套东西正是上一版“不像 MIUIX”的来源。
 */

@Composable
fun KdTopBar(
    title: String,
    subtitle: String,
    scrollBehavior: ScrollBehavior,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = title,
        largeTitle = title,
        subtitle = subtitle,
        scrollBehavior = scrollBehavior,
        color = MiuixTheme.colorScheme.surface,
        navigationIcon = navigationIcon,
        actions = actions,
    )
}

@Composable
fun KdSection(
    title: String,
    onAll: (() -> Unit)? = null,
    onNone: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SmallTitle(
                text = title,
                modifier = Modifier.weight(1f),
                insideMargin = PaddingValues(start = 16.dp, top = 10.dp, bottom = 2.dp),
            )
            if (onAll != null) KdHeaderAction("全开", onAll)
            if (onNone != null) KdHeaderAction("全关", onNone)
        }
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun KdHeaderAction(text: String, onClick: () -> Unit) {
    TextButton(
        text = text,
        onClick = onClick,
        minWidth = 0.dp,
        minHeight = 32.dp,
        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        colors = ButtonDefaults.textButtonColors(
            color = Color.Transparent,
            textColor = MiuixTheme.colorScheme.primary,
        ),
        textStyle = MiuixTheme.textStyles.footnote1,
    )
}

@Composable
fun KdDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 16.dp),
        thickness = 0.75.dp,
        color = MiuixTheme.colorScheme.outline.copy(alpha = 0.35f),
    )
}

@Composable
fun KdToggleRow(
    icon: ImageVector,
    title: String,
    summary: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    onDetails: () -> Unit,
) {
    SwitchPreference(
        checked = checked,
        onCheckedChange = onChange,
        title = title,
        summary = summary,
        startAction = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.padding(end = 8.dp).size(22.dp),
                tint = MiuixTheme.colorScheme.primary,
            )
        },
        endActions = {
            IconButton(
                onClick = onDetails,
                minWidth = 32.dp,
                minHeight = 32.dp,
            ) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = "$title 详情",
                    modifier = Modifier.size(18.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                )
            }
        },
    )
}

@Composable
fun KdNavRow(
    icon: ImageVector,
    title: String,
    summary: String? = null,
    value: String? = null,
    onClick: () -> Unit,
) {
    ArrowPreference(
        title = title,
        summary = summary,
        onClick = onClick,
        startAction = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.padding(end = 8.dp).size(22.dp),
                tint = MiuixTheme.colorScheme.primary,
            )
        },
        endActions = {
            if (value != null) {
                Text(
                    text = value,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
        },
    )
}

@Composable
fun KdDropdownRow(
    icon: ImageVector,
    title: String,
    summary: String,
    items: List<String>,
    selectedIndex: Int,
    onSelectedIndexChange: (Int) -> Unit,
) {
    OverlayDropdownPreference(
        items = items,
        selectedIndex = selectedIndex,
        title = title,
        summary = summary,
        startAction = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.padding(end = 8.dp).size(22.dp),
                tint = MiuixTheme.colorScheme.primary,
            )
        },
        onSelectedIndexChange = onSelectedIndexChange,
    )
}

@Composable
fun KdNoteCard(
    icon: ImageVector,
    title: String,
    summary: String,
    warning: Boolean = false,
) {
    val c = MiuixTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.defaultColors(
            color = if (warning) c.errorContainer else c.surfaceContainer,
            contentColor = if (warning) c.onErrorContainer else c.onSurfaceContainer,
        ),
        insideMargin = PaddingValues(0.dp),
    ) {
        BasicComponent(
            title = title,
            summary = summary,
            startAction = {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 8.dp).size(22.dp),
                    tint = if (warning) c.error else c.primary,
                )
            },
        )
    }
}

@Composable
fun KdEmptyHint(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.body2,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.fillMaxWidth().padding(16.dp),
    )
}

@Composable
fun KdFooter(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote2,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp),
    )
}

@Composable
fun KdRowGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(0.dp),
        content = content,
    )
}

/**
 * 悬浮胶囊底栏（MIUIX `FloatingNavigationBar` + 自带的图标/文字项）。
 *
 * 0.9.3 的 `FloatingNavigationBarItem` 只画图标不画标签，两页导航会变成"两个没有名字的
 * 图标"，所以这里只借它的胶囊容器（圆角、阴影、底部安全区），项自己画图标 + 文字。
 */
@Composable
fun KdFloatingTabBar(
    items: List<Pair<String, ImageVector>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    FloatingNavigationBar {
        Row(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { index, (label, icon) ->
                val selected = index == selectedIndex
                val tint = if (selected) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                }
                Column(
                    modifier = Modifier
                        .width(96.dp)
                        .selectable(
                            selected = selected,
                            onClick = { onSelect(index) },
                            role = Role.Tab,
                        )
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        modifier = Modifier.size(24.dp),
                        tint = tint,
                    )
                    Text(
                        text = label,
                        style = MiuixTheme.textStyles.footnote2,
                        color = tint,
                    )
                }
            }
        }
    }
}
