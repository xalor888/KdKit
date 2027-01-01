# 免 root 实测记录 — 2.0.6（2027-01-02）

设备：`emulator-5556`（AVD `kd3`，Android 16 / SDK 36，无 Magisk）
宿主：快对 **7.14.2 (1930)** 原包 + LSPatch JingMatrix v1.2 内嵌 **KdKit 2.0.6 (78)**。
同时安装了独立 `KdKit-2.0.6.apk`（`io.github.xalor888.kdkit`），专门复现「装了独立模块时设置入口是否还会跳过去」。

## 冷启动审计

```
module loaded (api=102, framework=LSPatch 1.2)
HostMap fp side=BETA62413 ok=41 mismatch=0 missing=0
[KdKit] config channel=EMBEDDED_LOCAL (framework=LSPatch)
host com.kuaiduizuoye.scan 7.14.2 (1930) sdk=36
HookCore ready (54 features) in 78ms
HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped
```

原始 KdKit logcat：`lspatch-7142-2.0.6-cold.txt`。

## 设置入口：装了独立 KdKit 仍固定宿主内设置页

操作：快对「我的 → 设置 → 下滑 → KdKit 模块设置」，此时 `io.github.xalor888.kdkit` 已安装。

```
SettingsEntry: embedded config channel -> in-app settings
KdKitSettings: 内置设置页已弹出（原生 View）
```

- 顶层窗口仍是 `com.kuaiduizuoye.scan/.hybrid.pages.web.CommonCacheHybridActivity`（**没有**跳到 `io.github.xalor888.kdkit/dev.xalor.kdkit.ui.MainActivity`）。
- 截图：`inapp_dialog_with_standalone_installed.png`（KdKit 2.0.6 内置对话框，白底原生 View，54 项分组）；入口行截图 `settings_row.png`。
- 2.0.4 的 `SettingsEntry: module probe ... provider=true` → `module settings launched from ...` 路径在内置模式下不再走。

## 写开关 + 冷重启保持

在内置设置页把「开屏广告」从开拨到关：

```
[KdKit] host config set: 1 key(s)
KdKitSettings: rm_splash -> false
HookCore gates: hot=50 effective-on=19 effective-off=31
```

宿主自己的 `shared_prefs/kdkit_host.xml`（`su 0 cat /data/user/0/com.kuaiduizuoye.scan/shared_prefs/kdkit_host.xml`）：

```xml
<map>
    <boolean name="rm_splash" value="false" />
</map>
```

`am force-stop` 后冷启动：

```
[KdKit] config channel=EMBEDDED_LOCAL (framework=LSPatch)
HookCore gates: hot=50 effective-on=20 effective-off=30
[KdKit] config loaded from host prefs: 1 key(s)
HookCore gates: hot=50 effective-on=19 effective-off=31
```

## 双开 / 应用分身「数据独立」

- 2.0.6 的内置模式不再调用独立 KdKit 设置应用，也不依赖它经 Intent 推送；内置页通过 `KdConfigBridge.writeValues(ctx, ...)` → `KdConfigPush.setValuesInHost(Activity Context)` 写**当前宿主实例**的 `SharedPreferences("kdkit_host")`。
- 双开/分身数据独立时，每个实例的 Activity Context 对应自己的 `/data/user/<uid>/com.kuaiduizuoye.scan/` 数据目录，因此写的是当前实例自己的配置；不再出现“在独立模块 App 里拨开关，对双开快对无效”。
- AOSP 模拟器没有小米 HyperOS 的「应用双开」控件，本机复现的是「宿主 + 独立模块同装 → 入口固定内置页 → 写当前宿主 prefs 并冷启保持」；OEM 双开分身场景按同一代码路径由用户在真机复测。

## 交付物（本地 `work/deliver_2.0.6/`）

| 文件 | sha256 |
|---|---|
| `KdKit-2.0.6.apk` | `ac4ddbc0fb86cb388f0b23054eb649984bf2f433f404fe040c9cc4adf9bed544` |
| `快对AI_7.14.2-免root内嵌.apk` | `22c4ff2fb3d182bb121b3429fb959084a325891ecce5c407cd641409c03173dd` |

> 内嵌包含快对本体（改签重打包），只给自己用，不对外发布。
