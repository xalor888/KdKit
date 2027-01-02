# 2.0.7（快对 7.14.2 / 1930）四项反馈修复实测证据（2027-01-02）

本轮针对用户复测反馈的四个问题逐条实测：**修复后有真机/模拟器证据才往下走，且三项部署通道都跑过**。

## 一、设置入口：不再乱弹免 root 原生页，且各模式开关真正生效

### 实测中额外抓到的一个关键宿主坑（2.0.1 起“startActivity 不抛异常”的真正根因）

在 `CommonCacheHybridActivity` 上调 `ctx.startActivity` 启动不存在的模块包时，**宿主基类**
`com.zuoyebang.page.activity.BaseCacheHybridActivity.startActivityForResult` 在字段 `m0.blockStartActivityException=true` 时，
会在内部 `catch (ActivityNotFoundException) { printStackTrace() }` 然后正常 `return void`（7.14.2 smali 逐行核对，StackTrace 也确证它）。
结果：我们的 `try/catch` 根本没拿到异常，直接往下打印“launched”，页面却停原地。

2.0.7 改为：**默认通过 `applicationContext.startActivity`（带 `FLAG_ACTIVITY_NEW_TASK`）启动 `MainActivity`**，
走 `ContextImpl` 绕过该 Activity 重写方法，`ActivityNotFoundException` 100% 抛给我们的 `catch`；
Context 的 user 不变，所以启动的仍是**当前用户/分身用户**里的模块应用，不会跨用户跳去主空间。

### A. LSPatch（`emulator-5556` / kd3，无 Magisk，登录态保留）

| 场景 | 实测结果 | 证据 |
|---|---|---|
| 同用户已装独立 `KdKit-2.0.7.apk` | 点「KdKit 模块设置」→ 直接打开 `io.github.xalor888.kdkit/dev.xalor.kdkit.ui.MainActivity`（Mochi 界面，`v2.0.7`，自动跳过 OOBE 新手引导），健康卡绿色显示 `内置 Provider 通道就绪 · 宿主自动同步` | `lspatch_open_mainactivity.png`、`lspatch_mainactivity_health_ok.png` |
| 在 `MainActivity` 里拨开关 | 1 秒与 4 秒后 `mCurrentFocus` **仍是 `MainActivity`**（不再 800ms 后跳回快对）；宿主日志 `config pulled from provider: 1 changed`，`kdkit_host.xml` 写入新值，gates 同步刷新 | `lspatch_logcat.txt` |
| 批量「推荐配置」+ 后台冻结解冻 | 从设置 App 切回快对后，宿主轮询线程立即解冻拉取：`config pulled from provider: 55 changed, 55 total`；对比模块端 `kdkit.xml` 与宿主端 `kdkit_host.xml`：**55 键、缺键 0、值差异 0**（`diffs: {}`） | `kdkit_app_prefs_55keys.xml`、`kdkit_host_prefs_55keys.xml` |
| 卸载独立 KdKit（纯单包 LSPatch） | `applicationContext.startActivity` 抛 `ActivityNotFoundException` → 日志 `SettingsEntry: MainActivity start failed: ActivityNotFoundException...` → 回退弹出宿主内置 `KdKit 2.0.7` 对话框（`恢复推荐配置` 可见） | `lspatch_singlepkg_inapp_dialog.png` |

### B. Zygisk（`emulator-5558` / kd2，Magisk 30.7 内置 Zygisk，官方签名 7.14.2，未用 LSPatch）

产物：`KdKit-zygisk-2.0.7.zip`（内嵌 `-Pkdkit.zygiskApi=true` 版本 APK + `arm64-v8a.so` loader）。

- 冷启动审计：
  - `Hooks.iface = ZygiskXposed`
  - `HostMap fp side=BETA62413 ok=41 mismatch=0 missing=0`
  - `config channel=EMBEDDED_LOCAL (framework=KdKit Zygisk)`
  - `HookCore audit: ready 53/53 features, hooks 196 ok / 0 failed / 0 skipped`
- 设置入口：点击后打开 `io.github.xalor888.kdkit/dev.xalor.kdkit.ui.MainActivity`（`zygisk_settings_mainactivity.png`，同 `evidence/zygisk-207/`）。
- 拨开关：4 秒后焦点仍在 `MainActivity`，日志 `publisher: 开关已写入本地，宿主通过 Provider 拉取` → 宿主 `[KdKit] config pulled from provider: 1 changed` → gates 更新。

### C. Vector 2.2 框架模块模式（`emulator-5558` / kd2，libxposed API 102 守护进程，对应 LSPosed 类框架路径）

- 注入与通道：`module loaded (api=102, framework=Vector 2.2)`、`config channel=FRAMEWORK_REMOTE (framework=Vector) prefs=0 key(s)`（冷启动远程 0 键也装上了 remote reader），`HookCore audit: ready 53/53 features, hooks 196 ok / 0 failed / 0 skipped`。
- 设置入口：打开 `MainActivity`（Mochi 界面），健康卡显示 `配置通道正常 · 远程配置 N 项 · Vector 2.2`（`../evidence/vector-207/vector_entry_mainactivity.png`）。
- 开关同步：在 `MainActivity` 把「开屏广告」拨为关 → Vector `modules_config.db` 的 `configs` 表写入 `('io.github.xalor888.kdkit', 0, 'kdkit', 'rm_splash', <java.lang.Boolean false>)`；`am force-stop` 冷重启宿主后 `config channel=FRAMEWORK_REMOTE prefs=1 key(s)`，`HookCore gates` 里 **`rm_splash` 出现在 `gates off` 列表**，`effective-on=21 effective-off=30`。日志见 `../evidence/vector-207/`。

## 二、视频讲解下载：有下载按钮、抓真实流、结果如实报

- **下载按钮真实存在**：在播放器 `DecorView` 右上角（顶栏下方）挂原生「下载视频」胶囊按钮（截图 `video_player_download_btn.png`，`uiautomator` 节点 `text="下载视频"`、包名 `com.kuaiduizuoye.scan`、坐标 `[2143,189][2353,272]`），播完显示「重新播放」后按钮仍在。
- **手动下载生效**：点按钮后写 `VEDL start manual https://...`，完成后写：
  `VEDL done 3/3 bytes=965944 dur=37s complete=true aes=true saved=true`。
- **文件可播且时长吻合**：`ffprobe` 拉回的 `/sdcard/Movies/KdKit/kdkit_1798853519555.ts`：
  - `Duration: 00:00:37.52`
  - `Video: h264 (High), yuv420p, 1920x1080, 20 fps` + `Audio: aac (LC), 48000 Hz, stereo`
  - 下载过程中还能弹出播放画面（`video_download_done_toast.png` 显示讲解内容 `(1)36+14×5=106`）。
- **非会员试看片源实锤**：解答页卡片写 `视频时长: 01:49`（109 秒），但服务端给非会员下发的 m3u8 只有 **3 段 / 约 37.5 秒（带 `#EXT-X-ENDLIST`）**。这就是「非 VIP 拿不到完整视频」的铁证——不是客户端没下全，是服务端只发试看片源。
- **设置页「打开相册下载目录」修好**：详情弹窗点击后真实拉起 Google Photos，首屏直接能看到 **`KdKit` 相册和已下载视频**（`open_album_result.png`）；详情里还有 `播放时自动下载` 子选项（默认关）。

## 三、解答页视频讲解悬浮窗 + 文案

- 新增「禁用视频悬浮窗」（`video_floating_off`，默认开，内容与会员组）与「视频讲解下载」的新文案（截图 `content_group_rows_verify.png`）：
  - `视频讲解`：**跳过试看暂停与蒙层；非会员多为试看片源**
  - `视频讲解下载`：**在播放页点下载按钮保存视频到相册**
  - `禁用视频悬浮窗`：**关掉解答页浮动视频小窗，避免遮挡解析**
- `GATE2_JS` 改为只在 `10% 门点` 附近 `1.2s` 窄带内且元素可见时跳过 `pause()`，越过窄带（用户手动暂停/播完）或元素 `display:none`（关闭悬浮窗）时原 `pause()` 立即执行；`check_vexplain_gate2.mjs` 13 项场景全过。
- `MiuixSettings` 底部写死的「适配快对 7.13.2」改为动态读取 `HostVersion.BASELINE_VERSION_NAME`（7.14.2）。

## 四、打包附带修复：Gradle 缓存串包

发现 `-Pkdkit.zygiskApi=true` 未被声明为 Gradle 任务输入，切换该参数构建会命中同一个构建缓存，把「内嵌 `XposedInterface` 的 Zygisk 版 APK」返回给普通 `assembleRelease`（LSPatch/LSPosed 会拒绝加载这种包）。
已在 `build.gradle.kts` 的 release `buildType` 加 `buildConfigField("boolean", "EMBED_XPOSED_API", zygiskApiProp.toString())` 将参数变成编译输入。
用 DEX `class_defs` 表精确验证四种产物：

| 产物 | `class_defs` 定义 `XposedInterface` |
|---|---|
| 普通 `KdKit-2.0.7.apk`（Zygisk 构建之后再构建的普通包） | **False（干净）** |
| `KdKit-zygisk-2.0.7.zip` 内嵌 `kdkit.apk` | **True（内嵌 API）** |
| 已发布 CI `KdKit-2.0.6.apk` | False |
| 已发布 CI Zygisk 2.0.6 `kdkit.apk` | True |


