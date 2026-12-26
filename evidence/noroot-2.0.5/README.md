# 免 root 回归 — 2.0.5（2026-12-27）

只重跑 LSPatch 路径的加载/配置回归（2.0.4 的完整记录见 `evidence/noroot-2.0.4/`）。

设备：`emulator-5556`（AVD `kd3`，Android 16 / SDK 36，无 Magisk）。
包：`work/deliver_2.0.5/快对AI_7.14.0-免root内嵌.apk`（内嵌 `KdKit-2.0.5.apk`，正常 `compileOnly` 版）。

## 结果

- 冷启动：`module loaded (api=102, framework=LSPatch 1.2)`、`HostMap fp side=SEVEN140 ok=41 mismatch=0 missing=0`、
  `HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped`（`lspatch-7140-single-2.0.5-cold.txt`）
- 内置设置页：点「KdKit 模块设置」弹出 `KdKit 2.0.5` 对话框；返回后设置页仍有该行、无 `ERR_UNKNOWN_URL_SCHEME`（`has row=True, error=False`）
- 双包入口：`adb install KdKit-2.0.5.apk` 后点击入口，日志 `SettingsEntry: module probe intent=false provider=true` →
  `module settings launched from CommonCacheHybridActivity`，顶层 `io.github.xalor888.kdkit/dev.xalor.kdkit.ui.MainActivity`
- 说明：2.0.5 曾误把 `libxposed.api` 无条件打进普通 APK，LSPatch 报
  `The Xposed API classes are compiled into io.github.xalor888.kdkit` 拒绝加载；已改成双构建：
  普通 Release APK 保持 `compileOnly`，只有 Zygisk zip 里的 `kdkit.apk` 内嵌 API（见 `evidence/zygisk-7140/`）
- 内测 6.24.13 单包：`HostMap fp side=BETA62413 ok=41 mismatch=0 missing=0`、
  `HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped`
  （`lspatch-62413-beta-single-2.0.5-cold.txt`）
