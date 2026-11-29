package dev.xalor.kdkit.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdOption
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListCard
import ui.feice.mochi.list.MochiListSectionHeader
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.theme.MochiTheme

/**
 * 通用子选项编辑器：设置页不再为每个功能写一遍界面。
 *
 * 由来：模块里已经存在 7 个"代码在读、界面写不了"的键（`pk_mock` / `pk_auto_answer` /
 * `bridge_guard_probe_remove_loading` / `native_exit_guard_control` / `page_js_script` /
 * `bridge_guard_list` / `bridge_guard_http_allow`）。它们只能靠 kit 脚本或手工改 prefs 才能设置。
 * 现在每个键都是 [KdOption]，由功能自己声明，这里按 `kind` 渲染：
 *  * BOOLEAN → 开关行；
 *  * STRING  → 文本框 + 保存（单行、立即写回 app prefs）。
 *
 * `userEditable = false` 的键（目前只有 `page_js_script`）只显示当前值 —— 它由
 * `kit/scripts/call_page_js.py` 写入，手输一段 JS 到手机输入框里没有实际意义。
 */
@Composable
fun OptionsSection(options: List<KdOption>, version: Int, onChange: () -> Unit) {
    if (options.isEmpty()) return
    val bools = options.filter { it.kind == KdOption.Kind.BOOLEAN }
    val texts = options.filter { it.kind == KdOption.Kind.STRING }
    Column(verticalArrangement = Arrangement.spacedBy(MochiListDefaults.SectionSpacing)) {
        if (bools.isNotEmpty()) {
            Column {
                MochiListSectionHeader("开关")
                MochiListCard {
                    bools.forEachIndexed { i, o ->
                        BooleanOptionRow(o, version, onChange)
                        if (i != bools.lastIndex) OptionDivider()
                    }
                }
            }
        }
        if (texts.isNotEmpty()) {
            Column {
                MochiListSectionHeader("文本")
                MochiListCard {
                    texts.forEachIndexed { i, o ->
                        StringOptionRow(o, version, onChange)
                        if (i != texts.lastIndex) OptionDivider()
                    }
                }
            }
        }
    }
}

/**
 * 弹窗里的子选项标题常常长到 8–12 个字（「同时统一原生窗口配色」），
 * `MochiListRow` 的标题固定单行会把它们截成「同时统一原生…」。
 * 这里用卡片 + 自绘行，标题允许折到两行、说明折到三行。
 */
private val OptionTitleLines = 2
private val OptionSubtitleLines = 3

@Composable
private fun BooleanOptionRow(o: KdOption, version: Int, onChange: () -> Unit) {
    val ctx = LocalContext.current
    val checked = remember(o.key, version) { KdConfig.isOn(o.key, o.defaultBool) }
    OptionRow(
        title = o.title,
        subtitle = o.summary.ifBlank { null },
        icon = if (checked) "toggle" else "circle",
        iconColor = GroupEaseColor,
        // 开关自己处理点击：整行不再可点，避免点开关时行和开关各写一次相反的值。
        trailing = {
            MochiSwitch(
                checked = checked,
                onCheckedChange = { v ->
                    KdConfig.setApp(ctx, o.key, v)
                    onChange()
                },
            )
        },
    )
}

@Composable
private fun StringOptionRow(o: KdOption, version: Int, onChange: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember(o.key, version) { mutableStateOf(KdConfig.getString(o.key, o.default)) }
    if (!o.userEditable) {
        OptionRow(
            title = o.title,
            subtitle = o.summary.ifBlank { null },
            icon = "code",
            iconColor = GroupDiagColor,
            trailing = {
                Text(
                    KdConfig.getString(o.key, o.default).ifBlank { "（空）" },
                    style = MochiTheme.textStyles.subhead,
                    color = MochiTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            },
        )
        return
    }
    Row(
        Modifier.fillMaxWidth().padding(MochiListDefaults.RowPadding),
        verticalAlignment = Alignment.Top,
    ) {
        KdTileIcon("pencil", GroupDiagColor)
        Spacer(Modifier.width(MochiListDefaults.LeadingGap))
        Column(Modifier.weight(1f)) {
            Text(
                o.title,
                style = MochiTheme.textStyles.body,
                color = MochiTheme.colorScheme.onSurface,
                maxLines = OptionTitleLines,
            )
            if (o.summary.isNotBlank()) {
                Text(
                    o.summary,
                    style = MochiTheme.textStyles.subhead,
                    color = MochiTheme.colorScheme.onSurfaceVariant,
                    maxLines = OptionSubtitleLines,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            MochiTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                placeholder = o.default.ifBlank { "（空）" },
                singleLine = true,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(top = 10.dp),
            ) {
                // 弹窗宽度有限，MochiButton 自带横向内边距，四个字的「恢复默认」会被挤掉一个
                // 字形（只剩「恢复默」）。这里用两字文案 + 各占一半宽度，任何宽度下都完整。
                MochiButton(
                    onClick = {
                        KdConfig.setAppString(ctx, o.key, text.trim())
                        onChange()
                    },
                    modifier = Modifier.weight(1f),
                    style = MochiButtonStyle.Filled,
                ) {
                    Text("保存", style = MochiTheme.textStyles.body, maxLines = 1, softWrap = false)
                }
                MochiButton(
                    onClick = {
                        text = o.default
                        KdConfig.setAppString(ctx, o.key, o.default)
                        onChange()
                    },
                    modifier = Modifier.weight(1f),
                    style = MochiButtonStyle.Tonal,
                ) {
                    Text("重置", style = MochiTheme.textStyles.body, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/** 卡片内的一行：图标块 + 可折行的标题/说明 + 行尾控件。 */
@Composable
private fun OptionRow(
    title: String,
    subtitle: String?,
    icon: String,
    iconColor: Color,
    trailing: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = MochiListDefaults.RowPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KdTileIcon(icon, iconColor)
        Spacer(Modifier.width(MochiListDefaults.LeadingGap))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MochiTheme.textStyles.body,
                color = MochiTheme.colorScheme.onSurface,
                maxLines = OptionTitleLines,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MochiTheme.textStyles.subhead,
                    color = MochiTheme.colorScheme.onSurfaceVariant,
                    maxLines = OptionSubtitleLines,
                    modifier = Modifier.padding(top = MochiListDefaults.SupportingTextGap),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        trailing()
    }
}

/** 自绘行不会向 Mochi 的卡片登记分隔线，所以这里手画一条，起点和文字对齐。 */
@Composable
private fun OptionDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = MochiListDefaults.RowPadding + MochiListDefaults.LeadingSize + MochiListDefaults.LeadingGap)
            .height(0.5.dp)
            .background(MochiTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    )
}
