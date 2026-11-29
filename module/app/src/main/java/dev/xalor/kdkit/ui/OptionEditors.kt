package dev.xalor.kdkit.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdOption
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 通用子选项编辑器：设置页不再为每个功能写一遍界面。
 *
 * 由来：模块里已经存在 7 个"代码在读、界面写不了"的键（`pk_mock` / `pk_auto_answer` /
 * `bridge_guard_probe_remove_loading` / `native_exit_guard_control` / `page_js_script` /
 * `bridge_guard_list` / `bridge_guard_http_allow`）。它们只能靠 kit 脚本或手工改 prefs 才能设置。
 * 现在每个键都是 [KdOption]，由功能自己声明，这里按 `kind` 渲染：
 *  * BOOLEAN → 开关行；
 *  * STRING  → 文本框 + 保存（多行不换行、立即写回 app prefs）。
 *
 * `userEditable = false` 的键（目前只有 `page_js_script`）只显示当前值 —— 它由
 * `kit/scripts/call_page_js.py` 写入，手输一段 JS 到手机输入框里没有实际意义。
 */
@Composable
fun OptionsSection(options: List<KdOption>, version: Int, onChange: () -> Unit) {
    if (options.isEmpty()) return
    Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val bools = options.filter { it.kind == KdOption.Kind.BOOLEAN }
        val texts = options.filter { it.kind == KdOption.Kind.STRING }
        if (bools.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                bools.forEachIndexed { i, o ->
                    BooleanOptionRow(o, version, onChange)
                    if (i != bools.lastIndex) KdDivider()
                }
            }
        }
        for (o in texts) {
            when (o.kind) {
                KdOption.Kind.STRING -> StringOptionRow(o, version, onChange)
                KdOption.Kind.BOOLEAN -> Unit
            }
        }
    }
}

@Composable
private fun BooleanOptionRow(o: KdOption, version: Int, onChange: () -> Unit) {
    val ctx = LocalContext.current
    val checked = remember(o.key, version) { KdConfig.isOn(o.key, o.defaultBool) }
    SwitchPreference(
        checked = checked,
        onCheckedChange = { v ->
            KdConfig.setApp(ctx, o.key, v)
            onChange()
        },
        title = o.title,
        summary = o.summary,
    )
}

@Composable
private fun OptionLabel(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.body1,
        color = MiuixTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun OptionSummary(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote2,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun StringOptionRow(o: KdOption, version: Int, onChange: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember(o.key, version) { mutableStateOf(KdConfig.getString(o.key, o.default)) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OptionLabel(o.title)
        OptionSummary(o.summary)
        if (!o.userEditable) {
            Text(
                text = "当前值：${KdConfig.getString(o.key, o.default).ifBlank { "（空）" }}",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            return
        }
        TextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = o.default.ifBlank { "（空）" },
            useLabelAsPlaceholder = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    KdConfig.setAppString(ctx, o.key, text.trim())
                    onChange()
                },
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text("保存", color = MiuixTheme.colorScheme.onPrimary)
            }
            Button(
                onClick = {
                    text = o.default
                    KdConfig.setAppString(ctx, o.key, o.default)
                    onChange()
                },
            ) {
                Text("恢复默认")
            }
        }
    }
}
