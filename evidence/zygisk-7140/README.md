# Zygisk 实测记录 — 2.0.5（2026-12-27）

设备：`emulator-5554`（AVD `kd2`，Android 16 / SDK 36 / arm64-v8a），
启动方式 `-ramdisk infra/ramdisk-magisk.img`（Magisk 30.7，开启内置 Zygisk）。
宿主：快对 **7.14.0 / 1920 原版签名 APK**（未改包、未安装 LSPosed/Vector/LSPatch）。
模块：`work/deliver_2.0.5/KdKit-zygisk-2.0.5.zip`
（sha256 `fcd200405e46c507bf384791b7db2be1281c5c07701266fc41086678e1bd0084`），
解包后按文件内容装入 `/data/adb/modules/kdkit_zygisk/`（`module.prop` + `kdkit.apk` + `zygisk/arm64-v8a.so`）。

> 说明：本机 Magisk ramdisk 最初因为 `/data/adb/magisk/busybox` 缺失，
> `setup_magisk_env()` 直接 abort，所有模块脚本与 Zygisk 都不启动。从 `infra/Magisk-v30.7.apk`
> 的 `lib/arm64-v8a/libbusybox.so` 补到 `/data/adb/magisk/busybox` 后 Magisk 内置 Zygisk 才正常。
> 这是测试环境问题，不是模块问题；真实 Magisk 安装不会缺 busybox。

## 1. 冷启动审计（最终 zip 内容）

`logcat-7140-final-zip.txt`：

```
I KdKitZygisk: hidden api exemptions set
I KdKitZygisk: LSPlant ready: skip ArtMethod fallback (full HookCore path)
I KdKit   : HostMap fp side=SEVEN140 ok=41 mismatch=0 missing=0
I KdKit   : HookCore ready (54 features) in 3319ms
I KdKit   : HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped
```

（与 LSPosed/LSPatch 路径的 195 hooks 完全一致；`ExitGuard` 在 hidden API 豁免后恢复 5/5。）

## 2. 功能运行时验证

`logcat-7140-cold-splash-promo.txt`（同一构建，之前一次冷启动，宿主数据已过引导）：

```
I KdKit: blocked ad slot read: di.a.d(501)
I KdKit: RemoveSplashAd: blocked InitActivity.x (splash banner)
I KdKit: HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped
I KdKit: VipPromo: hid MineMembershipCardsView
I KdKit: VipPromo: hid on setText "会员专享3900万视频资源 搜一题会一题"
I KdKit: VipPromo: hid on setText "新用户特惠 ¥1.9开通会员"
I KdKit: VipPromo: blocked winVIPBottom
```

手动走完首次引导（隐私同意 / 已满 14 岁 / 暂不设置）后进入 `MainActivity`，
首页与「我的」页的会员推广卡片被逐条隐藏；进程全程存活，无 `FATAL EXCEPTION` / `hooker threw`。

## 3. 配置推送与冷重启保持

`logcat-7140-cold-config-reload.txt`：

```
I KdKit: host config applied: 2 key(s)
I KdKit: ConfigReceiver: applied 2 key(s) from settings app
          → /data/data/com.kuaiduizuoye.scan/shared_prefs/kdkit_host.xml:
            skip_onboarding=true, rm_splash=false
--- 冷重启 ---
I KdKit: config loaded from host prefs: 2 key(s)
I KdKit: config loaded: enabling late cold feature settings_entry
I KdKit: config loaded: enabling late cold feature push_guard
I KdKit: HookCore gates off: ...,rm_splash,...（rm_splash 保持关闭）
I KdKit: HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped
```

（推送用的是与独立设置应用相同的 `ConfigReceiver` + Intent extra 通道；独立设置应用在本轮
Zygisk 测试中没有单独装，但其推送协议与 2.0.4 双包实测一致。）

## 4. 本轮 Zygisk 修复清单

1. loader 编译补上 `inline_hook.cpp`（此前缺 `kdkit_inline_hook_probe`，Zygisk dlopen 失败）
2. `RegisterNatives` 注册 4 个而不是 3 个（`nativeHook` 之前未绑定）
3. `ZygiskEntry` 在宿主 `PathClassLoader` 就绪后反射调用 `HookCore.start()`（此前从未启动）
4. dex 改用单个 `InMemoryDexClassLoader(ByteBuffer[])`（classes3/classes4 互相依赖）
5. `ZygiskXposed` 按 LSPlant 契约实现 hooker object / callback Method；同方法多钩子链
   （`MultiHook`，修掉 `ad_probe`/`rm_adconfig`、`rc4_probe`/`sign_observer` 等重复 Hook 失败）；
   backup 按实例/静态正确 `invoke`
6. `VMRuntime.setHiddenApiExemptions(["L"])`（`ExitGuard` 从 4 条恢复 5 条）
7. LSPlant 成功时跳过 ArtMethod 硬桩；失败才退回 9 个硬桩（仅视频讲解门控）
8. Zygisk 专用 `kdkit.apk` 用 `-Pkdkit.zygiskApi=true` 内嵌 `libxposed.api`；
   普通发布 APK 保持 `compileOnly`（否则 LSPosed/Vector/LSPatch 拒绝加载：
   `The Xposed API classes are compiled into io.github.xalor888.kdkit`）

## 5. 未覆盖 / 限制

- 只测了 **Magisk 30.7 内置 Zygisk**；KernelSU + ZygiskNext / ReZygisk、KernelSU Next 内置 Zygisk
  未在真机复测（模块是标准 Zygisk API v5 模块，理论上等价，但未实测）。
- 只提供 `arm64-v8a` loader；32 位 ABI 未打包。
- 冷启动注入较慢（loader 加载 4 个 dex + LSPlant 初始化约 1.5~3s）：实测宿主首屏展示前钩子已装好，
  开屏/广告位/推广拦截正常；极早期 `Application.onCreate` 内的一次性调用可能来不及拦，属于已知时序边界。
- 独立 KdKit 设置应用在 Zygisk 模式下未单独点 UI（推送协议用 adb 模拟相同 Intent extra 验证）。
- `ZygiskXposed.getInvoker` / `hookClassInitializer` / `replaceHook` 未实现（当前功能未用到）。
- `module/zygisk/README.md` 旧文里 2026-12-20 的「54 功能已跑通」当时并不属实（HookCore 未启动、
  API 未打包）；2.0.5 才是真正跑通，README 已重写。

## CI 发布产物复验（2.0.5）

- 从个人仓库 Release `77-2.0.5` 下载 CI 产物 `KdKit-zygisk-2.0.5.zip`
  （sha256 `c66f002cc12e02f8b3d7faa0ec2f8e378868a2ebb98f99dc7f99104ea0338844`），解包推入
  `/data/adb/modules/kdkit_zygisk` 后重启，设备内文件 sha256 与 zip 一致。
- 冷启动 7.14.0（`logcat-7140-ci-zip-cold.txt`）：`HostMap fp side=SEVEN140 ok=41 mismatch=0 missing=0`、
  `HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped`、
  `VipPromo` 拦截会员推广、`blocked ad slot read: di.a.d(501)`、`config loaded from host prefs: 2 key(s)`，
  进程存活、`MainActivity` 置顶。
