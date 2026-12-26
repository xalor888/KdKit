# 免 root 实测记录 — 2.0.4（2026-12-27）

设备：`emulator-5556`（AVD `kd3`，Android 16 / SDK 36，无 Magisk）。
宿主：快对 7.14.0 (1920) 与内测 6.24.13 (1925)，均为 LSPatch v1.2 内嵌 KdKit 2.0.4 (76) 的改包。
模块：`KdKit-2.0.4.apk`（`io.github.xalor888.kdkit`，versionCode 76）。

> 改包（含快对本体）不公开分发；本目录只留测试证据，产物在本地 `work/deliver_2.0.4/`。

## 1. 2.0.4 修掉的三个缺陷（均经模拟器复现 + 修复后复测）

| # | 2.0.3 现象 | 根因 | 2.0.4 修法 | 复测证据 |
|---|---|---|---|---|
| 1 | 单包内置设置拨完立即生效，重启恢复默认 | `InAppSettings` 只写宿主 `kdkit.xml`，冷启动读 `kdkit_host.xml` | `KdConfigPush.setValuesInHost` 写 `kdkit_host` + 同步内存；「恢复推荐配置」用 `SettingsCopy.recommendedOn` | 拨 `rm_splash=false`/`block_ad_sdk=true` → `kdkit_host.xml` 写入；冷启 `config loaded from host prefs: 2 key(s)`，gates 重算后 `rm_splash` 在 off、`block_ad_sdk` 不在 off；「恢复推荐配置」写 54 键（32 开 / 22 诊断关） |
| 2 | 根设备 / 双包点「KdKit 模块设置」弹免 root 内置对话框 | 2.0.3 的 `isModuleInstalled` 只用 `getPackageInfo`，Android 11+ 包可见性拦截；独立模块应用其实已安装 | 先 `queryIntentActivities`，再探测导出的 `KdConfigProvider`；仍找不到才回退内置页 | 装独立 `KdKit-2.0.4.apk` 后日志 `SettingsEntry: module probe intent=false provider=true` → `module settings launched from CommonCacheHybridActivity` → 顶层 `io.github.xalor888.kdkit/dev.xalor.kdkit.ui.MainActivity`（`dual_7140_standalone.png`） |
| 3 | 点入口后返回，宿主 WebView 停在 `net::ERR_UNKNOWN_URL_SCHEME`（`kdkit://open-settings`），入口行消失、要重进设置页 | 注入脚本用 `location.href='kdkit://open-settings'`，宿主 WebView 仍把自定义 scheme 当普通 URL 加载成错误页 | 注入脚本优先调 JS 桥 `window.kdkitNative.openSettings()`（`@JavascriptInterface`，由 `WebInjector` 给真 WebView `addJavascriptInterface`）；`shouldOverrideUrlLoading` 旧 scheme 拦截保留兜底 | 见 `before_fix_error_page_2026-12-27.png`（修复前）与 `single_after_back_fixed.png`（单包修复后：返回仍是设置页、行仍在）；双包同样返回无错误页（`has row: True / error page: False`），logcat 无 `page: kdkit://open-settings` |

## 2. 2.0.4 冷启动与审计

| 场景 | 结果 |
|---|---|
| 单包 7.14.0（无独立 KdKit） | `module loaded (api=102, framework=LSPatch 1.2)`；`HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped`；`HostMap fp side=SEVEN140 ok=41 mismatch=0 missing=0`；默认 gates `hot=50 effective-on=20 effective-off=30`；`RemoveSplashAd: blocked InitActivity.x (splash banner)`、`blocked ad slot read: di.a.d(501)`；首页无开屏、无会员推广卡（首页截图见会话记录） |
| 单包内测 6.24.13 | `host com.kuaiduizuoye.scan 6.24.13 (1925) sdk=36`；`module loaded`；`HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped`；`HostMap fp side=BETA62413 ok=41 mismatch=0 missing=0`；`HookCore gates: hot=50 effective-on=20 effective-off=30`（`single_beta_cold.log`） |
| 双包 7.14.0 | 独立设置应用改「开屏广告」关：`[KdKit] pushed 1 keys to host` → 宿主 `ConfigReceiver: activity ...InitActivity ... kdkit://push/...` → `[KdKit] host config applied: 1 key(s)` / `config applied from push: 1 key(s)` → `ConfigReceiver: applied 1 key(s) from settings app`；两侧 `kdkit.xml` / `kdkit_host.xml` 均为 `rm_splash=false`；冷启 `config loaded from host prefs: 1 key(s)`，gates 中 `rm_splash` 保持 off（`dual_7140_cold_fixed.log`） |

## 3. 本轮没有覆盖到的

- 没有在 **真 root 设备**（LSPosed / Vector / KernelSU）上复测。根设备场景用「同一 7.14.0 宿主 + 已安装独立模块 APK」覆盖了
  `provider=true` → 拉起独立设置应用的代码路径；它和 LSPosed 注入共用同一个 `SettingsEntry` 探针与分支。
- **2.0.4 只重跑了设置/配置链路与冷启动审计**；拍题、视频讲解、书籍下载等业务功能端到端证据沿用
  `evidence/noroot-2026-12-20/`（2.0.0 时代，宿主 7.13.2）。7.14.0 / 6.24.13 的静态门禁仍为 233/233 目标、186 签名吻合 / 0 不符。
- 内测 6.24.13 的**双包**推送未单独再跑一遍（双包链路与宿主版本无关，7.14.0 已端到端验证）。
- 独立设置应用里的「推荐配置」「恢复默认」「全部关闭」等快捷操作与 OOBE 仅验证了能进入主界面；本轮只拨了「开屏广告」一个开关。
- `watermark_off` 仍未有端到端触发证据（2.0.0 起未变）。
- Zygisk 路径本轮**未复测**：代码在 `module/zygisk/`（原生 loader + `ZygiskEntry` + `ZygiskXposed` via LSPlant，
  另有 9 个 `ArtMethod.entry_point_` 硬桩兜底 `video_explain_unlock`）；最后验证记录为 2026-12-20、快对 7.13.2、
  Magisk 模拟器。发布物是 APK，不是可刷入 KernelSU 的 Zygisk 模块 zip。

## 4. 交付物（本地 `work/deliver_2.0.4/`）

| 文件 | sha256 |
|---|---|
| `KdKit-2.0.4.apk` | `2ed488ab99ed6ffe5f5ce456e0c9c18458b4d6909fbdf1881e581daaf36b8e26` |
| `快对AI_7.14.0-免root内嵌.apk` | `7ef7cd7185d179b09c589ae37f49f5eb84793ffb86817e19c804bf9823636ebd` |
| `快对AI_6.24.13内测-免root内嵌.apk` | `e6093f1fa9057744b105d9e6397ff9a31e9035a11b1fe4210bab54253acab03e` |
