package dev.xalor.kdkit.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.xalor.kdkit.HostVersion
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdConfigBridge
import dev.xalor.kdkit.features.BaseFeature
import dev.xalor.kdkit.features.FeatureRegistry
import dev.xalor.kdkit.ui.theme.UiPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/** 底栏只有两个入口：概览看状态，选项改开关。 */
private data class DockTab(val label: String, val icon: ImageVector)

private val DockTabs = listOf(
    DockTab("概览", Icons.Default.Home),
    DockTab("选项", Icons.Default.Tune),
)

private val GroupIcons: Map<Group, ImageVector> = mapOf(
    Group.ADS to Icons.Default.Block,
    Group.CONTENT to Icons.Default.Tune,
    Group.EASE to Icons.Default.Star,
    Group.PK to Icons.Default.Star,
    Group.LOOK to Icons.Default.Palette,
    Group.DIAG to Icons.Default.BugReport,
)

private val ThemeLabels = listOf("跟随系统", "浅色", "深色")
private val ThemeKeys = listOf(UiPrefs.THEME_AUTO, UiPrefs.THEME_LIGHT, UiPrefs.THEME_DARK)

private val Groups: List<Group> = Group.values().toList()

/**
 * 悬浮底栏压住内容的补偿高度。
 *
 * `FloatingNavigationBar` 是**浮在内容之上**的，不是 `Scaffold.bottomBar` 那种占位布局 ——
 * 它不会把自己的高度让给 `padding`。所以 `padding.calculateBottomPadding()` 只含
 * 导航条安全区，滚动到最后一项时会被胶囊盖住半行（2026-11-29 截图里「广告 SDK」就是这样）。
 * 这里按底栏实测高度（96dp 内容 + 上下 padding）留出余量。
 */
private val FLOATING_BAR_CLEARANCE = 88.dp

/**
 * 顶部 TabRow 用的短标签。
 *
 * 分组全名（"内容与会员" 5 字）在 411dp 宽的手机上一行放不下 6 个 —— MIUIX `TabRow`
 * 默认每项最少 76dp，超出的会被横向滚动 + 省略号截成"内容…"。
 * 3 个字也不行：64dp 减去两侧各 12dp 内边距只剩 40dp，`去广告` 会被截成 `去…`。
 * 所以统一 2 字 + `minWidth/maxWidth` 收到 52/64dp，六个分组一屏排满、不滚动。
 */
private val GroupTabLabels = listOf("广告", "内容", "省心", "答题", "外观", "诊断")

/**
 * 设置页：**两页 + MIUIX 悬浮胶囊底栏**。
 *
 *  * 概览：配置通道状态、搜索、快捷操作、分组入口、外观与关于；
 *  * 选项：用 MIUIX `TabRow` 在分组之间横滑，下面是一整页开关。
 *
 * 全部组件来自 `top.yukonga.miuix.kmp`：`Scaffold` / `TopAppBar` / `SmallTitle` /
 * `Card` / `SwitchPreference` / `ArrowPreference` / `OverlayDropdownPreference` /
 * `FloatingNavigationBar`。不再自绘任何圆角、描边或玻璃层。
 *
 * 功能 id、热开关、`SettingsCopy` 文案、`FeatureRegistry` 全部保持不变。
 */
@Composable
fun SettingsScreen(
    mode: String,
    onSetTheme: (String) -> Unit,
    onOpenAbout: () -> Unit,
) {
    val ctx = LocalContext.current
    val all = remember { FeatureRegistry.all }
    val states = remember {
        mutableStateMapOf<String, Boolean>().apply {
            all.forEach { put(it.id, KdConfig.isOn(it.id, it.defaultOn)) }
        }
    }
    var tab by remember { mutableIntStateOf(0) }
    var groupIndex by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf<BaseFeature?>(null) }
    var optionVersion by remember { mutableIntStateOf(0) }

    val appCtx = remember(ctx) { ctx.applicationContext }
    var healthTick by remember { mutableIntStateOf(0) }
    DisposableEffect(appCtx) {
        val l: () -> Unit = { healthTick++ }
        KdConfigBridge.addStateListener(l)
        onDispose { KdConfigBridge.removeStateListener(l) }
    }
    val health by produceState<Health?>(initialValue = null, appCtx, healthTick) {
        value = withContext(Dispatchers.IO) { channelHealth(appCtx) }
    }
    val moduleVersion by produceState(initialValue = "…", appCtx) {
        value = withContext(Dispatchers.IO) { moduleVersion(appCtx) }
    }

    fun set(id: String, on: Boolean) {
        states[id] = on
        KdConfig.setApp(ctx, id, on)
    }
    fun setAll(on: Boolean) { all.forEach { set(it.id, on) } }
    fun recommended() {
        val on = SettingsCopy.recommendedOn
        all.forEach { set(it.id, it.id in on) }
    }
    fun defaults() { all.forEach { set(it.id, it.defaultOn) } }

    val scrollBehavior = MiuixScrollBehavior()
    val enabledCount = states.count { it.value }
    val title = if (tab == 0) "概览" else "选项"

    Scaffold(
        topBar = {
            KdTopBar(
                title = title,
                subtitle = "已启用 $enabledCount / ${all.size} · 快对 ${HostVersion.BASELINE_VERSION_NAME}",
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            KdFloatingTabBar(
                items = DockTabs.map { it.label to it.icon },
                selectedIndex = tab,
                onSelect = { tab = it },
            )
        },
        // MIUIX 官方 Scaffold 默认就是 `surface`（浅灰 F7F7F7 / 深色 #000），卡片是
        // `surfaceContainer`（白 / #242424）浮在上面。之前写成 `background`（纯白）导致
        // 白卡片叠白底、分组完全糊在一起，而且和顶栏的 surface 形成一条颜色断层。
        containerColor = MiuixTheme.colorScheme.surface,
    ) { padding ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val pageModifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .scrollEndHaptic()
                .overScrollVertical()

            if (tab == 0) {
                OverviewPage(
                    modifier = pageModifier,
                    contentPadding = padding,
                    all = all,
                    states = states,
                    health = health,
                    moduleVersion = moduleVersion,
                    mode = mode,
                    query = query,
                    onQuery = { query = it },
                    onSet = ::set,
                    onRecommended = ::recommended,
                    onDefaults = ::defaults,
                    onAllOff = { setAll(false) },
                    onOpenGroup = { g ->
                        groupIndex = Groups.indexOf(g).coerceAtLeast(0)
                        tab = 1
                    },
                    onSetTheme = onSetTheme,
                    onOpenAbout = onOpenAbout,
                    onDetails = { detail = it },
                )
            } else {
                OptionsPage(
                    modifier = pageModifier,
                    contentPadding = padding,
                    groupIndex = groupIndex,
                    onGroupIndex = { groupIndex = it },
                    states = states,
                    onSet = ::set,
                    onSetGroup = { g, on -> SettingsCopy.items(g).forEach { set(it.id, on) } },
                    onDetails = { detail = it },
                )
            }
        }

        detail?.let { f ->
            val copy = SettingsCopy.of(f.id)
            OverlayDialog(
                show = true,
                title = copy?.label ?: f.title,
                summary = f.summary,
                onDismissRequest = { detail = null },
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = "标识 ${f.id} · ${if (f.hot) "即时生效" else "需重启宿主"}",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    if (f.options.isEmpty()) {
                        Text(
                            text = "这个功能没有可编辑的子选项。",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    } else {
                        OptionsSection(f.options, optionVersion) { optionVersion++ }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(text = "关闭", onClick = { detail = null })
                    }
                }
            }
        }
    }
}

/* ── 概览 ─────────────────────────────────────────────────────────────── */

@Composable
private fun OverviewPage(
    modifier: Modifier,
    contentPadding: PaddingValues,
    all: List<BaseFeature>,
    states: Map<String, Boolean>,
    health: Health?,
    moduleVersion: String,
    mode: String,
    query: String,
    onQuery: (String) -> Unit,
    onSet: (String, Boolean) -> Unit,
    onRecommended: () -> Unit,
    onDefaults: () -> Unit,
    onAllOff: () -> Unit,
    onOpenGroup: (Group) -> Unit,
    onSetTheme: (String) -> Unit,
    onOpenAbout: () -> Unit,
    onDetails: (BaseFeature) -> Unit,
) {
    val hits = remember(query) {
        val q = query.trim()
        if (q.isEmpty()) emptyList() else all.filter { f ->
            val c = SettingsCopy.of(f.id)
            ((c?.label ?: f.title) + " " + (c?.blurb ?: f.summary) + " " + f.id)
                .contains(q, ignoreCase = true)
        }
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding() + FLOATING_BAR_CLEARANCE,
        ),
    ) {
        item(key = "overview-status") {
            HealthCard(health, moduleVersion)
        }
        item(key = "overview-search") {
            SearchField(query, onQuery)
        }
        if (query.isNotBlank()) {
            item(key = "overview-hits") {
                KdSection(title = "搜索结果（${hits.size}）") {
                    if (hits.isEmpty()) {
                        KdEmptyHint("没有匹配的功能，换个词试试")
                    } else {
                        hits.forEachIndexed { i, f ->
                            FeatureToggleRow(
                                f = f,
                                checked = states[f.id] == true,
                                onDetails = { onDetails(f) },
                                onChange = { v -> onSet(f.id, v) },
                            )
                            if (i != hits.lastIndex) KdDivider()
                        }
                    }
                }
            }
        } else {
            item(key = "overview-quick") {
                KdSection(title = "快捷操作") {
                    KdNavRow(
                        icon = Icons.Default.Star,
                        title = "推荐配置",
                        summary = "去广告、内容、省心、外观全开；诊断全关",
                        onClick = onRecommended,
                    )
                    KdDivider()
                    KdNavRow(
                        icon = Icons.Default.Refresh,
                        title = "恢复默认",
                        summary = "每一项回到功能自己声明的默认值",
                        onClick = onDefaults,
                    )
                    KdDivider()
                    KdNavRow(
                        icon = Icons.Default.Close,
                        title = "全部关闭",
                        summary = "所有开关归零；诊断也会一起关",
                        onClick = onAllOff,
                    )
                }
            }
            item(key = "overview-groups") {
                KdSection(title = "功能分组") {
                    Groups.forEachIndexed { i, g ->
                        val items = SettingsCopy.items(g)
                        val on = items.count { states[it.id] == true }
                        KdNavRow(
                            icon = GroupIcons[g] ?: Icons.Default.Tune,
                            title = g.label,
                            summary = g.blurb,
                            value = "$on/${items.size}",
                            onClick = { onOpenGroup(g) },
                        )
                        if (i != Groups.lastIndex) KdDivider()
                    }
                }
            }
            item(key = "overview-look") {
                KdSection(title = "外观与关于") {
                    KdDropdownRow(
                        icon = Icons.Default.Palette,
                        title = "外观模式",
                        summary = "跟随系统或固定浅色 / 深色",
                        items = ThemeLabels,
                        selectedIndex = ThemeKeys.indexOf(mode).coerceAtLeast(0),
                        onSelectedIndexChange = { onSetTheme(ThemeKeys[it]) },
                    )
                    KdDivider()
                    KdNavRow(
                        icon = Icons.Default.Info,
                        title = "关于与更新",
                        summary = "模块版本、兼容版本与 GitHub Releases",
                        onClick = onOpenAbout,
                    )
                }
            }
        }
        item(key = "overview-footer") {
            KdFooter("KdKit · 适配快对 7.11.2 / 6.21.11 · 仅在本机修改客户端行为")
        }
    }
}

/* ── 选项 ─────────────────────────────────────────────────────────────── */

@Composable
private fun OptionsPage(
    modifier: Modifier,
    contentPadding: PaddingValues,
    groupIndex: Int,
    onGroupIndex: (Int) -> Unit,
    states: Map<String, Boolean>,
    onSet: (String, Boolean) -> Unit,
    onSetGroup: (Group, Boolean) -> Unit,
    onDetails: (BaseFeature) -> Unit,
) {
    val group = Groups.getOrElse(groupIndex) { Groups.first() }
    val items = remember(group) { SettingsCopy.items(group) }
    Column(Modifier.fillMaxSize()) {
        // 分组切换固定在顶部：滑到底部也能直接换组，不用先滚回去。
        // TabRow 内部是 `.height(42.dp)` 固定高度，把 padding 传给它会挤进这 42dp 里
        // 把胶囊顶部裁掉。所以 padding 放外层 Box。
        // 左右各留 12dp：TabRow 的选中胶囊贴在滚动区首项边缘，容器零内边距时
        // 首项胶囊会被裁掉左半边（截图里"广告"左边直接切平）。
        Box(
            Modifier.padding(
                start = 12.dp,
                end = 12.dp,
                top = contentPadding.calculateTopPadding() + 6.dp,
                bottom = 6.dp,
            ),
        ) {
            TabRow(
                tabs = GroupTabLabels,
                selectedTabIndex = groupIndex,
                onTabSelected = onGroupIndex,
                minWidth = 52.dp,
                maxWidth = 64.dp,
                itemSpacing = 6.dp,
            )
        }
        LazyColumn(
            // 必须 weight(1f)：Column 里的非加权子项会拿到整屏高度约束，
            // LazyColumn 就会连 TabRow 的高度一起吃掉，最后一行被顶出屏幕。
            modifier = modifier.weight(1f),
            contentPadding = PaddingValues(
                top = 4.dp,
                bottom = contentPadding.calculateBottomPadding() + FLOATING_BAR_CLEARANCE,
            ),
        ) {
            if (group == Group.DIAG) {
                item(key = "options-diag-warning") {
                    KdNoteCard(
                        icon = Icons.Default.Info,
                        title = "排障专用",
                        summary = "这些开关会记录请求、签名或页面内容并写入抓取文件。平时保持关闭，排障时再逐项打开。",
                        warning = true,
                    )
                }
            }
            item(key = "options-group") {
                KdSection(
                    title = group.label,
                    onAll = { onSetGroup(group, true) },
                    onNone = { onSetGroup(group, false) },
                ) {
                    items.forEachIndexed { i, c ->
                        val f = FeatureRegistry.byId(c.id) ?: return@forEachIndexed
                        FeatureToggleRow(
                            f = f,
                            checked = states[f.id] == true,
                            onDetails = { onDetails(f) },
                            onChange = { v -> onSet(f.id, v) },
                        )
                        if (i != items.lastIndex) KdDivider()
                    }
                }
            }
            item(key = "options-footer") {
                KdFooter(
                    when (group) {
                        Group.ADS -> "广告位源头与 SDK 拦截更彻底；若影响第三方登录，可单独关闭。"
                        Group.DIAG -> "抓取文件与日志只保存在本机；不要把它们上传到公开渠道。"
                        else -> "改动即时生效；少数功能需要重启快对。"
                    },
                )
            }
        }
    }
}

/* ── 共享行 ───────────────────────────────────────────────────────────── */

@Composable
private fun HealthCard(health: Health?, moduleVersion: String) {
    val pending = health == null
    val ok = health?.ok == true
    val accent = when {
        pending -> MiuixTheme.colorScheme.primary
        ok -> Color(0xFF35C759)
        else -> Color(0xFFE0A100)
    }
    val title = when {
        pending -> "正在检查配置通道…"
        ok -> "配置通道正常"
        else -> "配置通道待检查"
    }
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.defaultColors(),
        insideMargin = PaddingValues(0.dp),
    ) {
        BasicComponent(
            title = title,
            summary = health?.line ?: "读取本机状态文件与 libxposed 配置…",
            startAction = {
                Icon(
                    imageVector = if (ok) Icons.Default.Check else Icons.Default.Info,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 8.dp).size(24.dp),
                    tint = accent,
                )
            },
            endActions = {
                Text(
                    text = "v$moduleVersion",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            },
        )
    }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    TextField(
        value = query,
        onValueChange = onQuery,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        label = "搜索功能、说明或标识",
        useLabelAsPlaceholder = true,
        singleLine = true,
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                // 对齐基线是**卡片标题**，不是胶囊左边缘：卡片是 16dp 内边距 + 30dp 图标位
                // + 8dp 间隔 ⇒ 正文从 54dp 起。放大镜 22dp，左 16dp 与卡片图标同线，
                // 右 16dp 补齐到 54dp，占位文字才和下面的「推荐配置」「去广告」同一条竖线。
                // （官方 `SearchBar` 是 16/8，配 24dp 图标时正文落在 48dp，仍差 6dp。）
                modifier = Modifier.padding(start = 16.dp, end = 16.dp).size(22.dp),
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                TextButton(
                    text = "清空",
                    onClick = { onQuery("") },
                    minWidth = 0.dp,
                    minHeight = 32.dp,
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    colors = ButtonDefaults.textButtonColors(
                        color = Color.Transparent,
                        textColor = MiuixTheme.colorScheme.primary,
                    ),
                    textStyle = MiuixTheme.textStyles.footnote1,
                )
            }
        },
    )
}

@Composable
private fun FeatureToggleRow(
    f: BaseFeature,
    checked: Boolean,
    onDetails: () -> Unit,
    onChange: (Boolean) -> Unit,
) {
    val copy = SettingsCopy.of(f.id)
    val label = copy?.label ?: f.title
    val blurb = copy?.blurb ?: f.summary
    val icon = GroupIcons[SettingsCopy.groupOf(f.id)] ?: Icons.Default.Tune
    KdToggleRow(
        icon = icon,
        title = label,
        summary = blurb,
        checked = checked,
        onChange = onChange,
        onDetails = onDetails,
    )
}

private fun moduleVersion(ctx: Context): String = runCatching {
    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
}.getOrDefault("?")
