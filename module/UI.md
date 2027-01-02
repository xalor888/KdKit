# KdKit 设置界面重设计（发版前）

> 2026-11-14 · 目标：39 个功能在**一屏内看得懂**，不再需要读技术说明才知道该不该开。
> 参照 [`WeKit`](../../../WeKit) 的设置页范式：**分段卡片（SegmentedColumn）+ 折叠大标题 + 一行一项**。

## 1. 现状的问题（对着当前截图逐条数）

| # | 问题 | 具体表现 |
|---|---|---|
| 1 | **结构不可见** | 39 项做成 39 张独立大卡，一路滚到底；"广告"和"诊断"在视觉上一样重，用户分不清"我该开哪些" |
| 2 | **文案是技术说明** | 副标题写的是实现细节：`钩 dj.e.f()`、`7.7.2 里这个类是 aj.a`、`BK.a.p / n`、`服务端计次` —— 对一个只想关广告的人全是噪音 |
| 3 | **信息密度低** | 每项 ~120dp，一屏只看得到 4 项；判断"我开了几项"要翻到顶 |
| 4 | **热/冷矛盾** | 卡片里写"改开关即时生效"，页底又写"改动后请完全结束并重新打开快对"，两句直接打脸 |
| 5 | **诊断卡抢戏** | "配置通道 / 权限 644 / 原子重写"占掉首屏一整张卡，而它对普通用户零价值 |
| 6 | **没有批量** | 想"只留去广告"要一格一格拨 39 次 |
| 7 | **没有关于页** | 发版后用户问"这模块装了没、走的哪条注入链路"，界面里没有答案 |

## 2. 参照 WeKit 的范式（只借这三件事）

WeKit 的设置页不是"很多卡片"，而是：

1. **一卡一组**：同一类的行合进一张圆角卡，行间用内缩分隔线（`SegmentedColumn` + `BaseItemContainer`）；
2. **折叠大标题**：滚动时标题收起成一行，首屏留给内容；
3. **一行一件事**：左侧标题 + 一行副标题，右侧控件；细节进二级页/展开区，不在列表里堆字。

## 3. 新的信息架构（按"用户想做的事"分组，不按代码分类）

| 组 | 名称 | 项数 | 默认 | 一句话 |
|---|---|---|---|---|
| `ads` | 去广告 | 8 | 展开 | 开屏、横幅、页签、弹窗、信息流、广告位、SDK、推广清单 |
| `content` | 内容与会员 | 13 | 展开 | 会员标识、视频讲解与下载/悬浮窗、会员推广、水印、书籍 |
| `ease` | 省心开关 | 11 | 展开 | 强制更新、首次引导、网址检测、退出守卫、反调试等 |
| `pk` | 答题助手 | 1 | 展开 | 口算 / 诗词 / 成语 / 单词 / 听力 PK 自动作答 |
| `diag` | 诊断与抓取 | 22 | **收起** | 观测数据写文件，排障时才开 |

合计 55 = 8 + 13 + 11 + 1 + 22（2.0.7 同步，与 `FeatureRegistry.all` / `SettingsCopy` 一致；早期 `look` 组已于 1.9 删除）。

`anti_detect` 虽然属于"排障"语义，但**默认开、日常该一直开**，所以归 `ease` 而不是 `diag`：
`recommendedOn` 会把 `diag` 整组关掉，放进去会让「推荐配置」把默认开启的反检测一起关掉。

**首屏**（1080×2400 实测）应能看到：标题 + 状态行 + 搜索 + 「去广告」整组 7 行 + 「内容与会员」组头。

## 4. 每一行长什么样

```
┌───────────────────────────────────────────────┐
│ 开屏广告                              [ 开关 ] │
│ 打开 App 时那张全屏广告，不再出现               │   ← 一行、省略号截断
└───────────────────────────────────────────────┘
   ↓ 点击行（不是点开关）展开
   技术名：RemoveSplashAd · 标识 rm_splash · 即时生效
   （原有技术说明：钩 dj.a 的 j/k/g …）
   [子选项]
```

* **标题**（人话，≤ 8 字）与**副标题**（≤ 22 字，一行）来自新增的 `ui/Copy.kt`；
* 原来那串技术说明**不删**，降级到展开区，标题旁不再出现类名/旧版本名；
* 徽标只在展开区显示"即时生效 / 需重启"，顶部统一说一次，**不再自相矛盾**；
* 关着的项副标题变灰但不消失（用户仍要知道它是什么）。

## 5. 顶部与底部

* 顶部：折叠大标题 `KdKit`，副标题 `已启用 19 / 47 · 快对 7.12.0`；
* 状态行（一行 chips）：`注入 ✓` · `配置通道 ✓` · `宿主 7.10.2`；异常时变红并可点开诊断；
* 搜索框（跨组过滤，命中时自动展开所有组）；
* 组头右侧：`全开 / 全关` 小按钮（只作用于该组）；
* 底部：`推荐配置（去广告 + 内容 + 省心 全开，诊断全关）` · `恢复默认` · `复制诊断信息` · `关于`。

## 6. 验收（可测，不靠"看着还行"）

| 检查 | 判据 |
|---|---|
| 覆盖性 | `Copy.kt` 恰好覆盖 `FeatureRegistry.all` 的 52 个 id（多一个少一个都红）—— 见 `SettingsCopyTest` |
| 文案纪律 | 副标题 ≤ 22 个字符、不含 `钩`/`()`/`aj.a`/`7.7.2`/`RS4` 这类技术词 —— 同一份单测里查 |
| 首屏密度 | 1080×2400 截图里首屏 ≥ 9 行可见（当前 4 行） |
| 不回归 | `module/scripts/verify.sh` 全绿（除既有的 ⑬ 真机验证：设备装的是 7.10.0 而分析基线是 7.10.2） |
| 真机 | 装到 `emulator-5558`，切换一项 → 抓取文件里对应 key 变化；组级"全关"后 52 项全部 false |

## 7. 不改什么（发版纪律）

* **不动** `BaseFeature.id`（持久化 key，改了等于丢用户开关）；
* **不动** 钩子、`FeatureRegistry` 顺序、`README` 功能表（门禁 `check_feature_parity` 校验 id/热/选项三列）；
* 技术说明留在 `BaseFeature.summary`（机器可读、README 对齐），**只新增 UI 层展示映射** ——
  这样"改文案"不会牵动任何钩子门禁。

## 8. 落地（文件与契约）

| 文件 | 作用 | 门禁 |
|---|---|---|
| `ui/SettingsCopy.kt` | 39 条「人话标题 + 一句说明」+ 5 个分组的元数据 + `recommendedOn` | `SettingsCopyTest`（7 条） |
| `ui/MainActivity.kt` | 折叠大标题 + 分段组卡 + 行内开关 + 点击展开详情 + 组级全开/全关 + 全局推荐配置/恢复默认 + 诊断对话框 + 关于 | `② assembleDebug` |
| `ui/OptionEditors.kt` | 未改（子选项仍由功能自己的 `KdOption` 声明） | 原有门禁 |

**没有动**的：`BaseFeature` / `FeatureRegistry` / 任何钩子 / `README` 功能表。
模块版本顺带升到 **1.1.0（code 2）**。

## 9. 实测（2026-11-14，`emulator-5558`，1080×2400）

| 判据 | 结果（observed） |
|---|---|
| 首屏密度 | **7 行功能可见**（重做前 4 行）+ 组头 + 状态行 + 搜索，一屏读完"去广告"整组 |
| 状态行 | `✓ 设置已同步到快对 · 5 条`（重做前是"已发布 5 项 · 权限 644"，要读权限数字） |
| 组结构 | `去广告 6/7` + `全开 / 全关`；`诊断与抓取 10/23` 默认折叠 |
| 展开详情 | `标识 rm_main_banner · 即时生效` + 技术说明（尾部"（改开关即时生效）"已剥掉，不再重复） |
| 开关链路 | 拨 `rm_popup` → `shared_prefs/kdkit.xml` 写入 `rm_popup=false` → 发布文件 `flags=5→6`、`mode=644` ✅ |
| 单测 | `SettingsCopyTest` **7/7**；Kotlin 合计 **172** 条 |
| 截图 | 前：`work/ui_before_flat.png` · 后：`work/ui_after_top.png`（首屏）、`work/ui_after_group.png`（滚动）、`work/ui_after_detail.png`（展开） |

## 10. 发版清单（界面侧）

1. `versionCode 2 / versionName 1.1.0` —— 已改。
2. 设置页首屏不再出现任何类名、旧版本号、权限数字（`SettingsCopyTest` 拦回归）。
3. 「关于」里给出模块版本、适配基线（7.10.2 / 1860）、兼容版本、注入方式 —— 用户能自助判断"装没装上"。
4. 诊断信息仍可一键复制（设置页 → 诊断 → 复制；或 `kit/scripts/module_report.py`）。

## 11. 会员推广清理与 MD3 皮肤（v1.2 新增）

这两件事都是"**用户看得见**"的需求，但它们跨了三个层 —— 这也是它们应该各自有开关的原因。

### 11.1 `rm_vip_promo`：关掉"劝你开会员"

| 层 | 拦在哪 | 证据 |
|---|---|---|
| 底部支付弹窗 | `MainBottomPayDialog.Q/P` 短路 + `DialogFragment.show` 按类型兜底 | 静态：`MainBottomPayDialog.smali` |
| 服务端弹窗 | `hh.y.F()`（`winVIPBottom` 分支 → VIP 购买页） | **真机**：日志 `VipPromo: blocked winVIPBottom` |
| 「我的」页会员卡（**原生**） | `MineMembershipCardsView.bindView` 之后整块 `GONE` | **真机**：截图 `work/ui_mine_nopromo.png`（VIP 卡 + ¥1.9 特惠整块消失） |
| 页面内开通入口（H5） | 注入 JS：短文本 + 含「立即开通 / 限时特惠 / 首月 / 续费」→ 隐藏最近的容器 | 可关（`rm_vip_promo_h5`）；不做请求拦截 |

**为什么"我的"页要单独一条钩子**：它不是 WebView，JS 碰不到 —— 一开始只做 H5 时，
真机截图里那张 VIP 卡原样躺着。**"整页去推广"必须原生与 H5 两条路都做。**

### 11.2 `md3_skin`：Material 3 简约皮肤

| 层 | 做什么 | 边界 |
|---|---|---|
| H5 | 注入 CSS：中性背景 `#F6F4F9`、卡片 16 圆角 + 极淡投影、按钮胶囊化、统一字体；`full` 档额外把「面积 > 120000 px² 且高饱和」的色块中性化 | 页面首帧仍是原样式，约 0.3s 后切换 |
| 原生窗口 | `Activity.onCreate` 后设状态栏/导航栏/窗口底色 | 部分页面会自己再改一次（如沉浸式页） |
| 原生控件 | `View.setBackground` 后，若**面积大 + 高饱和**则换成中性色（取色只认 ColorDrawable / BitmapDrawable / GradientDrawable） | 按钮、图标、角标在面积阈值以下，不会被误伤；取不到颜色的图片背景不动 |

**实测（`emulator-5558`，1080×2400）**：首页那块品牌黄大色块 → 中性底色，图标与文字保留
（`work/ui_md3_home.png`）；抓取里 `MD3 window themed` / `MD3 native bg neutralised` 各命中多次。

**做不到的部分（诚实边界）**：完整的"MD3 重绘"（控件形状、间距、字体层级）需要改布局或做
RRO 资源覆盖，风险是崩溃面 —— 本模块只做**看感四件套**（颜色/圆角/阴影/字体），
所以叫"简约皮肤"而不是"重做 UI"。

### 11.3 发版前的取舍

* `rm_vip_promo` **默认开**（纯推广，无副作用；不碰会员判定）；
* `md3_skin` **默认开**，但 `md3_level=light` 可回到"只改圆角阴影"的保守档；
* 两个功能都是热开关 —— 关掉立刻回到原样，不需要重装。

## 12. 深色模式 · 液态玻璃 · 预见性返回（v1.3）

参照对象：`~/Documents/proxyui`（用 Glasmio 做真·背景采样模糊的那套 iOS 风玻璃）与 WeKit 的
`ui/content/liquid` + `ui/animation/predictiveback`。

### 12.1 设置模块（KdKit 设置页）—— 三件全做了

| 件 | 实现 | 判据 |
|---|---|---|
| 深色模式 | 三档 `跟随系统 / 浅色 / 深色`（`UiPrefs`，顶栏月亮按钮循环切换）；配色走 `GlassColors` 双板（light/dark） | 截图 `work/ui_glass_light.png`（浅）/ `work/ui_glass_dark.png`（深） |
| 液态玻璃 | 背景是**自绘 mesh 渐变**（两层纵向渐变 + 两块柔光斑）+ 卡片半透明填充 + 1dp 高光描边 + 柔和外阴影（`ui/Glass.kt`） | 同上；关掉玻璃开关 → 卡片退回不透明，布局不变 |
| 预见性返回 | `Manifest` 开 `enableOnBackInvokedCallback` + `PredictiveBackHandler`，跟手缩放 0.94 / 淡出 0.82，松手 finish | API 33 以下自动退回系统默认返回 |

**为什么没用 Glasmio**：proxyui 的玻璃依赖 `io.github.neoruaa.glasmio:0.1.2`（minSdk 33、compileSdk 37、
真·backdrop 采样 + 逐帧重模糊）。设置模块 minSdk 26、且是 Xposed 模块（依赖越少越好），
所以走"**自绘柔和背景 + 半透明卡片**"的等价做法：视觉上是同一个透光效果，
代价是**透不出桌面壁纸**（设置页本来就是全屏不透明场景，这个代价可以接受）。

### 12.2 快对 App

| 件 | 做到了 | 边界（实测踩过） |
|---|---|---|
| 液态玻璃（H5） | 卡片半透明 + `backdrop-filter: blur(16px) saturate(1.25)` + 高光描边，浅色/深色两套填充色 | WebView 不支持 blur 时退化成半透明（仍然好看）；截图 `work/ui_glass_light_home.png` |
| 深色（原生） | 状态栏 / 导航栏 / 窗口底色按 `md3_theme` 切深色，状态栏图标跟着变白 | **只到窗口级**；原生控件（列表、按钮）仍是 App 自己的浅色 |
| 深色（H5） | **不做**（深色下 `md3_skin` 不注入页面） | 见下 |
| 预见性返回 | **做不到** | 宿主 App 的转场是它自己的 `OnBackInvokedCallback` + 预测性返回动画；模块只能改"它加载了哪个页面"，改不了它怎么动画 |

**H5 深色为什么收敛成"不做"**（两次尝试都坏，记录在这）：

1. **逐块改色**（大亮块压深 + 近黑文字提亮）：页面白底可能来自父层、`background-image` 或伪元素，
   逐块只能改到"自己带 `backgroundColor` 的那一层" ⇒ 真机上是**白卡 + 白字**，读不出来
   （`work/ui_md3_dark_home3/4/5.png` 三次现场）。
2. **整页反色**（`filter: invert(1) hue-rotate(180deg)` + 媒体再反色）：卡片与文字对了，
   但**页面底色不跟**（html/body 的背景是否参与 filter 在 WebView 里不稳定），
   4 次尝试后仍是浅底 + 深卡（`work/ui_md3_dark_home6/7/8.png`）。

⇒ 与其交付一个"看起来深了但读不清"的皮肤，不如只做原生窗口。等快对的 H5 自己支持
`prefers-color-scheme`（或做 Dark Reader 级别的引擎）再回来接这一层。

### 12.3 发版取舍

* 设置模块：三件默认开；顶栏两个按钮（主题 / 玻璃）即时切换，不重启。
* 宿主：`md3_skin` 的玻璃与浅色归一默认开；深色跟随系统但**只影响窗口配色**；
  `md3_theme` 可强制 light/dark。

## 13. 稳定化与 Miuix 化（v1.4）

一轮真机反馈引发的返工：**界面再好看，白屏和 ANR 都是致命的**。这一版先修稳定性，再换视觉。

### 13.1 三个真问题（都有现场证据）

| 问题 | 根因 | 修法 |
|---|---|---|
| **拍题答疑 / 口算 PK 白屏** | `md3_skin` 的 H5 注入（背景覆盖 + `backdrop-filter`）在"容器内再渲染"的页面上会让内层不可见 | ① H5 注入默认**关**（`md3_h5`），只有主动开启才注入；② 注入后 1.2s / 3s 各做一次**白屏自愈**：检测不到文字与图片就把自己的 style 与标记全部撤掉（`REVERT_IF_BLANK_JS`） |
| **快对 ANR（"快对AI isn't responding"）** | 旧 `XSharedPreferences` 通道的配置读取在**调用方线程**上 `reload()`，而调用方常是主线程（Activity.onCreate / View 背景钩子）—— 主线程停在 `startLoadFromDisk` | 当时先把磁盘刷新挪到后台 `HandlerThread("kdkit-prefs")` 并按 mtime 节流；迁移到 libxposed 102 后整条发布文件路径已删除，读侧只剩 `getRemotePreferences` 的内存 map（见 `docs/lsposed-submission.md` §4） |
| **原生背景中性化拖慢页面** | 每个 `View.setBackground` 都 `post` 一个主线程任务 | 默认关（`md3_native_bg`）+ 每个 View 只排队一次 + 单进程 200 次预算 |

`kit/scripts/smoke_pages.py` 把这三件事变成可一键回归的命令：启动 → 首页 / 拍题答疑 / AI 写作 / 我的 / 设置页，逐页数文本节点，低于阈值判红；遇到系统弹窗（崩溃 / 权限）自动点掉再判。

### 13.2 视觉：MIUIX 原生组件（v1.6 起不再自绘玻璃）

- 组件库：`miuix-ui:0.9.3` + `miuix-preference:0.9.3`（新代拆分模块，`SwitchPreference` / `ArrowPreference` /
  `SmallTitle` / `TopAppBar` / `Scaffold` / `NavigationBar`）。代价是整栈上抬：Kotlin **2.3.21**、
  compileSdk **37**、Compose 走 **CMP 1.11.1**（不再用 androidx BOM，避免两套 runtime）。
  AGP 8.13 对 compileSdk 37 只告警，已在 `gradle.properties` 显式压掉。
- 行：`SwitchPreference`（HyperOS 开关与行排版），不再画分隔线。
- 材质：**全部用官方组件默认色**。页面容器 `MiuixTheme.colorScheme.surface`，卡片 `surfaceContainer`，
  顶栏同为 `surface`。不要再用 `background`（纯白）做整页底色 —— 白卡叠白底会把分组糊成一片，
  并和顶栏之间留一条色差断层。
- 底栏：官方 `FloatingNavigationBar` 形态的悬浮胶囊，两个入口（概览 / 选项）。
- 返回键：`KdIcons.Back` 复刻 `miuix-icons 0.9.4` 的 `Back.Regular` 字形，避免为 0.9.4 升整条依赖链。

### 13.3 取舍

- 0.9.4 仍被 AGP 9.1 门槛挡住（`checkDebugAarMetadata` 实测），因此停在 **0.9.3**（PoC 里 0.9.3 + Kotlin 2.3.21 +
  CMP 1.11.1 + compileSdk 37 实测 `BUILD SUCCESSFUL`）。
- `miuix-blur` / `miuix-glass` 未在 Maven 发布（或 minSdk 33），所以玻璃仍是自绘 —— 但这次是**真模糊**（`RenderEffect`），不是纯半透明。


## 14. 黑屏与 miuix 落地（v1.4.3）

### 14.1 「打开就黑屏」的机制（真机反馈后定位）

两个原因叠在一起，恰好都在**新系统**上暴露：

1. `Surface(color = Color.Transparent)` + 自绘背景 `Canvas`：只要背景那一层没画出来
   （新系统渲染后端差异 / `RenderEffect` 不可用），整页就是纯黑 —— 因为窗口本身没有底色。
2. 玻璃卡里的 `BlurEffect`（`RenderEffect`）是唯一"平台差异大"的绘制特性。

修法：

* 根节点先铺**不透明**底色（`Scaffold containerColor` 与 `Surface color` 都给了实色），
  任何绘制失败都退化成"纯色页面"而不是黑屏；
* **移除 `BlurEffect`**，玻璃改用"晕染渐变 + 高光边"表达（视觉差异小，稳定性差异大）。

### 14.2 真正的 miuix（不是只换开关）

换的是**整套骨架**，不是只把 `Switch` 换成 `SwitchPreference`：

| 位置 | 组件 |
|---|---|
| 页面骨架 | `top.yukonga.miuix.kmp.basic.Scaffold` |
| 列表行 | `top.yukonga.miuix.kmp.preference.SwitchPreference` |
| 分组卡 | `top.yukonga.miuix.kmp.basic.Card`（`cornerRadius = 22.dp`，与 HyperOS 一致） |
| 主题/色板 | `top.yukonga.miuix.kmp.theme.MiuixTheme` + `lightColorScheme/darkColorScheme` |

`TopAppBar` 试过但**没有采用**：无 `scrollBehavior` 时它只渲染 subtitle，大标题整块不显示
（实测截图 `work/mx_light2.png`），所以大标题改为列表首项 + 右上三个操作按钮，更可靠。

### 14.3 深色模式

三档（跟随系统 / 浅色 / 深色）由 `UiPrefs` 持久化，`MiuixTheme` 随之切 `darkColorScheme`。
实测：`主题：跟随系统` + 系统 `cmd uimode night no` → 浅色（`work/mx_light_true.png`）；
`主题：深色` → 深色（`work/mx_final_light.png`）。


## 15. 液态玻璃（H5 层）做到哪一步（v1.6）

| 手段 | 说明 |
|---|---|
| `backdrop-filter: blur(18px) saturate(160%) brightness(1.04)` | 只施加在"被判定为玻璃卡"的块上（面积 ≥2 万 px²、亮度 >232），不是全页 |
| 三层渐变填充 | `冷白 → 冷蓝 → 暖白`（深色为 `深灰蓝 → 深蓝 → 紫灰`）——**玻璃必须自带颜色层次**，纯白半透明叠纯白页面等于没做 |
| 双层高光边 | 顶部 1.5px 白 0.92 + 底部 1px 白 0.45（深色反过来），模拟玻璃厚度 |
| 柔和外阴影 | `0 12px 32px rgba(31,36,58,.14)` |
| 20px 圆角 | 与 miuix/HyperOS 的卡圆角对齐 |

**做不到的部分（诚实边界）**：给页面 `body` 铺的柔和彩色光斑**看不见** —— 因为页面根容器
（`#app` / `page`）是不透明白色，盖住了 body 的背景层。要让光斑透出来，就得把根容器改成半透明，
而那正是 2026-11-14 白屏事故的现场。所以现在的"液态"来自**卡片自身的折射渐变 + 高光边**，
不是"隔着玻璃看到背景色散"。要后者，只能等页面自己做，或整页换成原生实现。

**白屏回归**：`smoke_pages.py` 五页全绿（首页 / 拍题答疑 / AI 写作 / 我的 / 设置页）。


### 15.1 液态玻璃的性能红线（v1.7）

第一版把 `backdrop-filter` 加到了 120 块上，真机出现 **"快对AI isn't responding"**：
主线程在 `nativePollOnce`（idle），但 `stm` 高达 688ms —— 渲染线程被大面积模糊压垮，不是死锁。

修法：**真模糊只给最大的 6 块**（面积 >120000 px²），其余块只有渐变填充 + 高光边 + 阴影。
扫描上限从 260 降到 120，定时从 3 次降到 2 次。改完五页 smoke 全绿、无 ANR。

## 16. v1.5（2026-11-23）：5 个真分页 + 液态玻璃 + 7.11.0

> **已被 §17 取代（v1.6 / 2026-11-29）**：现在是 **2 页（概览 / 选项）+ MIUIX 悬浮胶囊底栏 +
> 顶部 6 分组 TabRow**，液态玻璃与 `LiquidBottomTabs` 全部移除。本节保留为历史记录。

### 16.1 为什么要再重写

v1.3/v1.4 的 4 个底栏入口其实是“滚动到某个分组”的快捷方式：点「去广告」仍然在同一个长列表里，
只是 `animateScrollToItem` 跳过去。功能一多，用户仍然要在一屏里理解 47 项。v1.5 把它改成
**5 个真正的页面**：

| tab | 页面 |
|---|---|
| 概览 | 健康卡 + 搜索 + 推荐配置 / 恢复默认 / 全部关闭 + 6 个分组进度 |
| 去广告 | 7 项广告开关 |
| 内容 | 内容与会员(5) + 省心开关(5) + 答题助手(1) |
| 外观 | 跟随系统 / 浅色 / 深色；MD3 皮肤；关于与更新 |
| 诊断 | 22 项观测/抓取 + 风险提示 |

点行不再直接翻转开关，而是打开**详情对话框**：技术说明、`id`、热/冷、以及功能自己声明的
`KdOption` 子选项（`OptionsSection`）。开关本身仍然即时写 `KdConfig`，所以“看说明”和“改行为”
是两个明确动作，不会误触。

### 16.2 两个参考各借了什么

| 参考 | 借的 | 没借的 / 为什么 |
|---|---|---|
| [`Expo-Liquid-Glass-Tabs-Android`](../reference/Expo-Liquid-Glass-Tabs-Android) | tab lens 的**交互模型**：点按先鼓一下再滑到目标；拖动跟手、按 tab 吸附；选中色随 lens 流动 | 它是 React Native 原生 View + AGSL shader，不能直接塞进 Compose；本仓库继续用已有的 `LiquidNavigation`（Kyant 派生）的弹簧/拖拽/按压高光 |
| [`Glasmio`](../reference/Glasmio) | 分组卡的**信息层级**：大标题、组头、组内分隔线、玻璃卡的薄边；材质用“半透明填充 + 高光边 + 底色层次”表达厚度 | 不引入 `glasmio-glass` 依赖：minSdk 33 / compileSdk 37 与本模块 minSdk 26 冲突；且它的 RuntimeShader/RenderEffect 在小米 libhwui 上会 SIGSEGV（`MiBackgroundBlurBlend::postUpdateInfo`，见 §12/`LiquidGlassMaterial.kt`） |

### 16.3 材质：看起来是玻璃，渲染路径仍是纯色

- 背景：深/浅两套纯色底 + **3 个低透明度 drawCircle**（不是 Brush 渐变）；
- 卡片：`Color(0xE6FFFFFF)` / `Color(0xE61C1C22)` + 1dp 半透明描边 + 24dp 圆角；
- 底栏：`F2F3F2F7` / `F21A1A20` + 1dp 深描边；选中指示器是白色/深色的实色 capsule；
- **没有** `RenderEffect`、`Modifier.shadow`、`backdrop-filter`、`Brush` 渐变、`graphicsLayer` 缩放整页。

这不是“偷懒不做真模糊”，而是真机 tombstone 后的可复现取舍：在 `Redmi M332BF / HyperOS` 上，
带 `RenderEffect` 的 RenderNode 会在 `MiBackgroundBlurBlend::postUpdateInfo` 崩；
`Modifier.shadow` 也会走同一个合成节点。纯色层能保留玻璃的“厚度/边缘/透光”，代价是透不出桌面壁纸。

### 16.4 验收

| 项 | 结果 |
|---|---|
| 编译 | `./gradlew assembleRelease` 通过（1.5.1 / 14） |
| 5 tab | 概览 / 去广告 / 内容 / 外观 / 诊断均可切换，内容不串页 |
| 详情 | 点行打开对话框；`skip_update` 的 `update_force_neutralise` 子选项可见可切 |
| 浅色 / 深色 | 均可读；深色底栏是深色 capsule，选中 tab 仍是蓝字 |
| 真机 | `emulator-5558` 1080×2400，截图见 `work/ui_v5/` |
| 宿主 | 7.11.0 / 1870 与 6.21.11 / 1865 均 `HookCore ready (47 features)` |

### 16.5 已知边界

- 底栏是半透明的，长列表滚到中间时能隐约看到后面一行；这是“浮层玻璃”的预期，但也意味着
  最底部一行在滚到末尾前会被压住。页面已留 140dp bottom padding，滚到底不会丢内容。
- 详情对话框用 Material3 `AlertDialog`，在深色主题下是系统对话框底色，不是自绘玻璃；
  这是为了可读性和无障碍，不强行给对话框套半透明。
- 还没有做 tab 之间的共享元素/预测性返回动画；当前只做 220ms 交叉淡入，避免为动画建额外图层。


### 16.6 1.5.1：性能/UI 修补（2026-11-23 08:24）

在 1.5.0 的五页液态玻璃上继续做了一轮**实测驱动**的修补：

- 底栏下面加同色实色 capsule 背板，避免正文（退出守卫/模块入口）透过玻璃和 dock 叠字；
- 浅色选中 tab 用 `#1456C8`（白底 ≈6:1），深色用 `#9EC1FF`；
- 底栏标签固定 10dp 物理字号，系统字体 1.5 不再把 64dp 底栏撑爆；
- 页面内容/底栏 `widthIn(max = 720.dp)` 居中，平板/横屏不再拉满 914dp；
- 启动：发布器推迟到首帧后、`channelHealth`/`moduleVersion` 走 `produceState + Dispatchers.IO`、去掉 tab 交叉淡入、底栏去掉 alpha=0 的重复内容层。

**性能结论的诚实边界**：test1 AVD 上 baseline 10 次冷启动中位 1303.5ms，1.5.1 第二次采样 1329.5ms，差异在噪声内；滚动 50th 从 300ms 到 150ms 只能算同机趋势，jank 仍 ~98%。详见 `work/perfect/PERF-UI-REPORT.md`。**不能对外说“冷启动变快了”**。

截图更新到 `work/ui_v6/`：浅/深色五页、字体 1.3/1.5、720×1600 窄屏、详情/子选项、滚到底。横屏 `final-overview-landscape.png` 仍有 dock 压首屏搜索框的 P2。

## 17. v1.6（2026-11-29）：回到 MIUIX 原生，2 页 + 悬浮胶囊底栏

v1.5 的 5 页 + 液态玻璃被否掉：材质不是 MIUIX 的，五页颜色还不一致。这一版按
[`HyperCeiler`](../reference/HyperCeiler) / [`FuseHide`](../reference/FuseHide) 的
HyperOS 设置页结构重做，组件全部来自 [`miuix`](../reference/miuix)。

### 17.1 结构

| 位置 | 内容 |
|---|---|
| 悬浮底栏 | **2 个入口**：概览 / 选项（官方 `FloatingNavigationBar` 胶囊形态） |
| 概览 | 配置通道卡 → 搜索 → 快捷操作（推荐配置 / 恢复默认 / 全部关闭）→ 6 个分组入口 → 外观 → 关于 |
| 选项 | 顶部 6 分组 `TabRow`（广告 / 内容 / 省心 / 答题 / 外观 / 诊断）+ 该组全部开关 |

分组项数：`7 / 11 / 11 / 1 / 2 / 22`（合计 54）。诊断组仍默认收起语义，只是换成了 TabRow 的一个页签。

### 17.2 颜色一致性（这版的主要 bug 来源）

- 页面容器统一 `MiuixTheme.colorScheme.surface`；**不要**用 `background`。
  `background` 是纯白，而 MIUIX 的 `Scaffold` 默认是 `surface`（浅 `#F7F7F7` / 深 `#000`），
  卡片是 `surfaceContainer`（浅白 / 深 `#242424`）。用 `background` 会让白卡叠白底、分组糊成一片，
  并在顶栏与正文之间留一条色差断层 —— 就是"每个页面颜色都不一样"的直接原因。
- 顶栏、正文、底栏同一 `surface`；只有卡片和胶囊底栏提亮一层。

### 17.3 搜索栏对齐

对齐基线是**卡片标题**，不是胶囊左边缘：卡片 16dp 内边距 + 30dp 图标位 + 8dp 间隔 ⇒ 正文从 54dp 起。
放大镜 22dp、左 16dp（与卡片图标同线）、右 16dp 补齐到 54dp，占位文字才和「推荐配置」「去广告」
落在同一条竖线上。官方 `SearchBar` 的 16/8 是配 24dp 图标的，正文落在 48dp，仍差 6dp。

实测（`work/align2.png`，1080×2424）：占位文字左缘 176px，卡片标题 175px。

### 17.4 反检测默认开

`anti_detect` 的 `defaultOn` 一直是 `true`，但它原来归在 `diag`，而 `recommendedOn` 只收非诊断组 ⇒
点一次「推荐配置」就把它关掉（设备上实测确实变成了 `false`）。现在归入 `ease`，并补了 NIO
（`Files.exists/isDirectory/isRegularFile/isSymbolicLink/readAllLines/lines`）与栈帧
（`Thread.getStackTrace/getAllStackTraces`）过滤。

实测（`emulator-5558`，7.11.2）：`AntiDetect installed (46 direct hooks + 1 bridge)`；
`selfcheck[t+6s]` 与 `[t+25s]` 均为 `seesModule=false seesFramework=false /data/adb=false
exec(su).exit=1 forName(XposedBridge)=false`。


## 18. v1.7（2026-11-29）：Mochi 重做，Backdrop 只当玻璃引擎

v1.6 的 MIUIX 版仍然被否：形态是 HyperOS 的，但控件观感、动效和玻璃都是"仿"出来的，
不是一套东西。这一版整体换成 [`Mochi-Compose`](../reference/Mochi-Compose)，
玻璃交给它传递依赖的 [`Backdrop`](../reference/AndroidLiquidGlass)。

### 18.1 方案取舍：为什么 Mochi 主力、Backdrop 补位

两个库不是同一层的东西，所以不是"二选一"，而是"谁持有主题"：

| | `Kyant0/AndroidLiquidGlass`（`io.github.kyant0:backdrop`） | `feice11/Mochi-Compose`（`io.github.feice11:mochi-compose`） |
|---|---|---|
| 层级 | 底层**材质**：把内容画进 backdrop，再叠折射/模糊/边光层 | **高层组件库**：列表、卡片、开关、chip、对话框、大标题骨架、悬浮标签栏 |
| 平台 | Compose Multiplatform | Android（Jetpack Compose） |
| 与 material3 | 无关 | **不依赖**，自带颜色/排版/字体 |
| 直接能用的东西 | `drawBackdrop` / `Modifier.backdrop` 一类原语 | 40+ 个成品组件 |

结论：**Mochi 是主力，Backdrop 是被它内部调用的玻璃实现**（`MochiGlass`），
`module/app/build.gradle.kts` 里不再直接声明 `backdrop` / `shapes`。

不选"Backdrop 自写底栏 + Mochi 做其余"的原因：
1. 两者都要接管主题（Mochi 的 `MochiTheme` 会写窗口系统栏、提供 `MochiMaterials`），
   两套主题并存必然出现"一半玻璃一半塑料"；
2. Backdrop 只给材质，悬浮底栏要自己写选中动效、折叠、内容让位（`LocalMochiBottomBarInset`），
   而 `MochiTabScaffold` 已经把这些做完并且是同一套材质；
3. 依赖上 Mochi 0.3.0 传递依赖 `backdrop:1.0.6`，直接再声明 2.0.1 会被 Gradle 抬版本，
   可能出现 Mochi 未验证过的 API 差异 —— 属于"不要硬塞"的情况。

代价：**放弃跨平台**（Mochi 是 Android-only）。本模块本来就只在 Android 上跑（LSPosed），
不构成实际损失。

### 18.2 结构

| 位置 | 内容 |
|---|---|
| 主题 | `ui/theme/KdTheme.kt` 全应用唯一一次 `MochiTheme`：品牌种子色 `#2B6A5A` → `lightColorScheme/darkColorScheme`，`animateMochiColorScheme` 420ms 过渡；玻璃开关决定 `mochiGlassMaterials()` 还是纯色 `MochiMaterials()` |
| 悬浮底栏 | `MochiTabScaffold` + `MochiTabItem`（概览 / 选项）；选中态是实心图标 + 玻璃选中块，滚动时收起 |
| 概览 | `MochiLazyLargeTitleScaffold`：大标题 → 状态卡 → 搜索 → 快捷操作 → 6 个分组入口 → 外观与关于 |
| 选项 | 同上骨架 + `MochiChipGroup(wrap = true)` 六分组折行 chips + 该组全部开关 + 全开/全关 |
| 详情 | `MochiDialog` + `OptionsSection`（布尔 switch / 字符串输入） |
| 引导 | 4 步、横向弹簧转场 + `MochiPageControl`、首屏直接摊开六组「能做什么」 |
| 关于 | `MochiLazyLargeTitleScaffold` + `MochiBackButton`，更新状态机原样保留 |

### 18.3 图标：自绘，不用图标库

Mochi 自带的 `mochi-icons` 是 Ionicons 线性图；在 28dp 色块里缩到 17dp 时笔画太细，
`color-palette` / `bug` 这种多细节图形糊成一团灰点，`home` 的实心版本在小尺寸下
轮廓还会被认成「辛」字。

`ui/KdIcons.kt` 里是一套自绘图标：24×24 网格、2px 圆头描边、每个图形 2–4 条笔画，
外加 `KdPaths.filled` 给底栏选中态用的实心版本（用 `PathFillType.EvenOdd` 挖洞）。
配套一个够用的 SVG path 解析器（`M/L/H/V/C/S/Q/T/A/Z` + 相对形式，圆弧按标准
endpoint → center 换算成三次贝塞尔），所以加图标只需要往 map 里写一行 path data。

`mochi-icons` 因此从依赖里移除。

### 18.4 这版修掉的 UI bug

- `HealthRow` 用了不存在的图标名 `checkmark-circle`，会退化成空心圆 → 改成 `check`；
- 详情弹窗里「恢复默认」被 `MochiButton` 的横向内边距挤掉一个字（只剩「恢复默」）→
  两个按钮各占一半宽度 + 两字文案「重置」；
- 引导首屏只有一张卡、中间空一大块 → 补「能做什么」六组卡片；
- 引导「使用说明」页的组头和页标题重复 → 组头改「四条约定」。

### 18.5 清理

- 删 `ui/MiuixSettings.kt`、`ui/LegacyAbout.kt`、`ui/liquidglass/*`（6 个文件）；
- 从依赖移除 `material3`、`material-icons-extended`、`miuix-ui`、`miuix-preference`、
  `backdrop`、`shapes`、`mochi-icons`；
- `AndroidManifest.xml` 删掉 glasmio 的 `tools:overrideLibrary`（那个依赖早就不在了）；
- `UiPrefs` 删掉 glasmio 时代的 `glassState/markGlassPending/confirmGlass/glassBroken`
  （"先试后定"的自愈机制是给会 SIGSEGV 的 RuntimeEffect 用的，Mochi 的玻璃不需要）。

### 18.6 实测

`emulator-5554`（1080×2340，Android 16）：浅色 / 深色、概览 / 选项 / 详情 / 关于 / 四步引导全部走查；
`assembleDebug` 通过，`testDebugUnitTest` 177 项 0 失败。
截图见 `docs/screenshots/`：`after-overview-light.png`、`after-overview-bottom.png`、
`after-options-light.png`、`after-detail-dialog.png`、`after-detail-editor.png`、
`after-about-light.png`、`after-overview-dark.png`、`after-oobe-welcome.png`。
