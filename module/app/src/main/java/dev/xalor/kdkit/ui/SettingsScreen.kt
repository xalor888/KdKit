package dev.xalor.kdkit.ui

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.xalor.kdkit.HostVersion
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdConfigBridge
import dev.xalor.kdkit.features.BaseFeature
import dev.xalor.kdkit.features.FeatureRegistry
import dev.xalor.kdkit.ui.theme.UiPrefs
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiChipGroup
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogScrollContent
import ui.feice.mochi.basic.MochiSearchBar
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.basic.MochiTabItem
import ui.feice.mochi.list.MochiListButton
import ui.feice.mochi.list.MochiListPickerRow
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.list.mochiListSection
import ui.feice.mochi.navigation.MochiLazyLargeTitleScaffold
import ui.feice.mochi.navigation.MochiTabScaffold
import ui.feice.mochi.navigation.rememberMochiTabScaffoldState
import ui.feice.mochi.theme.MochiDefaults

private val ThemeLabels: List<String> = listOf("跟随系统", "浅色", "深色")
private val ThemeKeys: List<String> = listOf(UiPrefs.THEME_AUTO, UiPrefs.THEME_LIGHT, UiPrefs.THEME_DARK)

private val Groups: List<Group> = Group.values().toList()

/**
 * 底部标签栏的两项。选中态用 Filled 图标 + 玻璃选中块（MochiTabBar 自带），
 * 所以这里只需要给出「线性 / 实心」两套图标。
 */
private val DockTabs: ImmutableList<MochiTabItem> = persistentListOf(
    MochiTabItem(
        label = "概览",
        selectedIcon = { tint -> KdIcon("home", tint = tint, size = 24.dp, filled = true) },
        icon = { tint -> KdIcon("home", tint = tint, size = 24.dp, strokeWidth = 2f) },
    ),
    MochiTabItem(
        label = "选项",
        selectedIcon = { tint -> KdIcon("options", tint = tint, size = 24.dp, filled = true) },
        icon = { tint -> KdIcon("options", tint = tint, size = 24.dp, strokeWidth = 2f) },
    ),
)

/**
 * 设置页：**两页 + Liquid Glass 悬浮标签栏**。
 *
 *  * 概览：配置通道状态、搜索、快捷操作、分组入口、外观与关于；
 *  * 选项：分组筛选（可折行 chips）+ 一整页开关。
 *
 * 全部组件来自 `ui.feice.mochi`：`MochiTabScaffold`（玻璃底栏）/ `MochiLazyLargeTitleScaffold`
 * （折叠大标题 + 滚动边缘模糊 + 下拉刷新）/ `MochiListRow` / `MochiSwitch` / `MochiDialog`。
 *
 * 底栏高度补偿不用手写：`MochiTabScaffold` 通过 `LocalMochiBottomBarInset` 把底栏实际高度
 * 告诉标题骨架，列表最后一项自动停在胶囊上方 —— 之前那版 `FLOATING_BAR_CLEARANCE = 88.dp`
 * 硬编码就是这么被删掉的。
 *
 * 功能 id、热开关、`SettingsCopy` 文案、`FeatureRegistry`、搜索与详情逻辑全部保持不变。
 */
@Composable
fun SettingsScreen(
    mode: String,
    onSetTheme: (String) -> Unit,
    onOpenAbout: () -> Unit,
    engine: String,
    barStyle: String,
    onSetEngine: (String) -> Unit,
    onSetBar: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val all = remember { FeatureRegistry.all }
    val states = remember {
        mutableStateMapOf<String, Boolean>().apply {
            all.forEach { put(it.id, KdConfig.isOn(it.id, it.defaultOn)) }
        }
    }
    val tabState = rememberMochiTabScaffoldState(0)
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

    val enabledCount = states.count { it.value }
    val subtitle = "已启用 $enabledCount / ${all.size} · 快对 ${HostVersion.BASELINE_VERSION_NAME}"

    val pageContent: @Composable (Int) -> Unit = { index ->
        AnimatedContent(
            targetState = index,
            transitionSpec = {
                (fadeIn(tween(180)) + slideInHorizontally(tween(220)) { it / 14 })
                    .togetherWith(fadeOut(tween(120)) + slideOutHorizontally(tween(220)) { -it / 14 })
            },
            label = "kdkit-tab-switch",
        ) { page ->
            if (page == 0) {
                OverviewPage(
                    all = all,
                    states = states,
                    health = health,
                    moduleVersion = moduleVersion,
                    subtitle = subtitle,
                    mode = mode,
                    query = query,
                    onQuery = { query = it },
                    onSet = ::set,
                    onRecommended = ::recommended,
                    onDefaults = ::defaults,
                    onAllOff = { setAll(false) },
                    onOpenGroup = { g ->
                        groupIndex = Groups.indexOf(g).coerceAtLeast(0)
                        tabState.select(1)
                    },
                    engine = engine,
                    barStyle = barStyle,
                    onSetEngine = onSetEngine,
                    onSetBar = onSetBar,
                    onSetTheme = onSetTheme,
                    onOpenAbout = onOpenAbout,
                    onDetails = { detail = it },
                )
            } else {
                OptionsPage(
                    all = all,
                    groupIndex = groupIndex,
                    onGroupIndex = { groupIndex = it },
                    states = states,
                    subtitle = subtitle,
                    onSet = ::set,
                    onSetGroup = { g, on -> SettingsCopy.items(g).forEach { set(it.id, on) } },
                    onDetails = { detail = it },
                )
            }
        }
    }

    when (barStyle) {
        // 贴底整条：内容铺满，底部自绘一条不悬浮的导航条。
        UiPrefs.BAR_DOCKED -> Column(Modifier.fillMaxSize().background(MochiDefaults.groupedBackground())) {
            Box(Modifier.weight(1f).horizontalTabSwipe(tabState)) { pageContent(tabState.selectedIndex) }
            KdDockedTabBar(
                tabs = listOf("概览" to "home", "选项" to "options"),
                selectedIndex = tabState.selectedIndex,
                onSelect = { tabState.select(it) },
            )
        }
        // 顶部标签：底栏整个不要，切换放到标题栏下方。
        UiPrefs.BAR_TABS -> Column(Modifier.fillMaxSize().background(MochiDefaults.groupedBackground())) {
            Box(Modifier.statusBarsPadding()) {
            MochiChipGroup(wrap = false, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                MochiChip(label = "概览", selected = tabState.selectedIndex == 0, onClick = { tabState.select(0) })
                MochiChip(label = "选项", selected = tabState.selectedIndex == 1, onClick = { tabState.select(1) })
            }
            }
            Box(Modifier.weight(1f).horizontalTabSwipe(tabState)) { pageContent(tabState.selectedIndex) }
        }
        // 默认：悬浮玻璃胶囊（Mochi 自带）。
        else -> MochiTabScaffold(
            items = DockTabs,
            state = tabState,
            onSelect = { },
            background = MochiDefaults.groupedBackground(),
        ) { index -> pageContent(index) }
    }

    detail?.let { f ->
        val copy = SettingsCopy.of(f.id)
        MochiDialog(
            visible = true,
            onDismissRequest = { detail = null },
            title = copy?.label ?: f.title,
            message = f.summary,
            actions = persistentListOf(
                MochiDialogAction(
                    label = "关闭",
                    role = MochiDialogActionRole.Cancel,
                    onClick = { detail = null },
                ),
            ),
        ) {
            MochiDialogScrollContent {
                MochiListRow(
                    title = "标识 ${f.id}",
                    subtitle = if (f.hot) "即时生效" else "需重启宿主",
                    leadingStyle = ui.feice.mochi.list.MochiListLeadingStyle.Symbol,
                    leading = { KdIcon(if (f.hot) "zap" else "refresh", size = 18.dp) },
                )
                if (f.options.isEmpty()) {
                    MochiListRow(
                        title = "没有可编辑的子选项",
                        leadingStyle = ui.feice.mochi.list.MochiListLeadingStyle.Symbol,
                        leading = { KdIcon("info", size = 18.dp) },
                    )
                } else {
                    OptionsSection(f.options, optionVersion) { optionVersion++ }
                }
            }
        }
    }
}

/* ── 概览 ─────────────────────────────────────────────────────────────── */

@Composable
private fun OverviewPage(
    all: List<BaseFeature>,
    states: Map<String, Boolean>,
    health: Health?,
    moduleVersion: String,
    subtitle: String,
    mode: String,
    query: String,
    onQuery: (String) -> Unit,
    onSet: (String, Boolean) -> Unit,
    onRecommended: () -> Unit,
    onDefaults: () -> Unit,
    onAllOff: () -> Unit,
    onOpenGroup: (Group) -> Unit,
    engine: String,
    barStyle: String,
    onSetEngine: (String) -> Unit,
    onSetBar: (String) -> Unit,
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

    MochiLazyLargeTitleScaffold(
        title = "KdKit",
        subtitle = subtitle,
        searchBar = {
            MochiSearchBar(
                query = query,
                onQueryChange = onQuery,
                placeholder = "搜索功能、说明或标识",
                onCancel = { onQuery("") },
            )
        },
    ) {
        mochiListSection("overview-status", header = "状态") {
            row(key = "health") {
                HealthRow(health, moduleVersion)
            }
        }

        if (query.isNotBlank()) {
            mochiListSection("overview-hits", header = "搜索结果（${hits.size}）") {
                if (hits.isEmpty()) {
                    row(key = "no-hit") {
                        MochiListRow(
                            title = "没有匹配的功能",
                            subtitle = "换个词试试，比如「广告」「水印」「PK」",
                            leadingStyle = ui.feice.mochi.list.MochiListLeadingStyle.Symbol,
                            leading = { KdIcon("search", size = 18.dp) },
                        )
                    }
                } else {
                    hits.forEach { f ->
                        row(key = f.id) {
                            FeatureToggleRow(
                                f = f,
                                checked = states[f.id] == true,
                                onDetails = { onDetails(f) },
                                onChange = { v -> onSet(f.id, v) },
                            )
                        }
                    }
                }
            }
        } else {
            mochiListSection("overview-quick", header = "快捷操作") {
                row(key = "recommended") {
                    MochiListRow(
                        title = "推荐配置",
                        subtitle = "去广告、内容、省心、外观全开；诊断全关",
                        onClick = onRecommended,
                        leading = { KdTileIcon("sparkles", GroupEaseColor) },
                    )
                }
                row(key = "defaults") {
                    MochiListRow(
                        title = "恢复默认",
                        subtitle = "每一项回到功能自己声明的默认值",
                        onClick = onDefaults,
                        leading = { KdTileIcon("refresh", GroupPkColor) },
                    )
                }
                row(key = "all-off") {
                    MochiListRow(
                        title = "全部关闭",
                        subtitle = "所有开关归零；诊断也会一起关",
                        onClick = onAllOff,
                        destructive = true,
                        leading = { KdTileIcon("close", GroupAdsColor) },
                    )
                }
            }

            mochiListSection("overview-groups", header = "功能分组") {
                Groups.forEach { g ->
                    val items = SettingsCopy.items(g)
                    val on = items.count { states[it.id] == true }
                    val (icon, color) = groupVisual(g)
                    row(key = g.id) {
                        MochiListRow(
                            title = g.label,
                            subtitle = g.blurb,
                            value = "$on/${items.size}",
                            chevron = true,
                            onClick = { onOpenGroup(g) },
                            leading = { KdTileIcon(icon, color) },
                        )
                    }
                }
            }

            mochiListSection("overview-look", header = "外观与关于") {
                row(key = "engine") {
                    MochiListPickerRow(
                        title = "界面引擎",
                        options = UiPrefs.ENGINE_LABELS.toImmutableList(),
                        selectedIndex = UiPrefs.ENGINE_KEYS.indexOf(engine).coerceAtLeast(0),
                        onSelect = { onSetEngine(UiPrefs.ENGINE_KEYS[it]) },
                        leading = { KdTileIcon("palette", GroupDiagColor) },
                    )
                }
                row(key = "bar") {
                    MochiListPickerRow(
                        title = "底栏形态",
                        options = UiPrefs.BAR_LABELS.toImmutableList(),
                        selectedIndex = UiPrefs.BAR_KEYS.indexOf(barStyle).coerceAtLeast(0),
                        onSelect = { onSetBar(UiPrefs.BAR_KEYS[it]) },
                        leading = { KdTileIcon("options", GroupDiagColor) },
                    )
                }
                row(key = "theme") {
                    MochiListPickerRow(
                        title = "外观模式",
                        options = ThemeLabels.toImmutableList(),
                        selectedIndex = ThemeKeys.indexOf(mode).coerceAtLeast(0),
                        onSelect = { onSetTheme(ThemeKeys[it]) },
                        leading = { KdTileIcon("palette", GroupDiagColor) },
                    )
                }
                row(key = "about") {
                    MochiListRow(
                        title = "关于与更新",
                        subtitle = "模块版本、兼容版本与 GitHub Releases",
                        chevron = true,
                        onClick = onOpenAbout,
                        leading = { KdTileIcon("info", GroupDiagColor) },
                    )
                }
            }
        }

        mochiListSection(
            "overview-footer",
            // 版本号从 HostVersion 取，别手写 —— 之前这里停在 7.12.0，改基线时忘了同步。
            footer = "KdKit · 适配快对 ${HostVersion.BASELINE_VERSION_NAME} · 仅在本机修改客户端行为",
        ) { }
    }
}

/* ── 选项 ─────────────────────────────────────────────────────────────── */

@Composable
private fun OptionsPage(
    all: List<BaseFeature>,
    groupIndex: Int,
    onGroupIndex: (Int) -> Unit,
    states: Map<String, Boolean>,
    subtitle: String,
    onSet: (String, Boolean) -> Unit,
    onSetGroup: (Group, Boolean) -> Unit,
    onDetails: (BaseFeature) -> Unit,
) {
    val group = Groups.getOrElse(groupIndex) { Groups.first() }
    val items = remember(group) { SettingsCopy.items(group) }
    val onCount = items.count { states[it.id] == true }

    MochiLazyLargeTitleScaffold(
        title = group.label,
        subtitle = "$onCount / ${items.size} 已开启 · $subtitle",
    ) {
        item(key = "group-chips") {
            // wrap = true：六个分组折成两行全部露出，不横向滚动、不会把「内容与会员」截成「内容…」。
            // contentPadding = 0：标题骨架已经给了 16dp 外边距，这里再加就会和卡片错位。
            MochiChipGroup(wrap = true, contentPadding = PaddingValues(0.dp)) {
                Groups.forEach { g ->
                    MochiChip(
                        label = g.label,
                        selected = g == group,
                        onClick = { onGroupIndex(Groups.indexOf(g)) },
                    )
                }
            }
        }

        if (group == Group.DIAG) {
            mochiListSection("options-diag-note", header = "排障专用") {
                row(key = "diag-warning") {
                    MochiListRow(
                        title = "这些开关会记录数据",
                        subtitle = "请求、签名或页面内容会写进抓取文件。平时保持关闭，排障时再逐项打开。",
                        leading = { KdTileIcon("warning", GroupContentColor) },
                    )
                }
            }
        }

        mochiListSection("options-group", header = group.label, footer = groupFooter(group)) {
            items.forEach { c ->
                val f = FeatureRegistry.byId(c.id) ?: return@forEach
                row(key = c.id) {
                    FeatureToggleRow(
                        f = f,
                        checked = states[f.id] == true,
                        onDetails = { onDetails(f) },
                        onChange = { v -> onSet(f.id, v) },
                    )
                }
            }
            row(key = "group-on") {
                MochiListButton(text = "全开本组", onClick = { onSetGroup(group, true) })
            }
            row(key = "group-off") {
                MochiListButton(text = "全关本组", onClick = { onSetGroup(group, false) }, destructive = true)
            }
        }
    }
}

private fun groupFooter(group: Group): String = when (group) {
    Group.ADS -> "广告位源头与 SDK 拦截更彻底；若影响第三方登录，可单独关闭。"
    Group.DIAG -> "抓取文件与日志只保存在本机；不要把它们上传到公开渠道。"
    else -> "改动即时生效；少数功能需要重启快对。"
}

/* ── 共享行 ───────────────────────────────────────────────────────────── */

@Composable
private fun HealthRow(health: Health?, moduleVersion: String) {
    val pending = health == null
    val ok = health?.ok == true
    val (icon, color) = when {
        pending -> "sync" to GroupPkColor
        ok -> "check" to GroupEaseColor
        else -> "warning" to GroupContentColor
    }
    MochiListRow(
        title = when {
            pending -> "正在检查配置通道…"
            ok -> "配置通道正常"
            else -> "配置通道待检查"
        },
        subtitle = health?.line ?: "读取本机状态文件与 libxposed 配置…",
        leading = { KdTileIcon(icon, color) },
        status = { MochiListStatusChip(text = "v$moduleVersion", containerColor = color) },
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
    val (icon, color) = groupVisual(SettingsCopy.groupOf(f.id))
    val ctx = LocalContext.current

    // 「视频讲解下载」是唯一一个**产出物在别处**的功能：开关一开就静默下到相册，
    // 界面上什么都不显示（2026-12-20 主人反馈"开启之后去哪下载呢没找到任何入口"）。
    // 这一行改成显示实时状态 + 一个「打开相册」入口。
    if (f.id == "video_explain_download") {
        // 为什么不显示"上次下载了多少 MB"：文件是**宿主进程**写进 MediaStore 的
        // （owner = 快对的 uid，权限 `-rwxrwx---`），设置应用是另一个 uid、
        // 也没有存储权限，`File.listFiles()` 和 MediaStore 查询都读不到。
        //
        // 所以这一行只做两件事：说清楚文件去哪找 + 点一下直接打开相册。
        // 真实结果由宿主侧的 Toast 当场告诉用户（`VideoExplainDownload.toast`）。
        MochiListRow(
            title = label,
            subtitle = if (checked) "已开启 · 看完视频自动存到 相册/Movies/KdKit，点这里打开"
            else (copy?.blurb ?: f.summary),
            onClick = { dev.xalor.kdkit.features.host.VideoExplainDownload.openDownloadsFolder(ctx) },
            leading = { KdTileIcon(icon, color) },
            trailing = { MochiSwitch(checked = checked, onCheckedChange = onChange) },
        )
        return
    }

    val blurb = copy?.blurb ?: f.summary
    MochiListRow(
        title = label,
        subtitle = blurb,
        onClick = onDetails,
        leading = { KdTileIcon(icon, color) },
        trailing = {
            MochiSwitch(checked = checked, onCheckedChange = onChange)
        },
    )
}

private fun moduleVersion(ctx: Context): String = runCatching {
    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
}.getOrDefault("?")
