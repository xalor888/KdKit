# KdKit

给 **快对 AI**（`com.kuaiduizuoye.scan`）用的 LSPosed / Vector 模块。

它做三件事：把广告清干净、把会员推销藏起来、把几个天天卡人的提示跳过。
设置界面用 Mochi-Compose 搭，玻璃材质由它内部调用的 Kyant Backdrop 渲染。

[![Release](https://img.shields.io/github/v/release/xalor888/KdKit?sort=semver)](https://github.com/xalor888/KdKit/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3ddc84?logo=android&logoColor=white)](#兼容性)

> 这个仓库是源码。**下载和更新都在官方模块仓库**：
> [xalor888/KdKit](https://github.com/xalor888/KdKit/releases)，
> 也可以在 LSPosed / Vector 的模块列表里直接搜 `KdKit`。

| 概览 | 选项 |
|---|---|
| ![概览浅色](docs/screenshots/after-overview-light.png) | ![选项浅色](docs/screenshots/after-options-light.png) |

| 概览（深色） | 滚到底（底栏让位） |
|---|---|
| ![概览深色](docs/screenshots/after-overview-dark.png) | ![底栏让位](docs/screenshots/after-overview-bottom.png) |

装上之后快对首页长这样（开屏、横幅、页签、信息流广告都没了）：

![快对首页](docs/screenshots/host-home.png)

## 它能做什么

共 **55 个功能**，分成 5 组。**51 个热开关** —— 拨完 1~2 秒生效，绝大多数不用重开快对。

| 组 | 项数 | 解决的问题 |
|---|---|---|
| 去广告 | 8 | 开屏、主页横幅、页签、弹窗、信息流、广告位配置、第三方广告 SDK、推广清理清单 |
| 内容与会员 | 13 | 会员标识、视频讲解与下载、禁用视频悬浮窗、会员推广、去水印、大图水印、服务端弹窗、书籍下载/高清/缩放 |
| 省心开关 | 11 | 强制更新、首次引导、网址安全检测、退出守卫、模块入口、推送死锁、反调试、截屏、家长验证输入、设置推送 |
| 答题助手 | 1 | 口算 / 诗词 / 成语 / 单词 / 听力 PK 自动作答 |
| 诊断与抓取 | 22 | 排障用：签名、桥、路由、网络、家长模式等观测，默认全关 |

### 几个常被问到的

**去广告是真的不请求了，不是盖一层遮罩。** 拦截点在快对自己的广告位读取和开屏控制器上，
广告 SDK 拿不到展示机会；`广告 SDK` 那项再往前一步，直接不让第三方 SDK 启动。
如果某些第三方登录（微信 / QQ）受影响，单独把 `广告 SDK` 关掉即可，其余六项照常。

**会员标识只改客户端显示。** 服务端鉴权、额度、付费状态一律不动 —— 它不会让你真的变成会员，
只是不再处处提示你开会员。想彻底清净就开 `会员推广`，它会把底部支付弹窗、"我的"页那张 VIP 大卡、
页面里的"立即开通"入口都收掉。

**`网址安全检测` 默认是开的（意思是"跳过检测"开着）。** 快对会把一些正常网页判成风险页
并换成空白页（典型是 PK 对局页），这一项让那个判定不再劫持页面。它不做任何网络拦截，
只让页面正常加载。想恢复宿主原行为就把它关掉。

**反调试绕过默认开启，且点"推荐配置"不会把它关掉。** 快对内置了快手 Weapon / 穿山甲等风控 SDK，
会检查 root、Xposed、模拟器、调试器。模块在框架层把这些检查的答案改干净，
同时保证不改宿主自己的正常文件读取与进程调用（只对风控 SDK 的调用栈生效）。

**深色只到窗口级。** 快对的 H5 页面自己没有深色主题，强行反色会变成"白卡白字"，
所以深色只改状态栏、导航栏和窗口底色，页面内容保持原样。这是有意为之，不是没做完。

## 安装

### 前置条件

- 手机已 root，装了 **Magisk / KernelSU** 之类
- 装了 **LSPosed** 或 **Vector**（本模块是现代 libxposed 模块，需要框架 API ≥ 102）
- Android 8.0 及以上
- 快对已安装（版本见下面的兼容表）

### 方式一：自建仓库（推荐）

在 LSPosed / Vector 的「模块仓库」里添加：

```
https://xalor888.github.io/KdKit/repo.json
```

添加后就能在框架里看到版本和更新。这条索引由本仓库的 CI 直接发布，
不经过 `Xposed-Modules-Repo`，发版节奏自己控制。

### 方式二：官方索引（同步有延迟）

LSPosed 官方索引也收录了：

<https://modules.lsposed.org/module/io.github.xalor888.kdkit>

但那边由第三方机器人转发，新版本可能要等几小时到一天。**不要以它为准**，
模块内的「检查更新」查的是 `xalor888/KdKit` 自己的 Releases。

### 方式三：手动装 APK

1. 到 [Releases](https://github.com/xalor888/KdKit/releases) 下载 `KdKit-*.apk` 安装；
2. 打开 LSPosed / Vector，在模块列表里**启用 KdKit**；
3. 作用域勾选 **快对**（`com.kuaiduizuoye.scan`）；
4. 强制停止快对，再重新打开。

首次打开 KdKit 会有一个简短引导，跟着点完即可。之后想改配置：
概览页 → `推荐配置`（一次性开好去广告、内容、省心、外观，诊断保持关闭）。

> 从 `dev.xalor.kdkit`（1.5.1 及更早）升级的话，包名已经改成 `io.github.xalor888.kdkit`
> （官方仓库要求），会作为新应用安装。**先卸载旧版**，再装新版，开关需要重设一次。

## 兼容性

| 快对版本 | versionCode | 状态 |
|---|---|---|
| **7.14.2** | 1930 | **主基线**（与 6.24.13/1925 逐字节同一份 smali，复用第六套 R8 映射，见 `module/MIGRATION-7142.md`） |
| 7.14.0 | 1920 | 兼容（第五套 R8 映射，见 `module/MIGRATION-7140.md`） |
| 6.24.13 | 1925 | 内测版兼容（与 7.14.2 同一份 smali，第六套 R8 映射） |
| 7.13.2 | 1910 | 兼容（与 7.13.0 同一份代码，只差 versionCode） |
| 7.13.0 | 1900 | 兼容（第四套 R8 映射，见 `module/MIGRATION-7130.md`） |
| 7.12.0 | 1890 | 兼容 |
| 7.11.2 | 1880 | 兼容（与 7.11.0 同一份 smali，旧主基线） |
| 7.11.0 | 1870 | 兼容（与 7.11.2 同一份 smali，只有渠道文件不同） |
| 6.21.11 | 1865 | 内测版兼容（混淆名整体重排，走双名候选解析） |
| 7.10.2 | 1860 | 兼容 |
| 7.10.0 | 1850 | 兼容 |
| 7.9.0 | 1840 | 兼容 |

版本漂移不会让模块罢工：启动时会把宿主版本写进日志，对不上只警告，能装的钩子照装。
如果快对更新后某一项失效，先看概览页的状态卡，再去「关于」里复制诊断信息。

## 常见问题

**设置改了，快对没反应？**
先看概览页顶部的状态卡。显示"配置通道正常"说明配置已经送到宿主；
如果显示异常，点进诊断重新发布一次。热开关等 2 秒，冷开关需要完全结束快对再打开
（从最近任务里划掉不算，用系统设置里的"强行停止"）。

**快对白屏 / 打不开？**
先在 KdKit 里点「全部关闭」，确认是模块引起的。如果是「外观 → MD3 皮肤」导致的，
把它的子选项「对网页本身套皮肤」关掉 —— 拍题答疑、口算 PK 这类"容器内再渲染"的页面最容易受影响。

**第三方登录失败？**
关掉「去广告 → 广告 SDK」。它会阻止广告 SDK 启动，个别登录 SDK 复用了同一套初始化。

**会员功能还是用不了？**
正常。模块只改客户端显示，服务端该拦还是拦。

**升级快对后功能失效？**
大概率是混淆名变了。带上概览页的诊断信息开 issue，说明快对版本号。

**会被封号吗？**
模块不改请求签名、不改服务端鉴权，也不伪造付费状态。风险主要来自客户端行为异常
（比如页面结构被改得太过），所以默认配置只做去广告和清理推销，激进项都放在诊断组里默认关闭。

## 更新日志

**2.0.8**

- **修下载视频在相册里找不到的根因**：2.0.7 把分片直接拼成 `.ts`（`video/mp2t`）存进 `Movies/KdKit`，
  Android `MediaStore` 不解析它的 `duration`/`width`/`height`（实测三项全为 `NULL`），相册/文件管理的视频页
  会把这类条目过滤掉。2.0.8 下载后在模块内用纯 Kotlin 解封装（`TsDemuxer`）+ 系统 `MediaMuxer` **无损重封装为标准
  `.mp4`（`video/mp4`）**并写入 `ctts` B 帧显示时间表（`Mp4Ctts`），不重编码、画质无损，非 H.264/AAC 流才回退 `.ts`
  并在 Toast 明确提示 `Movies/KdKit` 文件路径
- **修自家 `AntiDetect` 误拦下载缓存文件**：`AntiDetect` 的 `PATH_MARKS` 含 `"kdkit"`，会把缓存名
  `cache/vedl/kdkit_*.ts` 的 `File.isFile/exists` 回答成 `false`，导致重封装第一步误判文件不存在。
  新增线程本地豁免 `AntiDetect.runUnfiltered`（仅当前线程生效、深度计数可嵌套、异常安全恢复，其它线程照常拦截）
- 版本号 2.0.7 / 79 → 2.0.8 / 80

**2.0.7**

- **设置入口统一优先打开真正的模块设置界面（`MainActivity`）**：修掉 2.0.6 把配置通道与 UI 绑死、
  在内置模式或 remote prefs 拿不到时强弹原生 CheckBox 框的问题；也不再依赖会被 Android 11+/MIUI
  包可见性拦截的 `queryIntentActivities` 探测，直接显式拉起同一用户的模块设置页（自动跳过模块新手引导），
  只有真拉不起来（如纯单包 LSPatch）才回退内置页
- **双开 / 应用分身设置真正生效且不拽起主空间快对**：设置应用在内置模式下拨开关只写本地 prefs
  （不再 800ms 后 `startActivity` 拉起 user 0 的快对）；内置模式宿主自己每 1.5s 轮询当前用户下的
  `KdConfigProvider` 拉取并落盘，内置页写开关也同步进 Provider，两边看到的是同一份值
- **视频讲解加「下载视频」按钮并修 URL 抓取**：修掉旧钩子①在 `getUrl` 的 `onBefore` 读恒为 null 的
  `p.result` 的 bug，改抓 `BaseVideoView.setUrl` 播放器实际播放的流地址；在播放页挂原生「下载视频」按钮，
  默认点按钮才下载（`video_explain_auto_download` 子选项默认关）；Toast 如实报段数与实得秒数，
  部分分片失败标明部分下载；修好设置页「打开相册」点了没反应的坏 Intent
- **新增「禁用视频悬浮窗」开关 + 修悬浮窗关不掉**：新增 `video_floating_off`（默认开，H5 隐藏并收起
  解答页 `VideoFloating` 小窗）；修掉 `GATE2_JS` 吞掉 10% 之后所有 `pause()` 导致悬浮窗无法暂停/关闭的问题
- **文案纠错**：`视频讲解` 不再写「非会员也能看完整视频」——客户端只能绕过本地 10% 暂停与蒙层，
  非会员服务端通常只下发试看片源；`MiuixSettings` 底部写死的 `适配快对 7.13.2` 改为动态基线版本号
- **真正修好“startActivity 不抛异常”**：快对 `BaseCacheHybridActivity` 在
  `blockStartActivityException=true` 时会在基类里 `catch (ActivityNotFoundException)` 只打印堆栈不抛出；
  现在入口改用 `applicationContext.startActivity` 绕过该重写方法，未装独立包时 100% 准确回退内置页
- **修 Gradle 打包缓存串包**：`-Pkdkit.zygiskApi=true` 写入 `buildConfigField` 成为编译输入，
  防止普通 `assembleRelease` 从构建缓存命中「内嵌 Xposed API 的 Zygisk 版 APK」被 LSPatch 拒载
- 版本号 2.0.6 / 78 → 2.0.7 / 79

**2.0.6**

- **适配快对 7.14.2 / 1930**：60,632 个 smali 与 6.24.13 / 1925 内测包逐字节相同，整树仅差版本号 /
  渠道 / 签名；主基线升到 7.14.2 / 1930，HostMap 复用 `BETA62413` 第六套映射
  （41 条指纹全中，233/233 钩子目标、186 签名吻合 / 0 不符 / 1 无法静态判定）
- **免 root 设置入口固定为宿主内设置页**：新增 `ConfigMode` 区分内置注入（LSPatch / Zygisk，
  `EMBEDDED_LOCAL`）与框架远程（LSPosed / Vector，`FRAMEWORK_REMOTE`）。免 root 点击
  「KdKit 模块设置」永远弹宿主内内置设置页，不再因是否装着独立 KdKit 应用而一会儿内置、
  一会儿跳独立应用
- **双开 / 应用分身「数据独立」下设置生效**：内置设置页写当前快对实例自己的 `kdkit_host`
  （`ConfigReceiver` / 热读同一份），不再依赖独立模块应用经 Intent 推送；独立模块应用在
  数据隔离的双开实例里拉起的不是当前宿主，2.0.4 的「独立应用优先」分支已从内置模式移除。
  框架模式没有独立应用时，内置页改走框架 remote prefs
- 版本号 2.0.5 / 77 → 2.0.6 / 78

**2.0.5**

- **Zygisk 已修到可用并随包发布**：每个 Release 除了 `KdKit-<版本>.apk`（LSPosed / Vector / LSPatch），
  还提供 `KdKit-zygisk-<版本>.zip`（Magisk / KernelSU 的 Zygisk 模块；需 Magisk 内置 Zygisk、
  ZygiskNext / ReZygisk，或 KernelSU Next 的内置 Zygisk）
- 修掉 Zygisk 路径只覆盖 `video_explain_unlock` 门控的问题：宿主类加载器就绪后真正启动
  `HookCore.start()`，7.14.0 冷启动实测 `HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped`
- 其他 Zygisk 修复：`inline_hook.cpp` 纳入 loader 编译；`libxposed.api` 改为随 APK 打包
  （LSPosed/Vector 下仍优先用框架提供的那份）；dex 用单个 `InMemoryDexClassLoader(ByteBuffer[])`
  加载（避免 classes3/classes4 互相依赖）；LSPlant 支持同一方法多钩子链（ad_probe/rm_adconfig 等共享目标）；
  补 hidden API 豁免（`ExitGuard` 恢复 5 条钩子）
- Zygisk 实测：冷启动拦截开屏/广告位/会员推广、独立配置推送（`ConfigReceiver` 写 `kdkit_host.xml`）与重启保持
- 版本号 2.0.4 / 76 → 2.0.5 / 77

**2.0.4**

- **免 root 单包修复**：内置设置页的开关改走 `KdConfigPush.setValuesInHost` 写宿主
  `kdkit_host`（冷启动实际操作的那份），修掉「拨完立即生效、重启后恢复默认」的问题；
  「恢复推荐配置」同时改为与独立设置页相同的 `SettingsCopy.recommendedOn` 集合
- **免 root 双包修复**：Android 11+ 包可见性会拦 `getPackageInfo`/`queryIntentActivities`，
  设置页入口改用已导出的 `KdConfigProvider` 探测（真实 Activity Context），
  装了独立设置 APK 时点击直达完整设置页；未装仍弹内置设置页
- **配置迟读补装**：宿主 prefs 异步读取完成后补一次非热开关启停与 gates 重算，
  `robust_probe` / `native_exit_guard` 等 `hot=false` 开关不再受启动时序影响
- **设置入口不再跳到错误页**：点击「KdKit 模块设置」改为走 WebView JS 桥
  `kdkitNative.openSettings()` 直连原生，页面不再加载 `kdkit://open-settings`
  （修掉返回后停在 `net::ERR_UNKNOWN_URL_SCHEME`、入口行消失要重进设置页的问题）；
  `shouldOverrideUrlLoading` 的旧 scheme 拦截保留作兜底
- 版本号 2.0.3 / 75 → 2.0.4 / 76

**2.0.3**

- **适配快对 7.14.0 / 1920（正式版）与 6.24.13 / 1925（内测版）**：HostMap 新增
  第五、六套 R8 映射，41 条逻辑目标逐条核对（含开屏广告、会员推广、弹窗、更新提示、
  隐私页、视频讲解奖励门）；`ads.slot` / `host.popwin` / `host.updateModel` /
  `host.parentmode` / `mine.aiFragment` 的方法名平移一并登记
- 免 root 冷启动实测：`HostMap fp ... ok=41 mismatch=0 missing=0`、
  `HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped`
- 版本号 2.0.2 / 74 → 2.0.3 / 75

**2.0.2**

- 内置设置页的版本号改用 `BuildConfig.VERSION_NAME` ——
  单包模式下 `getPackageInfo("io.github.xalor888.kdkit")` 必然 NameNotFound
  （那个包不存在），原来会退回一个写死的旧版本号
- 版本号 2.0.1 / 73 → 2.0.2 / 74

**2.0.1**

- **免 root 只需要一个安装包**：把设置界面做成模块内置的原生对话框，
  快对「我的 → 设置 → KdKit 模块设置」点一下直接弹出来，不用再装第二个 APK
- 顺带修：`startActivity` 到不存在的包**不抛异常**（Android 11+ 包可见性），
  旧代码靠 catch 判断会永远走错分支 —— 改成先 `getPackageInfo` 查包在不在
- 版本号 2.0.0 / 72 → 2.0.1 / 73


**2.0.0**

- **Zygisk 路径跑通全部 54 个功能**。不再依赖 Vector / LSPosed ——
  实测 `HookCore ready (54 features)` / `hooks 194 ok / 0 failed / 0 skipped`。
  三条路径现在等价：Vector、LSPatch 免 root、Zygisk 自给自足
- 修掉五个卡了很久的根因：
  1. `findLibartBase()` 取错段（`r--s` vs `r--p`）—— 所有"符号解析成功但一崩"的元凶
  2. 自己写 ARM64 inline hook 引擎（`inline_hook.cpp`），绕开 shadowhook 的分支岛问题
  3. `libxposed.api` 改成 `implementation`（Zygisk 下没有框架提供）
  4. `InMemoryDexClassLoader` 逐 dex 串父子链（一次传数组只让前两个可见）
  5. `ZygiskEntry → Hooks` 用反射赋值（跨 dex 类型引用会被 R8 编错）
- **VIP 推广清理补两条**：「解析没看懂？VIP答主深度解答」（H5）+
  「新用户专享特惠，￥1.9开通会员」（原生）
- **播放器浮层广告**（`FloatAdView`，退出视频后右下角那个带 ✕ 的小窗）纳入去广告
- 免 root：`pack_lspatch.sh` 一键打包；修 `onNewIntent` 静默丢弃、`ScrollView.onScrollChanged` 在 API 36 不存在
- 版本号 1.9.1 / 71 → 2.0.0 / 72

**1.9.1**

- **视频讲解下载有了入口**：之前开了开关没有任何提示，用户不知道文件去哪了。
  现在设置页那一行会写「已开启 · 看完视频自动存到 相册/Movies/KdKit，点这里打开」，
  点一下直接跳相册；每次下载完成宿主会弹 Toast 报文件名
- **恢复「看广告换完整讲解」**：`n30.a.b(Ln30/b;)Z` 恒返回 false 让那个按钮永远不出现，
  钩成 true 把入口放回来。发奖链路本来就是好的，客户端只是把开关关了。
  **用户仍然要真的看完广告**才发奖，不伪造
- **`PromoClean` 在 7.12 上不再静默失败**：`AiVipTabConfig` 是 7.13 才有的类，
  按 `HostMap.side()` 分流，老宿主直接跳过并打 info 日志（不算失败）
- 新增 `docs/DEPLOY.md`：三条部署路径（Vector/LSPosed、LSPatch 免 root、Zygisk）
  的完整步骤、验证命令、排障方法
- 修正 git 提交作者：之前 19 个提交用了错的邮箱 `xalor@xalor.dev`，
  已重写为 `Xalor <113864366+xalor888@users.noreply.github.com>`
- 版本号 1.9.0 / 70 → 1.9.1 / 71

**1.9.0**

- **删掉「全 App 深色」和「MD3 皮肤」**。这两个功能靠逐 View 猜颜色，
  在视频播放器、支付页、相册这些依赖宿主配色的界面上必然出错
  （主页中间一大块纯黑、播放器按钮消失）。不再做 UI 修改。
  功能总数 55 → 53，「界面外观」分组整个移除
- 上一版 1.8.1 的两处修复保留：视频下载（RC4 + AES-128 全解）、
  AntiDetect 主线程 `exec(su)` 导致的 ANR
- 版本号 1.8.1 / 69 → 1.9.0 / 70

**1.8.1**

- **修深色模式把界面搞坏**：视频播放器、支付页、相册选择这些页面的可读性
  完全依赖宿主自己的配色（进度条、播放按钮、半透明蒙层），被逐 View 改写后
  按钮会"消失"。现在按 Activity 加白名单，这些页面一次都不碰
- **视频下载真的能用了**：上一轮说"CDN 判 AccessDenied、需要宿主签名"是**错的** ——
  那个 base64 串是 RC4 密文，解出来就是标准 m3u8，密钥从 URL 文件名推导，
  纯函数不需要任何请求头。分片是 AES-128-CBC，**IV 就是 key 本身**
  （不是 RFC 8216 的序列号）。真机验证：1920×1080 H.264 + AAC，ffmpeg 零解码错误
- **修 ANR**：`AntiDetect.selfCheck()` 在主线程 `Runtime.exec("su").waitFor()`，
  `su` 弹授权框就卡死。改成后台线程
- **修 `Xp.hookAll`**：构造器不在 `declaredMethods` 里，`hookAll(X, "<init>")`
  永远返回 0，日志看起来像"类找不到"
- 版本号 1.8.0 / 68 → 1.8.1 / 69

**1.8.0**

- **修拖动进度条变「重新播放」**：原来只钩了 `mask.d.m()`（挂蒙层），漏了
  `mask.d.h()`（完成态，会把画面切到「重新播放」）。拖到后段时播放器走 `h()`，
  于是变纯黑。现在补钩 `h()`，拖到 01:42 仍正常播放
- 拖动时宿主会用 `MultipleVideoBean.setHasBuy(0)` 把购买状态改回去，钩住这个
  setter 强制写 1，无论谁重置都改不回来
- 新增**视频讲解下载**（第 55 个功能）：钩 `getUrl()` 与 `mask.d` 构造器拿到完整
  URL 并记进抓取文件。**如实说明**：这条流需要宿主 `zyb.okhttp3` 的签名拦截器，
  模块侧直接拉会被 CDN 判 `AccessDenied`，所以只记录、不假装下载成功
- 修 `Xp.hookAll` 的真实缺口：构造器不在 `declaredMethods` 里，
  `hookAll(X, "<init>")` 永远返回 0
- **仓库不再依赖 `Xposed-Modules-Repo`**：「检查更新」查 `xalor888/KdKit`，
  删掉了 CI 里指向官方仓库的 `KD_RELEASE_BASE` 变量，索引 `releaseUrl` 也改回自己的
- 版本号 1.7.2 / 67 → 1.8.0 / 68

**1.7.2**

- Zygisk 路径加**探针检测**：装不上 hook 时干净跳过，不再把宿主带崩
  （之前 LSPlant 半初始化会让 ART 一调用就 SIGSEGV，连 zygote 都带崩过）
- 修正根因记录：不是 SELinux 的 execmod，是 shadowhook 在 libart 周围
  分配不到分支岛（`Alloc island for exit failed`）
- 文案：两处「开关」废话后缀去掉，两处第二人称改成第三人称陈述
- 版本号 1.7.1 / 66 → 1.7.2 / 67

**1.7.1**

- **预测性返回**：从屏幕边缘往回拖时页面跟手缩放/位移，松手才真正返回；
  取消则弹簧回弹。三套引擎共用同一个 Modifier，只操作 `graphicsLayer`
- **左右滑动切页**：「概览 / 选项」可以直接滑，不用点底栏。横向位移超过 72dp
  且明显大于纵向才切，否则把手势还给页面滚动
- 版本号 1.7.0 / 65 → 1.7.1 / 66

**1.7.0**

- 适配快对 **7.13.2 / 1910**：与 7.13.0 逐字节同一份代码，只补版本号判定；
  1910 树上 233 条钩子目标全部解析，真机 `185 ok / 0 failed`
- **免 root 内置模块**：LSPatch 内嵌 KdKit 后，设置应用的开关经 Intent 推给宿主
  （`config_receiver`），宿主落到自己的 `kdkit_host` prefs；没有框架守护进程也能改开关
- **三种界面引擎**可随时切换：Mochi（液态玻璃）/ MIUIX（HyperOS）/ Material 3
- **三种底栏形态**：悬浮胶囊 / 贴底整条 / 顶部标签，与引擎任意组合
- 视频讲解在 7.13.2 上取得真机对照：改前 10% 处暂停并弹 VIP 购买页，改后完整播完
- 新增「拍题家长验证」开关（`skip_picsearch_verify`，默认关）：拍题结果页不再加载
  家长/老师身份验证页
- 版本号 1.6.5 / 64 → 1.7.0 / 65

**1.6.5**

- 首页顶栏隐藏 VIP tab（新开关「VIP 标签」，默认开）：从 `AiVipTabConfig.isEnabled()`
  源头关闭，ViewPager 只建 Home/Mine 两页，页码不会错位；开关关掉即恢复
- 深色模式修图标变黑：含 ImageView 的容器只改纯色背景，不再压暗位图/加滤镜；
  页面底与卡片分出 `SURFACE_DARK` / `SURFACE_DARK_ELEVATED` 两级，卡片边界可见
- 身份验证弹窗可输入（新开关「验证输入」，默认开）：H5 弹键盘时不再
  `decorView.requestFocus()` 抢走输入框焦点，身份验证页补回 input 可聚焦性
- 版本号 1.6.4 / 63 → 1.6.5 / 64

**1.6.4**

- 反检测补齐 Android 11+ 的 `getPackageInfo(VersionedPackage, int)` 与 `queryIntentActivities` 列表过滤；
  修正 `PROTECTIVE` 异常模式吞掉 `NameNotFoundException` / `ClassNotFoundException` 的根因
- `HookAudit` 接进启动汇总：每功能三态（ok / failed / skipped）+ `enable()` 失败整功能回滚；
  新增 `hook_matrix.py` 把静态 `CALLERS` 与运行期台账合成 `feature × static × runtime` 表
- `HostMap` 升级为指纹匹配：37 条映射 × 4 侧带方法签名指纹，运行期不匹配即 `SKIPPED(fingerprint mismatch)`；
  新增 `hostmap_fingerprint.py --diff` 换版自动识别改名，编译期生成映射表 SHA-256
- 深色模式收紧 `BitmapDrawable` 压暗条件：`flatStrip || (spread < 0.12 && mean > 0.55)`，避免图标/插画被压黑
- 版本号 1.6.2 / 61 → 1.6.4 / 63

**1.6.2**

- 适配快对 **7.13.0 / 1900**：`HostMap` 增加第四套 R8 映射（`HostSide.SEVEN130`），19 条宿主角全部换名、方法名未变
- 会员判定改钩 `ip.a.p()` / `n()`（`aj.a` 在 7.13.0 里已不是闸门，只剩 2 个静态方法）
- 真机冷启动：钩子台账从 `108 ok / 69 failed` 变为 **`181 ok / 0 failed`**；静态门禁四棵树全部 215/215、171/171 签名吻合
- 7.13.0 上仍有实际效果：开屏拦截、广告位源头（`blocked ad slot read`）、会员推广、书籍 HD、深色模式
- 版本号 1.6.1 / 60 → 1.6.2 / 61

**1.5.6**

- 适配快对 **7.12.0 / 1890**：`HostMap` 增加第三套 R8 映射，195 个钩子目标在三棵树（7.10.2 / 7.11.2 / 7.12.0）全绿
- 新增「整本下载」：书籍答案页 / 整本图片浏览页一键把每页图存到 `Pictures/KdKit`
- 新增「允许截屏」：去掉书籍阅读页与网页大图浏览页的 `FLAG_SECURE`
- 新增「书籍高清解锁」「书籍自由放大」（默认关）
- 新增「隐私政策链接」修复：摘要页里的《用户隐私政策》改用宿主内置 WebView 打开
- 「会员推广」扩展到「我的」页运营浮窗、会员卡 Lottie 卡面、H5 里的解锁引导卡
- 「强制更新」改钩真正的判定入口 `no.p2.w(...)`（`k()` 在 `Dialog.show()` 之后，拦不住）
- 功能数 47 → 48

**1.5.5**

- 设置界面整体换成 Mochi-Compose：概览 / 选项两页 + 玻璃悬浮标签栏，玻璃由 Kyant Backdrop
  渲染（`MochiGlass`）。MIUIX（`miuix-ui` / `miuix-preference`）与自绘玻璃 `ui/liquidglass/*`
  全部移除；`material3` / `material-icons-extended` 也一起移出依赖
- 图标改成自绘（`ui/KdIcons.kt`，24 网格 / 2px 圆头，带 SVG path 解析），不再用图标库：
  线性图标缩到 17dp 色块里笔画会糊成一团
- 底栏让位改成 `LocalMochiBottomBarInset` 自动计算：删掉硬编码的 88dp 补偿，列表末项自己停在胶囊上方
- 修复健康卡图标名写错（`checkmark-circle` 不存在，会退化成空心圆）
- 修复详情弹窗「恢复默认」被按钮内边距挤掉一个字（只剩「恢复默」）
- 修复引导首屏只有一张卡、中间空一大块；「使用说明」页组头与页标题重复
- 47 个功能、47 条设置文案、配置通道与检查更新逻辑均未改动

**1.5.4**

- 反检测补上系统属性伪装（`ro.debuggable` / `ro.secure` / `ro.kernel.qemu` 等 11 项）
- `/proc/<pid>/status` 的 `TracerPid` 改写为 0；补 `Throwable.getStackTrace` 栈帧过滤
- 补 `Runtime.exec("sh")` 形态的 root 探测拦截（只对风控 SDK 调用栈生效）
- 反检测日志改成按通道分别计数，属性伪装的命中不会再被 `/su` 探测刷掉
- 修复选项页最后一项被悬浮底栏遮住的问题
- 「检查更新」改查官方仓库：原来指向个人仓库（停在 1.4.3），装了新版也永远提示"已是最新"
- 兼容官方 tag 格式 `17-1.5.4`，按版本号比较而不是拿 versionCode 去比
- 修复钩子扫描器把属性表误判成钩子目标的问题

**1.5.3**

- 修复真实对局页的 WebView 注入：`com.zuoyebang.common.web.WebView` 是包装类，
  旧代码强转真 WebView 得到 null，导致听力 PK 只注入首页、对局页 0/10。现在按字段类型递归取真 WebView。

**1.5.2**

- 清掉残留的 classic 元数据，新增产物门禁：直接读打出来的 APK，断言没有 legacy 横幅

**1.5.0 ~ 1.5.1**

- 迁移到现代 libxposed 模块（`META-INF/xposed/*`），配置改走框架的远程 prefs
- 设置页换成 MIUIX 原生组件：概览 / 选项两页 + 悬浮胶囊底栏

更早的版本见 [Releases](https://github.com/xalor888/KdKit/releases)。

## 给开发者

<details>
<summary>工程规模、构建方式与目录结构</summary>

### 工程规模

| 项 | 数量 |
|---|---|
| 钩子目标 | 234 条钩子目标、188 条钩子签名，对着 7.14.2 解包树校验（234/234 解析成功，187 签名吻合 / 0 不符 / 1 无法静态判定）；6.24.13 / 7.14.0 / 7.13.2 / 7.13.0 等旧树同样通过 |
| 钩子签名 | 188 条逐字节比对（`check_hook_signatures`） |
| 功能 | 55 个，`FeatureRegistry.all` 是唯一事实源 |
| 工具链 | `kit/python/` 等 29 个模块，加 `kit/scripts/` 下 136 个 python 工具 + 13 个 shell 脚本 |

### 构建

```bash
cd module
./gw assembleRelease            # 产物：app/build/outputs/apk/release/app-release.apk
./gw testDebugUnitTest          # JVM 单测
bash scripts/verify.sh          # 全量门禁（单测 / 钩子目标 / 签名 / 功能表 / 产物）
bash scripts/verify.sh --no-device   # 没有连设备时
```

需要 JDK 17–21（本机 Homebrew 默认的 27 会让 AGP 报一行看不懂的错）。

### 目录结构

```
module/           Kotlin + Compose + libxposed 的模块本体
  app/src/main/java/dev/xalor/kdkit/
    features/     52 个功能，每个一个 object，钩点与说明写在同一文件
    hook/         对 libxposed 的薄封装（Bridge / Helpers / MethodHook）
    ui/           Mochi 设置页（概览 / 选项 / 关于 / 引导）
    config/       配置通道（框架远程 prefs）
kit/              逆向工具链（Python）：解析、签名复算、钩子门禁、验收脚本
docs/             截图与上架材料
```

钩子点、每个功能的证据等级、门禁设计见 [`module/README.md`](module/README.md)，
界面规范见 [`module/UI.md`](module/UI.md)，官方仓库上架流程见
[`docs/lsposed-submission.md`](docs/lsposed-submission.md)。

</details>

## 免责声明

本项目用于学习 Android 应用结构与 Xposed 模块工程实践。它不改服务端鉴权，
会员相关功能只影响客户端显示。请在自己拥有或获授权的设备上使用，并自行承担后果。
仓库不包含快对的安装包，构建产物也不含其任何代码。

## License

[MIT](LICENSE) © 2026 xalor
