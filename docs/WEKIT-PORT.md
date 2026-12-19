# WeKit 移植方案（给 lead 执行）

配套文档：`docs/WEKIT-STUDY.md`（事实与 file:line 证据）。本文只给动作，不复述依据。

前置事实：KdKit 当前 `versionCode 64` / `1.6.5`，UI 栈是 Mochi `0.3.0`，**不依赖 material3**（`KdKit:app/build.gradle.kts:137-140`）。WeKit 是 GPL-3.0，KdKit 是 MIT。先读第 4 节再动手。

---

## 0. 三条结论

1. **Zygisk 路径值得做，且改动面比预想小**。KdKit 只有一处接触框架 API（`hook/Bridge.kt:113-130`），把它抽成一个后端接口，Zygisk 版本只需再实现一个类；`Xp.kt` 与 52 个功能一行不改。
2. **免 root 内置模块技术可行、工程不可行**。API 面只有 6 个成员，写兼容层是两三天的事；卡住的是宿主重签名与快对的完整性校验，以及 LSPlant 那套引擎的许可与体量。判定为「不做，留档」。
3. **UI 不要引 miuix-nav**。它在本机 Gradle 缓存里不存在（只有 0.9.3 的其它模块），而 KdKit 已有 Mochi 的玻璃底栏。用 Compose 原生 Pager 加 `PredictiveBackHandler` 复刻 WeKit 的五个切换机制即可，依赖全部已在当前版本里（已核对 `activity-compose-1.13.0` 与 `activity-1.13.0` 的 AAR 内确实有 `PredictiveBackHandlerKt` 与 `BackEventCompat`）。

---

## 1. Zygisk 注入路径

### 1.1 目录结构（新增）

```
module/zygisk/
  native/
    Cargo.toml           crate kdkit-zygisk，lib kdkit_zygisk，crate-type ["cdylib"]
    build.rs
    src/lib.rs           两个 extern "C" 入口
    src/zygisk.rs        ApiTable / ModuleAbi / AppSpecializeArgs（Zygisk v4 ABI）
    src/lifecycle.rs     pre/post 四个回调
    src/apk.rs           有界 multidex 读取
    src/payload.rs       内容寻址 APK 发布 + InMemoryDexClassLoader
    src/companion.rs     白名单查询
    src/protocol.rs      裸字节帧编解码
    src/natives.rs       给 Kotlin 入口注册 JNI
    src/hook.rs          可替换的 hook 后端（见 1.6 第 3 步）
  template/
    module.prop  customize.sh  config.sh  action.sh  uninstall.sh  sepolicy.rule
    webroot/index.html  webroot/js/*  webroot/css/*
    META-INF/com/google/android/update-binary
    META-INF/com/google/android/updater-script
  scripts/install_module.sh
```

产物：`lib/arm64-v8a/libkdkit_zygisk.so`（进模块 ZIP 的 `zygisk/` 前改名成 `zygisk/arm64-v8a.so`）。

### 1.2 是否复用 KdKit 现有 APK 作为模块载体

两个选项，建议 B。

- 选项 A：双格式 APK，照 WeKit 的做法把模块文件塞进 `variant.sources.resources`，APK 改名 `.zip` 即模块，`module.apk` 就是整个设置应用。
  - 优点：只有一个已签名文件，版本永不串。
  - 缺点：KdKit 的 APK 走 LSPosed 仓库分发（`docs/lsposed-submission.md` 已在），会让每个下载者都持有一个可装的 root 模块，误装概率高；且 `module.apk` 会完整复制到宿主私有目录。
- 选项 B：独立模块 ZIP，ZIP 里只放 `classes.dex`（模块代码，R8 后约几 MB）、`lib/arm64-v8a/libkdkit_zygisk.so`、模板文件。宿主侧不需要 `module.apk`，直接从 ZIP 解出的 dex 走 `InMemoryDexClassLoader`。
  - 缺点：两个产物，需要在 CI 里对齐 `versionCode`。
  - 缓解：把版本一致性做成构建期断言（见 5.2）。

### 1.3 native 入口签名

必须与 Zygisk 官方头文件逐字段一致，`api_version` 是 C `long`（指针宽度），不是 int。两个导出符号：

```rust
#[unsafe(no_mangle)]
pub unsafe extern "C" fn zygisk_module_entry(table: *mut ApiTable, env: *mut RawJNIEnv);

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zygisk_companion_entry(sock: c_int);
```

四个回调里 `pre_server` 与 `post_server` 一律 `set_option(DLCLOSE_MODULE_LIBRARY)`，不注入 system_server。

### 1.4 dex 加载与 Kotlin 入口调用

宿主侧不落 APK 的版本（选项 B）走这条：

1. `preAppSpecialize`：校验 `nice_name` 非空且长度不超过 255、`app_data_dir` 非空；向 companion 问白名单；拿到 `get_module_dir()` 的 fd 并存下。
2. `postAppSpecialize`：`openat(dirfd, "classes.dex", O_RDONLY|O_CLOEXEC|O_NOFOLLOW)` 读入内存（上限按 64 MiB），或者 `openat(dirfd, "module.dex")`。
3. `NewDirectByteBuffer` 包成 `ByteBuffer[]`，反射构造 `dalvik/system/InMemoryDexClassLoader(ByteBuffer[], ClassLoader)`，parent 用 `ClassLoader.getSystemClassLoader()`。
4. 调 Kotlin 入口 `dev.xalor.kdkit.entry.zygisk.KdZygiskEntry.init(processName: String, dataDir: String, dexDir: String)`。

Kotlin 侧必须照 WeKit 的两段式等 ClassLoader，不能直接用 `getSystemClassLoader()`：

- 先 hook `android.app.LoadedApk#createAppFactory(ApplicationInfo, ClassLoader)`，在 after 里取返回值
- 再 hook `AppComponentFactory#instantiateClassLoader(ClassLoader, ApplicationInfo)`，用它的**返回值**当宿主 ClassLoader
- 拿到后才 `KdConfig.attachApp(appInfo)`、`Xp.classLoader = finalClassLoader`、`HookCore.start(...)`
- 两次 hook 都用 `priority = 10000`（高优先级先看到结果），并对 `appInfo.packageName` 做二次校验

这条 Kotlin 函数的签名建议固定为：

```kotlin
@Keep @JvmStatic
fun init(processName: String, dataDir: String, dexDir: String)
```

并在 `natives.rs` 里注册 `nativeInitialize(): Boolean` 等 2 到 4 个方法（不要照抄 WeKit 的 8 个，Telegram 那几个与 KdKit 无关）。

### 1.5 进程与用户过滤

配置文件 `/data/adb/kdkit/injection-targets.tsv`，三列：`userId<TAB>packageName<TAB>enabled`，首两行注释头。

- companion 侧匹配规则直接照 WeKit 的：`user_id = uid / 100000`；只认 `enabled == "1"`；包名只认 `com.kuaiduizuoye.scan`；`process_name` 等于包名或以 `包名:` 开头即命中。
- 设置侧写文件走「临时文件 + `umask 077` + chmod 600 + rename」，加 mkdir 锁；不要用 `flock`。
- 只暴露一个开关粒度：整个宿主的所有进程。KdKit 的功能目前没有 per-process 维度（`KdEntry.kt:46-50` 只判包名），不要凭空加。

### 1.6 与 LSPosed 共存

硬规则：同一个宿主实例只能有一条注入路径生效。

- KdKit 现在的入口判定就是 `Hooks.iface == null`（`hook/Bridge.kt:81-83`），天然互斥。Zygisk 路径启动时先确认 `Hooks.iface` 为空再赋值；非空就整条链路放弃并记一行日志。
- 模块自身的 `META-INF/xposed/*` 保持不动，LSPosed 侧行为不变。
- WebUI 里两处都要写清「不要同时启用」，并在 Zygisk 侧启动日志打一行 `injection path: zygisk`，LSPosed 侧打 `injection path: libxposed`，真机排障时一眼可辨。
- 已知冲突面：两条路径都会加载模块 dex 到同一个进程。若用户同时装了两边，`InMemoryDexClassLoader` 会造出两份同名类，`instanceof` 判断会失效。所以互斥判断必须在**加载 dex 之前**（`preAppSpecialize` 阶段就能判：读 `/proc/self/maps` 找 `lspd` 不现实，正确做法是让 companion 读一个「上次由谁注入」的标记文件，或干脆只信 `Hooks.iface`）。

### 1.7 实施步骤

第 1 步（0.5 天）：抽后端接口，不改行为。

- 新增 `hook/KdHookBackend.kt`：`interface KdHookBackend { fun hook(m: Executable): Handle; fun log(level: Int, msg: String) }`，`Handle` 提供 `unhook()` 与 `setExceptionMode(mode)`、`intercept(block)`。
- 改 `hook/Bridge.kt:113-130`，把 `XposedInterface` 换成 `KdHookBackend`。这是唯一动到现有调用链的地方。
- 新增 `hook/LibxposedBackend.kt`，包住 `XposedInterface`（逻辑与现在 `Bridge.hookMethod` 的函数体一一对应）。
- 验收：JVM 单测 `BridgeTest` 用假 backend 跑通 before/after/result/throwable 四条路径；现有 `GateOffStopsCallbackTest`、`HookHandlesTest` 全绿。

第 2 步（1 天）：Zygisk native 骨架，先不装钩子。

- 建 `module/zygisk/`，搬 ABI 结构体、protocol、companion、apk 读取、payload 发布、lifecycle 的骨架。
- `lifecycle.rs` 的 `postAppSpecialize` 只做：建 ClassLoader、调 `KdZygiskEntry.init`、打印进程名。
- 验收：真机 logcat 出现 `KdKit zygisk: pre OK for <proc>` 与 `init` 返回；`HookCore.start` 打印出 host classLoader 非空。

第 3 步（2 到 4 天，最大不确定性）：hook 引擎。

- 在 `src/hook.rs` 留出 `KdHookBackend` 的 native 侧，具体实现二选一：
  - 3a：LSPlant，自己实现 `InitInfo` 需要的 `inline_hooker`、`inline_unhooker`、`art_symbol_resolver`。这是 WeKit 走过的路（约 1600 行 Rust：`inline_hook/` 963 行加 `art/elf.rs` 632 行），工作量与风险都在 ART 版本兼容。
  - 3b：换用现成 ARM64 inline hook 库（ShadowHook / xDL 一类）加 LSPlant，省掉 `elf.rs` 与 `inline_hook/`，但要自己做符号解析与页权限。
- 判据：先在**单一 ABI、单一 ART 版本**上把「hook 一个宿主方法并改返回值」跑通，再谈功能。
- 若第 3 步两周内不收敛，退回选项：Zygisk 只做**加载与配置**，hook 引擎复用 LSPosed（此时两条路径并存于同一模块，但只有 LSPosed 提供 hook）。这仍比现在多了「不依赖 LSPosed 的配置通道」这一半价值，可作为止损点。

第 4 步（1 天）：设置侧与打包。

- 新增 `module/app/src/main/java/dev/xalor/kdkit/ui/ZygiskTargetsPage.kt`：一张卡，一个开关（本机是否启用 Zygisk 注入），显示 `/adb/kdkit` 下 targets 文件是否存在。
- 写 targets 的动作需要 root：通过 `libsu` 或直接不支持，只在 WebUI 里给。**不要**在设置应用里申请 root。
- 新增 `module/zygisk/scripts/build.sh`：`cargo build --release --target aarch64-linux-android` 到 `zygisk/arm64-v8a.so`，再 zip 成模板。

### 1.8 验证方法

可脚本化，按顺序：

1. `unzip -l kdkit-zygisk.zip` 必须含 `module.prop`、`customize.sh`、`zygisk/arm64-v8a.so`、`classes.dex`、`META-INF/com/google/android/update-binary`。
2. `readelf -sW zygisk/arm64-v8a.so | grep -E "zygisk_(module|companion)_entry"` 两个符号都在，且是 `FUNC GLOBAL`。
3. 装模块 + 重启，`cat /data/adb/kdkit/injection-targets.tsv` 首两行是注释头。
4. 打开宿主，`logcat -s KdKit | grep -E "zygisk|HookCore start"`：应出现进程名、`host classLoader=dalvik.system.PathClassLoader`（不是 `BootClassLoader`，出现后者说明第 1.4 节的两段 hook 没生效）。
5. `adb shell cat /proc/<host pid>/maps | grep kdkit_zygisk`：loader 在该进程里。
6. 功能侧：`HookAudit` 的汇总行应指出装了 N 条钩子，与 LSPosed 路径同进程对比条数相等（差值是回归）。
7. 反例：把 targets 改成 `enabled=0`，重启宿主，上述日志全部消失。
8. 共存反例：同时开 LSPosed 与该模块，只允许一条路径的日志出现，且功能不重复执行（用一个只在回调里打印的探针功能验）。

---

## 2. 免 root 内置模块（结论：不做）

### 2.1 需要实现的最小 API 集合

依据 STUDY 的 B.4 统计，KdKit 只用到这 6 个成员，全部集中在 `hook/Bridge.kt:113-183`：

- `hook(Executable)` 返回 builder
- `builder.setExceptionMode(PROTECTIVE / PASSTHROUGH)`
- `builder.intercept(Hooker)`
- `Hooker.intercept(Chain): Any?`
- `Chain` 的 `args`、`thisObject`、`executable`、`proceed()`、`proceed(args)`
- `HookHandle.unhook()`
- 外加 `log(int, String, String)`

不需要 `getInvoker`、`invokeOriginalMethod`、`newInstanceOrigin`、`deoptimize`、`getInvoker`、`getRemotePreferences`（宿主侧那 1 处已有 null 回退）。

写法上不要伪造 `io.github.libxposed.api` 包名去顶替框架类。正确做法是第 1.7 节第 1 步的 `KdHookBackend` 接口：框架侧一个实现，内置侧一个实现，`Bridge` 只认接口。这样内置版根本不带 libxposed 的类，`getRemotePreferences` 换成宿主进程内的本地 `SharedPreferences`（`KdConfigBridge.installHostReader()` 的失败分支已有，`KdConfigBridge.kt:95-105`），设置侧去掉 `XposedServiceHelper`（`KdConfigBridge.kt:150-160`）。

### 2.2 引擎依赖

- LSPlant 本体需要 `art_symbol_resolver`（找不到 ART 隐藏符号就初始化失败）、`inline_hooker`、`inline_unhooker`。前一个就是 WeKit 写的 632 行 ELF 解析，后两个是 963 行 AArch64 补丁器。没有这三样，LSPlant 一行都跑不起来。
- LSPlant 是 LGPL-3.0，静态链进 APK 会触发 LGPL 的「可替换」义务讨论（这一点需要法务口径，本文不结论）。
- 内置方案还要处理「谁提供 `Application` 之前的 hook 时机」，因为没法再靠框架的 `handleLoadPackage`。

### 2.3 签名与重打包

- 内置意味着把 hook 代码塞进快对 APK 并重新签名。快对签名一变，任何 `signatures` 校验、`PackageManager` 自校验、服务端设备指纹都会失配。
- KdKit 已有 `features/host/AntiDetect.kt` 在做「把模块从包列表里藏掉」这类反向工作，说明宿主确实会查。重打包正好把这块风险从「模块可见」升级成「APK 不可信」，方向相反。
- 升级路径也断了：快对每次发版都要人工合入并重签，用户要卸载原版（丢数据）或共存两个包名。

### 2.4 判定与替代

判定：不投入。留三份产出即可——第 2.1 节的接口（本来就为 Zygisk 服务）、第 2.2 节的工作量估算、第 2.3 节的风险记录。

如果目标其实是「用户不想装 LSPosed」，更便宜的路径是 Zygisk（第 1 节），它拿到的是同样的「不依赖 LSPosed」，且不碰宿主签名。

---

## 3. UI：WeKit 式切换

### 3.1 现状约束（决定方案）

- KdKit 的标签切换是状态索引：`rememberMochiTabScaffoldState(0)` 加 `tabState.select(1)`（`KdKit:ui/SettingsScreen.kt:97`、`:153`），**没有转场、没有手势、没有返回栈**。
- 页面之上的「关于页」用的是布尔量加 `BackHandler`（`KdKit:ui/MainActivity.kt:61`、`:81`、`:90`），也没有转场。
- 不依赖 material3，所以 WeKit 那套 `MaterialTheme.colorScheme` 驱动的效果层不能照抄（会拖进 material3）。
- `android:enableOnBackInvokedCallback="true"` 已经在清单里（`KdKit:app/src/main/AndroidManifest.xml:14`），预测性返回的前提具备。

### 3.2 要加的组件

全部用 Compose 原生，零新依赖：

1. `ui/nav/KdNavigator.kt`：栈容器。`ArrayDeque<KdRoute>` 加 `push/pop/replace/popUntil`，pop 做 100 ms 防抖，push 忽略重复栈顶。加 `staticCompositionLocalOf`。
2. `ui/nav/KdRoute.kt`：`sealed interface KdRoute`，至少 `Tabs`、`Group(id)`、`About`、`Detail(featureId)`。
3. `ui/nav/KdTransition.kt`：手写 `updateTransition` 或 `AnimatedContent` 的 `transitionSpec`，复刻 STUDY 里那五个机制：
   - push 与 pop 用不同 spec（450 ms，两段贝塞尔 `FastOutExtraSlowIn`）
   - 位移 96 dp 横向漂移，透明度延迟淡入（offset 50 ms 起，83 ms 完成）
   - 只裁前缘圆角（`RoundedCornerShape(topStart/bottomStart)`），不裁四角
   - 缩放不低于 0.9，位移与缩放都 round 到整像素
4. `ui/nav/KdPredictiveBack.kt`：`PredictiveBackHandler { progress -> ... }` 驱动同一套 `graphicsLayer` 参数，`progress` 到 1 才真正抛栈，取消则回弹。这是 WeKit 用 miuix-nav 的 `predictivePop` 换来的能力，Compose 侧等价物就是它。
5. `ui/TabsPager.kt`：`HorizontalPager` 加底栏联动。**复用现有 Mochi 玻璃底栏**（`MochiTabScaffold`），把 `onSelect` 从 `tabState.select` 改成 `scope.launch { pagerState.animateScrollToPage(i) }`，`selectedIndex` 从 `pagerState.targetPage` 读（不是 `currentPage`，否则拖动中底栏不跟）。

### 3.3 要改的文件

- 修改 `ui/SettingsScreen.kt`：`MochiTabScaffold(items, state, onSelect, background) { index -> … }`（`:131-136`）里的 `index` 分支保留，但外层包一层 `HorizontalPager`，`onSelect` 改为滚 pager。**注意** Mochi 的 scaffold 是否允许 pager 在它内部横向滑动未验证，若冲突则改用「pager 在外、底栏自绘」的布局。
- 修改 `ui/MainActivity.kt:88-106` 的 `when` 分支：把布尔 `about` 换成 `KdNavigator` 的栈判断，`BackHandler` 换成 `PredictiveBackHandler`。
- 新增 5 个文件（见 3.2）。
- 不改 `ui/MochiUi.kt`、`ui/OobeFlow.kt`、`ui/theme/*`。

### 3.4 分三步

第 1 步（0.5 天）：只做转场，不动导航结构。把 `OobeFlow.kt:95` 的 `AnimatedContent` 参数抽成公共 `KdTransition` 的 spec，让引导页与设置页共用同一套时长与缓动。验收：进入 OOBE 到设置、设置到关于，两处动画观感一致。

第 2 步（1 天）：引入 `KdNavigator` 与 `KdRoute`，`about` 布尔量下掉。验收：返回键与返回手势都回上一级而不是退出；连点返回不会一次退两层。

第 3 步（1.5 天）：`HorizontalPager` 加底栏联动加 `PredictiveBackHandler`。验收：4 个 tab 可拖、可点、拖动中底栏图标立刻跟着变；转场过程中可以反悔（手势拖一半松手回原位）；转场期间页面仍可点击（对应 WeKit 的 `blockInputDuringTransition = false`）。

### 3.5 验证

- 手动：四 tab 互相拖、跨 tab 打开二级页再返回、手势返回拖到 30% 松手、连续快速返回 5 次。
- 观感量化：录屏后逐帧看，转场在 450 ms 上下、位移终点是 96 dp 的整数倍、没有半像素抖动（把 `graphicsLayer` 的 translationX 打日志，确认是整数）。
- 回归：`NavFilterTest`、`SettingsCopyTest` 这类现有 UI 单测不能红；`moduleVersion`、`healthTick` 的 `produceState`（`SettingsScreen.kt:110-115`）在 pager 下不能被重复触发。

---

## 4. 风险清单

按阻塞程度排序。

1. **许可冲突（最高）**。WeKit 是 GPL-3.0（`WeKit:LICENSE:1-3`），KdKit 是 MIT（`kuaidui-kit/LICENSE:1-3`）。想照搬的 UI 文件还带 `SPDX-License-Identifier: GPL-3.0-only` 与 `Copyright (C) 2025-2026 InstallerX Revived contributors` 头（例如 `WeKit:app/src/main/java/dev/ujhhgtg/wekit/ui/content/FloatingBottomBar.kt:1-2`、`ui/animation/predictiveback/AospNavTransition.kt:1-2`、`ui/content/animation/DampedDragAnimation.kt`）。其中 `FloatingBottomBar.kt` 又声明改编自 Apache-2.0 的 compose-miuix 示例。
   - 处置：**只搬机制不搬代码**。本文第 3 节与 STUDY 的 C 节写清了机制与参数，按描述重写，不复制源文件。若必须复用 WeKit 的 Rust 侧，要么接受整个 module 变 GPL-3.0，要么只借鉴算法后重写。
2. **hook 引擎是唯一真正的技术风险**。LSPlant 需要一套 ART 私有符号解析与 AArch64 补丁器，WeKit 用了约 1600 行 Rust 才稳定，且明确写着「不是任意并发热补丁 API」（`WeKit:wekit-zygisk/README.md:125-130`）。没有第二套现成方案能直接替换。
3. **宿主完整性校验方向相反**。KdKit 的 `AntiDetect` 在把模块藏起来；重打包宿主会让 APK 自己不可信，两者不能同时成立。见 2.3。
4. **双产物版本错配**。选项 B 下 ZIP 与 APK 各自升级，用户可能装到「新设置页配旧 loader」。缓解：loader 启动时把自身 `versionCode` 写进日志，设置页读 `module.prop` 对比并显红。
5. **Mochi 与 pager 的手势冲突**。Mochi 的 `MochiTabScaffold` 是否有自己的横向手势未验证（只有 AAR 类名，无源码）。若冲突，退回「底栏独立于 pager」的布局，成本加 0.5 天。
6. **miuix-nav 不可用**。本机 Gradle 缓存没有 `miuix-nav-android`，离线构建会失败。这也是第 0 节不建议引入的原因之一。
7. **Rust `panic = "abort"`**。若照抄 WeKit 的 Cargo 配置，Rust panic 会 abort 宿主进程。KdKit 的 zygisk crate 建议单独写 profile，至少在 `postAppSpecialize` 全路径加 `catch_unwind` 兜底。
8. **反检测名单要同步**。Zygisk 落地后宿主 `maps` 里会多出 `libkdkit_zygisk.so` 与模块 dex 的 vdex/oat 痕迹，若 KdKit 自己要藏，得把新符号补进 `AntiDetect` 的路径表；否则「藏 LSPosed 却露 Zygisk」是自相矛盾的检测面。

---

## 5. 验收清单

### 5.1 一次性人工验收（发版前）

1. 冷启动宿主，`logcat -s KdKit` 里 `injection path` 只有一条。
2. `HookAudit` 汇总行的钩子数与上一版 LSPosed 路径逐项相等。
3. 关掉 targets 后进程里没有 `libkdkit_zygisk.so`。
4. 同装 LSPosed 加模块，功能不重复执行。
5. 设置页四个 tab 全部可拖可点，返回手势拖一半能回弹。

### 5.2 可脚本化断言

- `module/scripts/check_zygisk_zip.py`（新增）：校验 ZIP 条目清单、`module.prop` 的 `versionCode` 与 `module/app/build.gradle.kts:37` 一致、`.so` 导出两个符号。
- `module/scripts/check_no_gpl_copy.py`（新增）：扫描新引入的文件里是否出现 `SPDX-License-Identifier: GPL-3.0-only`，以及是否与 WeKit 源文件有超过 20 行的连续相同片段。这条是为了防第 4 节第 1 项。
- 现有门禁不动：`check_feature_parity.py`、`check_hook_targets.py`、`check_hook_gate_predicate.py` 必须继续全绿。

### 5.3 需要真机才能判的

- `get_module_dir` 在 `preAppSpecialize` 阶段是否稳定可用（STUDY 的 A.6 是从调用点推断，未在设备上确认）。
- 各 Root 管理器是否接受「loader 未变则热安装」。
- 快对是否读取自身签名做校验（决定第 2 节结论是否还有翻案空间）。

---

## 6. 文件清单

新增：

```
module/zygisk/                                  见 1.1
module/app/src/main/java/dev/xalor/kdkit/hook/KdHookBackend.kt
module/app/src/main/java/dev/xalor/kdkit/hook/LibxposedBackend.kt
module/app/src/main/java/dev/xalor/kdkit/entry/zygisk/KdZygiskEntry.kt
module/app/src/main/java/dev/xalor/kdkit/ui/nav/KdNavigator.kt
module/app/src/main/java/dev/xalor/kdkit/ui/nav/KdRoute.kt
module/app/src/main/java/dev/xalor/kdkit/ui/nav/KdTransition.kt
module/app/src/main/java/dev/xalor/kdkit/ui/nav/KdPredictiveBack.kt
module/app/src/main/java/dev/xalor/kdkit/ui/TabsPager.kt
module/scripts/check_zygisk_zip.py
module/scripts/check_no_gpl_copy.py
```

修改：

```
module/app/src/main/java/dev/xalor/kdkit/hook/Bridge.kt      第 113-130 行换成后端接口
module/app/src/main/java/dev/xalor/kdkit/ui/SettingsScreen.kt 第 131-136 行接 pager
module/app/src/main/java/dev/xalor/kdkit/ui/MainActivity.kt   第 81、88-106 行换成栈 + 预测性返回
module/app/build.gradle.kts                                  如需新 source set
module/native/build.sh                                       增加 zygisk 交叉编译分支
```

不动：

```
module/app/src/main/java/dev/xalor/kdkit/util/Xp.kt
module/app/src/main/java/dev/xalor/kdkit/features/**（52 个功能）
module/app/src/main/java/dev/xalor/kdkit/config/**
module/app/src/main/resources/META-INF/xposed/**
```
