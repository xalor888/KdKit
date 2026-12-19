# WeKit 研究报告（只读）

取证日期 2026-12-19。只读：未改 WeKit，未改 kuaidui-kit 代码，未跑 adb/模拟器。

路径约定（后文所有 `:行号` 都是相对下列根目录）：

- `WeKit:` 指 `/Users/xalor/Documents/WeKit`
- `KdKit:` 指 `/Users/xalor/Documents/kuaidui-kit/module`
- `RE:` 指 `/Users/xalor/Documents/wekit-re`

行号取证方式：`cat -n` / `grep -n` / `sed -n`。凡本机无法确认的（子模块未 checkout、需要设备、需要联网解析依赖）在文中标「未验证」，末尾附录汇总。

基线版本：

- WeKit 仓库 HEAD `b51532bf`（本机 `git rev-parse HEAD` 取值）。LSPlant 的 gitlink 是 `d8b5d1dbb664abc606644036822e4bb64547edf6`（`git ls-tree HEAD third_party/` 输出；`.gitmodules:14-16` 只声明 path 与 url），与 `WeKit:wekit-zygisk/README.md:108` 写明的同一 hash 一致。`third_party/lsplant` 目录本机为空，子模块未 checkout
- WeKit UI 依赖 Miuix `0.9.4-rc01`（`WeKit:gradle/libs.versions.toml:33`、`:89-91`）
- KdKit `versionCode 64` / `1.6.5`（`KdKit:app/build.gradle.kts:37-38`），UI 依赖 Mochi `0.3.0`（`KdKit:app/build.gradle.kts:140`）

---

## A. Zygisk 模块

### A.1 构建产物

- 原生 loader 是 Rust cdylib：crate 名 `wekit-zygisk`，库名 `wekit_zygisk`（`WeKit:wekit-zygisk/native/Cargo.toml:2`、`:7-9`）。产物 `libwekit_zygisk.so`。
- 另有宿主侧 native 库 `libwekit_native.so`，来自 `app/src/main/rust/wekit-native/`（`WeKit:Cargo.toml:2` 的 workspace 成员表）。
- 构建入口是自研 xtask，不是纯 Gradle：`build_zygisk_native`（`WeKit:xtask/src/main.rs:893`），strip 结果缓存到 `target/zygisk/<abi>`（`:947`），符号包可选输出到 `target/zygisk-symbols/`（`:981-989`）。
- 关键事实：**没有独立的模块 ZIP**。每个 APK 自身也是 Zygisk 模块 ZIP，改扩展名即安装（`WeKit:wekit-zygisk/README.md:27-37`、`:80-84`）。设备侧 `.zip` 与 APK 字节完全相同（同处 `:80-84`）。
- 模块文件怎么进 APK 根目录：Gradle 任务 `GenerateZygiskResourcesTask` 把 `wekit-zygisk/template` 渲染到 `build/generated/zygiskResources/<variant>`，再挂到 `variant.sources.resources`（`WeKit:app/build.gradle.kts:191-204`）。`sources.resources` 是 Java 资源语义，落在 APK 根，不是 `res/`。同一事实的旁证：`app/src/standard/resources/META-INF/xposed/module.prop` 就在 `resources/` 下（`WeKit:app/build.gradle.kts:149` 的 `resources.merges` 也按根路径匹配）。
- 模板变量替换只作用于 `module.prop`（`WeKit:buildSrc/src/main/kotlin/GenerateZygiskResourcesTask.kt:33-37`），换 `@VERSION_CODE@`、`@VERSION_NAME@`、`@VARIANT@`。
- 产物自检：`validate_module_apk` 要求 9 个条目非空，缺任一就判「不是双格式 APK」（`WeKit:xtask/src/main.rs:994-1019`）。清单是 `AndroidManifest.xml`、`classes.dex`、`resources.arsc`、`module.prop`、`customize.sh`、`META-INF/com/google/android/update-binary`、`META-INF/com/google/android/updater-script`、`lib/arm64-v8a/libwekit_zygisk.so`、`lib/arm64-v8a/libwekit_native.so`。

### A.2 模块 ZIP 布局与安装后目录

APK 内（即 ZIP 内）根目录条目：

- `module.prop`、`customize.sh`、`uninstall.sh`、`sepolicy.rule`、`config.sh`、`action.sh`
- `webroot/index.html`、`webroot/css/app.css`、`webroot/js/bridge.js`、`webroot/js/app.js`、`webroot/js/kernelsu.js`
- `META-INF/com/google/android/update-binary`、`META-INF/com/google/android/updater-script`
- `AndroidManifest.xml`、`classes.dex`、`resources.arsc`
- `lib/arm64-v8a/libwekit_zygisk.so`、`lib/arm64-v8a/libwekit_native.so`

前 9 条由 `customize.sh` 的固定清单逐条校验（`WeKit:wekit-zygisk/template/customize.sh:24-35`），校验方式是 `awk '$NF == entry {count++} END {exit count != 1}'`，即「恰好出现一次」而不是「至少一次」（同处 `:31-34` 注释解释了 BusyBox 的坑）。

安装后 `$MODPATH`：

- `zygisk/arm64-v8a.so`：从 APK 的 `lib/arm64-v8a/libwekit_zygisk.so` 提取并改名（`customize.sh:45-47`、`:64-65`）
- `module.apk`：整个原始 APK 副本（`customize.sh:67-69`）
- `module.prop`、`config.sh`、`action.sh`、`uninstall.sh`、`sepolicy.rule`、`webroot/*`（`customize.sh:38-44`）
- 明确删掉旧物：`payload/`、`post-fs-data.sh`、`service.sh`、`verify.sh`（`customize.sh:70-72`）。也就是这套方案不用启动脚本，纯靠 Zygisk 生命周期。

`module.prop` 内容：`id=wekit_zygisk`、`name=WeKit`、`author=ujhhgtg`，`updateJson` 为空（`WeKit:wekit-zygisk/template/module.prop:1-7`）。`sepolicy.rule` 是空文件（`WeKit:wekit-zygisk/template/sepolicy.rule`，0 字节）。

平台限制：仅 arm64，非 arm64 直接 abort（`customize.sh:18`）；只允许从 Root 管理器安装，不支持 Recovery（`:8-16`）。

热安装判定：把新 loader 与**活动模块**的 `zygisk/arm64-v8a.so` 逐字节比较，得出 `first_install` / `inactive` / `unchanged` / `changed` / `unknown` 五态（`customize.sh:49-63`）；只有 `unchanged` 才 `export MODULE_HOT_INSTALL_REQUEST=true`（`:129-135`）。其余四态都提示重启（`:136-148`）。

### A.3 target 开关的持久化

状态目录刻意放在模块目录之外，因为模块升级会整目录替换（`WeKit:wekit-zygisk/template/config.sh:3-8`）：

- `STATE_DIR=/data/adb/wekit_zygisk`
- `TARGETS_FILE=$STATE_DIR/injection-targets.tsv`
- `LOCK_DIR=$STATE_DIR/.injection-targets.lock`

文件格式三列 TSV，首两行是注释头：`# userId<TAB>packageName<TAB>enabled`（`config.sh:235-238`）。

写路径全部走「临时文件 + chmod 600 + rename」（`config.sh:289-329` 的 `publish_scan_locked`、`:399-427` 的 `set_enabled_locked`）；`umask 077` 在任何重定向前设好（`config.sh:26-28`）。

并发用 mkdir 原子性做锁，而不是 `flock`（Android 模块 shell 常没有 `flock(1)`），并校验锁内 pid 是否存活来回收僵尸锁（`config.sh:86-137`）。

扫描口径：遍历 `cmd user list` 解析出所有 Android 用户，失败退到 `pm list packages --user`，再失败退到 `/data/system/users` 目录名，全失败才回落到 user 0（`config.sh:147-176`、`:200-233`）。

增量合并规则：扫描结果整体替换成员，但**保留仍在表中的旧开关**，新发现的包一律 `enabled=0`（`config.sh:289-329`，awk 的两段式 `FILENAME == ARGV[1]` 分支）。因此「刷新」不会把用户打开的开关冲掉，也不会默默打开新装的微信。

白名单是前缀匹配 `com.tencent.mm`（`config.sh:14-16`、`:193-198`），注释要求与 Kotlin 侧 `PackageNames.isWeChat` 保持同步（同处 `:14-15`）。

CLI 子命令：`list` / `refresh` / `replace-stdin` / `set` / `export-log` / `check-logcat` / `log`（`config.sh:535-547`），由 KernelSU WebUI 调用。

WebUI：纯静态页 + KernelSU 桥（`webroot/js/kernelsu.js`、`webroot/js/bridge.js`、`webroot/js/app.js`，由 `customize.sh:39-44` 解压）。包扫描**不用** KernelSU 的 `listPackages` / `getPackagesInfo`，而是用 root shell `exec` 跑 `pm list packages`（`WeKit:wekit-zygisk/README.md:13-15`）。

`action.sh`（模块页「操作」按钮）：挑一行 `enabled=1` 的目标，`am force-stop` 再 `am start` 拉起（`WeKit:wekit-zygisk/template/action.sh:21-63`）。可见这套方案**不主动注入**，只等下次进程启动。

`uninstall.sh` 删 targets 文件但保留状态目录其余内容（`WeKit:wekit-zygisk/template/uninstall.sh:5-7`），避免重装后静默恢复旧白名单。

### A.4 native 入口

- 入口符号 `zygisk_module_entry(table, env)`（`WeKit:wekit-zygisk/native/src/lib.rs:46-57`）。它 `Box::leak` 一个 `WeKitModule`，构造 `ModuleAbi`（`api_version: 4`），调 `register_module`。泄漏是有意的：Zygisk 回调的生命周期等于进程。
- 四个回调在 `lib.rs:28-40`：`pre_app` / `post_app` / `pre_server` / `post_server`（后者空实现）。
- companion 入口 `zygisk_companion_entry(sock)`（`lib.rs:62-65`），实现 delegated 到 `companion::handle`。
- ABI 是手抄 Zygisk v4 头文件，`#[repr(C)]`，注释明确「字段顺序与大小必须与官方头文件完全一致，任何偏差都会静默损坏 vtable」（`WeKit:wekit-zygisk/native/src/zygisk.rs:1-7`）。`ApiTable` 10 个字段（`:22-37`）、`ModuleAbi` 6 个（`:42-50`）、`AppSpecializeArgs` 17 个（`:55-76`）、`ServerSpecializeArgs` 6 个（`:79-87`）。
- 有一个容易写错的点已经在注释里标了：`api_version` 是 C `long`，指针宽度，不是 `int`（`zygisk.rs:41-44`）。

`preAppSpecialize` 实际动作（`WeKit:wekit-zygisk/native/src/lifecycle.rs:116-161`）：

1. 读 `nice_name`，要求非空且长度不超过 255（`:117-123`），失败就 `set_option(DLCLOSE_MODULE_LIBRARY)` 返回
2. 读 `app_data_dir`，要求非空（`:124-130`）
3. 读 `uid`（`:131`）
4. 向 companion 发 `COMPANION_REQUEST_ENABLED` 询问 `(uid, process_name)` 是否在白名单（`:133`）
5. 拿模块目录 fd 并存下来（`:139-146`）
6. 只有非 isolated 进程（名字不含 `:`）才协商 Telegram socket（`:150-157`）

`postAppSpecialize` 实际动作（`lifecycle.rs:163-308`）：见 A.5、A.6。

`preServerSpecialize` 直接 `set_option(DLCLOSE_MODULE_LIBRARY)`（`lifecycle.rs:310-312`），即不注入 system_server。

### A.5 包名与用户过滤

分两层，native 层只做「问 companion」，不做字符串判断：

- companion 侧 `is_enabled_target(uid, process_name)`（`WeKit:wekit-zygisk/native/src/companion.rs:21-54`）：
  - `user_id = uid / 100_000`（`:17`、`:22`）
  - 读 `/data/adb/wekit_zygisk/injection-targets.tsv`（`:16`），读不到直接 false（`:23-26`）
  - 跳过注释与空行（`:28-30`）
  - 只认 `enabled == "1"`（`:36-38`）
  - 只认 `pkg` 前缀 `com.tencent.mm`（`:39-41`）—— 这是**第二道**白名单，和 config.sh 的前缀独立实现
  - `process_name == pkg` 或 `process_name.starts_with(pkg + ":")`（`:49-51`），即主进程与所有子进程同进同出（README `:16-18` 明确这个语义）
- Kotlin 侧还有第三道：`ZygiskEntry.init` 开头再查一次 `PackageNames.isWeChat(targetPackage)`（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/loader/entry/zygisk/ZygiskEntry.kt:51-55`）。

companion 进程本身怎么起、协议长什么样：

- 请求/响应都是裸字节：`[u8 opcode]` 加 `[i32 uid]` 加 `[u16 len][utf8 process_name]`，响应一个 `[u8 status]`（`WeKit:wekit-zygisk/native/src/protocol.rs:10-19`、`:50-106`；调用侧 `lifecycle.rs:76-91`）
- 字符串帧自带 u16 长度上限，写侧用 `min(u16::MAX)` 截断（`protocol.rs:100-106`）

### A.6 module 目录 fd 与 APK 读出 DEX

module 目录 fd：

- `ApiTable::get_module_dir()` 返回 int fd（`WeKit:wekit-zygisk/native/src/zygisk.rs:100-105`）
- `preAppSpecialize` 立刻 `OwnedFd::from_raw_fd` 接管（`lifecycle.rs:146`）
- `postAppSpecialize` 用 `openat(dirfd, "module.apk", O_RDONLY|O_CLOEXEC|O_NOFOLLOW)`（`lifecycle.rs:171-175`）
- 注释明确「保留模块目录，在 postAppSpecialize 才打开并复制 payload，不依赖 `exemptFd`」（`lifecycle.rs:144-145`；README `:45-47` 同义）
- 目录 fd 有一个隐式要求：Zygisk 的 `get_module_dir` 在 `preAppSpecialize` 阶段才保证可用，所以必须在这里拿、不能拖到 post（推断，依据是同文件里唯一的 `get_module_dir` 调用点就在 pre）

APK 到 DEX：

1. 校验 `module.apk`：是普通文件、非空、不超过 256 MiB（`lifecycle.rs:184-189`，上限常量 `WeKit:wekit-zygisk/native/src/apk.rs:7`）
2. `publish_apk`（`WeKit:wekit-zygisk/native/src/payload.rs:16-76`）：
   - 目标目录 `<app_data_dir>/files/mmkv/`（`:17-18`）
   - 临时名 `.wekit-bootstrap-<pid>.tmp`，先 `create_new(true)` 再 `O_NOFOLLOW|O_CLOEXEC`，创建即 `0600`、写完置 `0400`（`:19-35`）
   - 流式拷 + SHA-256，超限即报错（`:39-52`）
   - 目标名 `.wekit-bootstrap-<sha256>.apk`（`:60`），**内容寻址**，因此并发同内容天然幂等（`:67-69` 注释）
   - 先解码 DEX 再 rename：「Decode the exact copy before publication so APK and DEX cannot diverge」（`:61-69`）
3. `read_dex`（`apk.rs:11-102`）：有界 multidex 解析。校验点包括
   - 只收根目录 `classes*.dex`（`apk.rs:35`）
   - `classes.dex` 序 1，其余必须 `classes2.dex`… 且规范（`:38-48`）
   - 必须是普通文件、未加密（`:49-52`）
   - 只允许 `Stored` 与 `Deflated`（`:53-59`）
   - 单 dex 上限 64 MiB，总上限 256 MiB（`:8-9`、`:60-67`）
   - 用中央目录「首尾相接」校验去发现 `zip` crate 会静默丢弃的重名条目（`:26-33`、`:70-80`）；`apk.rs:170-188` 有对应的单测
   - 读完后多读一字节确认真到 EOF（`:94-98`）
4. `build_dex_classloader`（`payload.rs:85-150`）：`NewDirectByteBuffer` 逐个包成 `ByteBuffer`，塞进 `ByteBuffer[]`，反射构造 `dalvik/system/InMemoryDexClassLoader(ByteBuffer[], ClassLoader)`（`:121-135`），最后 `NewGlobalRef`。
   - `PushLocalFrame(16)` 包住整段，任何失败都 `ExceptionClear`（`:91-94`、`:141-145`）
   - 依赖 `dex_buffers` 在进程期存活：`module.dex_buffers = dex_bufs`（`lifecycle.rs:218`），注释说明理由「类可能已经逃出去，不能因为这些失败路径就释放 direct buffer」（`:215-217`）

调 Kotlin 入口（`lifecycle.rs:196-307`）：

1. 先 `art::init(env)` 再 `art::trust_class_loader(env, cl)`，两者都成功才继续（`:224-232`）
2. `FindClass` 目标类名硬编码 `dev.ujhhgtg.wekit.loader.entry.zygisk.ZygiskEntry`（`:235`）
3. `natives::register_entry_natives` 注册 JNI（`:244`；方法表 `WeKit:wekit-zygisk/native/src/natives.rs:435-455` 共 4 项：`nativeInitialize`、`nativeHasTelegramRootCompanion`、`nativeListTelegramInstances`、`nativeCopyTelegramDatabaseSnapshot`；另有 4 项挂在 `ArtHookBridge` 上，见 `natives.rs:384-403`）
4. `GetStaticMethodID("init", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V")`（`:252-257`）
5. 三个 String 参数：进程名、dataDir、已发布的 apk 路径（`:265-285`）
6. 异常处理：`ExceptionCheck` 后 `ExceptionDescribe` + `ExceptionClear`（`:286-290`），失败时 `DeleteGlobalRef(cl)` 并放弃（`:301-304`），成功才把 classloader 存进 `module.module_classloader`（`:306`）

Kotlin 侧怎么接（这一段是「能不能直接搬」的关键）：

- `ZygiskEntry.init` 里**不立刻启动模块**，而是先 hook `android.app.LoadedApk#createAppFactory`（`ZygiskEntry.kt:79-96`），在 `afterHookedMember` 里拿到 `ApplicationInfo` 与 `AppComponentFactory`，再 hook `instantiateClassLoader(ClassLoader, ApplicationInfo)`（`:151-167`），拿它的**返回值**作为最终宿主 ClassLoader，在那时才 `startModule(finalClassLoader)`（`:164-165`、`:175-201`）。
- 为什么必须绕这一圈：注释写明「这里传进来的 ClassLoader 只是 AOSP 默认 loader，最终 `mClassLoader` 由 AppComponentFactory 选」（`ZygiskEntry.kt:76-78`）。
- 注册型 native 方法在 Kotlin 侧声明为 `private external fun nativeInitialize(): Boolean`（`ZygiskEntry.kt:111-112`）。
- 失败可重试：`moduleStarted.compareAndSet(false, true)`，`ModuleLoader.init` 返回 false 时把它复位（`:176-199`，注释「ModuleLoader 有意在失败时不置守卫」）。

### A.7 LSPlant 集成

`InitInfo` 五个字段的来源全部可查（`WeKit:wekit-zygisk/native/cpp/lsplant_bridge.cpp:41-58`）：

- `inline_hooker` = 调用方传入的 `hook` 指针（`:45`）
- `inline_unhooker` = 调用方传入的 `unhook` 指针（`:46`）
- `art_symbol_resolver` = 用 `resolver(name, len, false)` 闭包化，`false` 表示精确匹配（`:47-49`）
- `art_symbol_prefix_resolver` = 同一个 resolver，`true` 表示前缀匹配（`:50-52`）
- `executable_memory_allocator` 与 `executable_memory_recycler` 都留空（`:53-54`），也就是**不用 LSPlant 自带的可执行内存管理**，改由自研 hooker 自己分配

传进来的两个指针来自 Rust：`ffi::wekit_lsplant_init(env, resolve_symbol, inline_hook::hook, inline_hook::unhook)`（`WeKit:wekit-zygisk/native/src/art/mod.rs:78-80`）。

inline hooker 的实现位置：**Rust，自研，不是 Dobby**。

- 入口 `pub unsafe extern "C" fn hook(target, replacement) -> *mut c_void`（`WeKit:wekit-zygisk/native/src/art/inline_hook/mod.rs:188-196`）
- 卸载 `unhook(target) -> bool`（同文件 `:198-206`）
- 安装 `install`（`:150-167`）：全局 `Mutex<Backend>` 串行化（`:35-38`、`:151-153`），同地址重复 hook 直接报错（`:154-156`）
- 准备 `prepare`（`:40-114`）：先读首 4 字节判断能不能用近入口 veneer（`:49-60`），再读原始字节并**二次校验首字未变**（`:62-65`），然后 AArch64 重定位（`:72-96`），最后把 veneer 拼在 backup 的 `VENEER_OFFSET = 512` 处（`:19`、`:100-105`）
- 落盘 `replace_code`（`:119-148`）：改页权限前先比对「当前字节是否等于准备时的字节」，不等就拒绝（`:130-132`，注释「拒绝覆盖别人的 hook」）；从尾向头逐条写（`:135-140`）；写完做 cache 同步（`:141`）；**写成功但恢复权限失败时只记日志不返回错误**（`:142-146`，注释解释返回失败会导致释放掉仍在用的 backup）
- 指令编码与重定位在 `WeKit:wekit-zygisk/native/src/art/inline_hook/aarch64.rs`（324 行），页权限与代码内存分配在 `memory.rs`（394 行）
- README 给了能力边界与实现取舍（`WeKit:wekit-zygisk/README.md:101-142`）：支持 ADR/ADRP、整型/SIMD 立即数加载、PRFM、B/BL、条件/比较/测试分支、PAC 序言、BTI landing pad、16 KiB 页；明确「这是初始化期 hook 后端，不是任意并发热补丁 API，其他线程不暂停、多指令补丁非原子」

art_symbol_resolver：

- 类型 `ArtSymbolResolver { base: usize, data: Vec<u8>, debug_data: OnceLock<Option<Vec<u8>>> }`（`WeKit:wekit-zygisk/native/src/art/elf.rs:253-257`）
- `load()`：`find_art_library()` 拿路径与装载基址，`fs::read` 整库，先用 `ElfFile::from_slice` 验一遍（`elf.rs:260-269`）
- `find_art_library()`：`dl_iterate_phdr` 遍历，命中文件名为 `libart.so` 或 `libartd.so` 即记下 `dlpi_addr` 与路径（`elf.rs:308-338`）
- `resolve(name, prefix)`（`elf.rs:274-300`）：
  - 空名返回 0
  - 先在主 ELF 里 `find_symbol`，找不到再懒解压 `.gnu_debugdata` 后重找（`:281-289`）
  - `SHN_ABS`（`0xfff1`）直接返回 `st_value`，不加装载基址（`:294-296`）；否则 `base + st_value`（`:297-299`）
  - 注释强调「只在本镜像内解析，刻意排除磁盘上无关路径与 `RTLD_DEFAULT`，避免返回别的库的符号」（`:271-273`）
- 符号扫描 `scan_symtab`（`elf.rs:201-237`）：先 `SHT_DYNSYM` 再 `SHT_SYMTAB`（`:186-199`）；跳过 `st_value == 0`、`SHN_UNDEF`、越界 `st_shndx`（`:218-224`）；`prefix` 时用 `starts_with`，否则 `==`（`:228-234`）。注释解释了为什么精确查找绝不能选中同名重载（`:1-3`）
- `.gnu_debugdata` 是 XZ，用静态链的 XZ Embedded 解，输出上限 64 MiB，用 `XZ_SINGLE` 模式加缓冲翻倍重试（`elf.rs:340-401`）
- 整套 ELF 结构体是手写 `#[repr(C)]`（64 位版 `elf.rs:12-63`，32 位版 `:65-116`），读记录一律 `read_unaligned` 且先做切片边界检查（`:120-125`、`:240-244`）

### A.8 安全与健壮性

- **LSPlant 初始化只做一次，失败也缓存**：`static INITIALIZED: OnceLock<bool>`，注释写「失败也要缓存，因为 LSPlant 可能已经部分装了运行时 hook，其初始化契约不允许重试」（`WeKit:wekit-zygisk/native/src/art/mod.rs:40`、`:63-70`）
- **C++ 异常不穿越 FFI**：`guarded()` 模板捕获 `std::exception` 与 `...`，转成 Java `IllegalStateException` 再返回失败值（`WeKit:wekit-zygisk/native/cpp/lsplant_bridge.cpp:16-36`）
- **JNI 局部引用有界**：`PushLocalFrame(16)` / `PopLocalFrame`（`payload.rs:91`、`:145`）；每条错误路径都配对 `DeleteLocalRef` 与 `DeleteGlobalRef`（`lifecycle.rs:278-283`、`:297-304`）
- **不拖死宿主的手段**：所有失败路径都是「记一行日志然后 return」，且大部分在 pre 阶段就 `set_option(DLCLOSE_MODULE_LIBRARY)`（`lifecycle.rs:120-143`、`:310-312`），让 Zygisk 把库卸掉
- **尺寸上限**：APK 256 MiB、单 dex 64 MiB、dex 总和 256 MiB、debugdata 解压 64 MiB（`apk.rs:7-9`、`elf.rs:375`）
- **文件名攻击面**：`create_new(true)` + `O_NOFOLLOW` + 先删同 pid 残留（`payload.rs:19-35`）
- 负面事实：workspace release profile 是 `panic = "abort"`（`WeKit:Cargo.toml:5-10`），只有 `wekit-zygisk` 单独设了 `strip = "none"`（`:12-13`）。也就是说**一旦 Rust 侧 panic，会直接 abort 宿主进程**。这是刻意的体积/行为取舍，不是漏洞，但移植时必须知道。
- 另一个负面事实：README 写明 hot install 之后「运行中的代码永远不会被替换，必须完全停掉并重启目标进程」（`WeKit:wekit-zygisk/README.md:55-57`）。
- 误导性注释：`customize.sh:59-63` 的 `cmp -s` 之后又写了 `case $?`，但 `$?` 此时已被 `cmp` 之前的分支覆盖，实际上只会走 `unknown` 分支（未验证：这段代码在真实安装里是否可达取决于前面是否 `-e` 命中了 `disable`/`remove`）。行为影响小（最坏情况是多重启一次）。

### A.9 哪些能直接搬、哪些必须重写

直接可搬（与框架无关的纯逻辑）：

- Zygisk v4 ABI 结构体定义（`zygisk.rs:22-87`）——这是官方头文件的手抄，任何 Zygisk 模块都用它
- companion 协议编解码（`protocol.rs` 全文）与白名单匹配（`companion.rs:21-54`）
- 内容寻址 APK 发布（`payload.rs:16-76`）与有界 DEX 读取（`apk.rs:11-102`）
- `InMemoryDexClassLoader` 构造（`payload.rs:85-150`）
- Kotlin 侧「等最终 ClassLoader」的两段 hook（`ZygiskEntry.kt:79-201`）
- 模块脚本范式：`customize.sh` 的五态热安装判定、`config.sh` 的 rename 发布 + mkdir 锁、`action.sh` 的重启动作

必须重写：

- LSPlant C++ 桥（`lsplant_bridge.cpp`）：它依赖 `lsplant::InitInfo` 的字段名与签名，LSPlant 版本一变就要跟着改（pin 在 `WeKit:.gitmodules:14-16`）
- 自研 AArch64 inline hooker（`art/inline_hook/` 共 963 行）：只有当你也要走 LSPlant 时才需要；走 libxposed 框架则完全不需要
- ELF/`.gnu_debugdata` 符号解析（`art/elf.rs` 632 行）：同上
- JNI 那 8 个 native 方法（`natives.rs`）：它们和 WeKit 的 Kotlin 类名/字段一一对应，KdKit 要自己定义自己的
- 热更新/授权/Telegram 这些业务逻辑（`companion.rs` 的 Telegram 部分、`so_hider.rs`）：与注入路径无关

对 KdKit 的具体判断：

- KdKit 的 hook 语义是 libxposed `intercept(chain)`（`KdKit:hook/Bridge.kt:113-130`），`Xp` 与 52 个功能全在这层之上（见 B.5）。WeKit 的 `IHookBridge` 是 before/after 模型（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/loader/abc/IHookBridge.kt:50-64`）。
- 因此 KdKit 加 Zygisk **不需要**改 `Xp` 或任何 feature：只要提供一个新的 `XposedInterface` 实现，赋给 `Hooks.iface`（`KdKit:hook/Bridge.kt:80-83`）即可。这个实现内部用 LSPlant 或别的引擎都行。
- 反过来，LSPlant 那一整套（bridge + hooker + elf 解析）**KdKit 现在完全不欠账**，只有决定「自己也做 ART 引擎」时才需要搬。

---

## B. Hook 层

### B.1 WeKit 的 feature 声明方式

三层：注解 → KSP 生成清单 → 基类。

- 注解：`@Feature(name: String, categories: Array<String>, description: String = "")`，`@Target(CLASS)`，`@Retention(SOURCE)`（`WeKit:libs/common/annotation-scanner/bin/main/dev/ujhhgtg/wekit/features/core/Feature.kt:3-9`）
- 处理器：KSP，读符号上的 `@Feature`，生成 `object FeaturesProvider { val ALL_FEATURES: List<BaseFeature> = listOf(…) }`（`WeKit:libs/common/annotation-scanner/bin/main/dev/ujhhgtg/wekit/features/FeaturesScanner.kt:90-137`）
- 注册：`ksp(project(":libs:common:annotation-scanner"))`（`WeKit:app/build.gradle.kts:358`）
- 因此 WeKit 是**注解驱动**：新增功能只要写类 + 打注解，清单自动生成，不需要改中央列表。

基类约束（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/features/core/BaseFeature.kt`）：

- 必须实现 `technicalId`、`nameRes`、`categoryIds`；可选 `targetProcesses`（默认只主进程）、`descriptionRes`（`:25-38`）
- `technicalPath = categoryIds.join(",") + "/" + technicalId`（`:40-41`）
- `enable()`：先查 `TargetProcesses.currentType !in targetProcesses || isActive` 就返回；再 `isActive = true` 后调 `onEnable()`；**失败则 `unhookAll()` 并把 `isActive` 复位**（`:56-68`）
- `disable()` 对称：先 `unhookAll()` 再 `onDisable()`，失败把 `isActive` 复位（`:70-81`）
- 钩子句柄集中在 `unhooks` 列表，`hookBefore` / `hookAfter` 的返回值自动 `registerUnhook`（`:98-106`、`:110-170`）
- 回调体统一包 `runCatching`，异常只记日志不抛给宿主（`:198-202`）

子类两种：

- `SwitchFeature`：有 `defaultEnabled`、`displayOrder`、`loadPersistedState()`；`isEnabled` 的 setter 直接触发 enable/disable（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/features/core/SwitchFeature.kt:7-62`）
- `ApiFeature`：`startup()` 固定为 `enable()`，不可覆写，用于「框架 API 探测」这类总是要跑的功能（`WeKit:.../features/core/ApiFeature.kt:3-7`）

装载顺序（`WeKit:.../features/core/FeaturesLoader.kt:32-87`）：先对所有 `SwitchFeature` 灌持久化状态（`:34`）；safe mode 下只跑 `ApiFeature`（`:36-48`）；Dex 缓存过期或加载失败的功能**跳过 startup**，等后台重解析（`:49-63`、`:67-72`）；最后按顺序 `startup()` 并计时（`:65-77`）。

### B.2 WeKit 有自己的 Xposed 兼容层吗

结论：**没有实现 `de.robv.android.xposed.*`，只是消费它**。它把 Xposed 当成「三套可选后端之一」，并用自研接口把它们统一。

证据：

- 依赖是 `compileOnly(libs.legacyxposed.api)`，坐标 `de.robv.android.xposed:api:82`（`WeKit:app/build.gradle.kts:349`，`WeKit:gradle/libs.versions.toml:118`）。`compileOnly` 意味着运行时由框架提供，模块自己不带这份类。
- legacy 入口实现的是那套接口：`class Xp51HookEntry implements IXposedHookLoadPackage, IXposedHookZygoteInit`（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/loader/entry/xp51/Xp51HookEntry.java:12`），`handleLoadPackage` 里只做包名判断后转调 `ModuleLoader.init`（`:39-55`）。
- 入口登记文件 `assets/xposed_init` 只有一行 `dev.ujhhgtg.wekit.loader.entry.xp51.Xp51HookEntry`（`WeKit:app/src/main/assets/xposed_init:1`），两个 flavor 共用（`WeKit:app/build.gradle.kts:60-64` 注释）。
- 现代入口是 libxposed：`class LxpHookEntry : XposedModule()`，`onModuleLoaded` 与 `onPackageReady`（`WeKit:app/src/standard/java/dev/ujhhgtg/wekit/loader/entry/lxp/LxpHookEntry.kt:13-33`），元数据 `minApiVersion=51` / `targetApiVersion=102` / `staticScope=true`（`WeKit:app/src/standard/resources/META-INF/xposed/module.prop:1-3`）。
- 两个 flavor 的差别只有「带不带 libxposed 入口」：`standard` 带（`HAS_LIBXPOSED_ENTRY=true`），`legacy` 不带从而回退到 de.robv（`WeKit:app/build.gradle.kts:66-79`）。
- 自研统一接口是 `IHookBridge`（`WeKit:.../loader/abc/IHookBridge.kt:10-65`）：`hookMethod`、`deoptimize`、`invokeOriginalMethod`、`invokeOriginalConstructor`、`newInstanceOrigin`、`hookCounter`、`hookedMethods`。配套 `ILoaderService`（`:6-24`）与 `IClassLoaderHelper`（`IClassLoaderHelper.kt:3-9`）。
- 三套实现并存：
  - libxposed 版 `LxpHookImpl`（`WeKit:app/src/standard/java/dev/ujhhgtg/wekit/loader/entry/lxp/LxpHookImpl.kt:20-93`），用 `self.hook(method).setPriority(…).setExceptionMode(PASSTHROUGH).intercept(agent)`（`LxpHookWrapper.kt:62-67`）
  - de.robv 版 `Xp51HookImpl`（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/loader/entry/xp51/Xp51HookImpl.java:25-177`），转调 `XposedBridge.hookMethod`（`:70`）
  - Zygisk 版 `ArtHookBridge`（`WeKit:.../zygisk/ArtHookBridge.kt:25-140`），转调 LSPlant（`:65`）
- 统一收敛点 `ModuleLoader.init(hostDataDir, initialClassLoader, loaderService, hookBridge, modulePath, allowDynamicLoad)`（`WeKit:.../loader/entry/common/ModuleLoader.kt:18-39`），三条注入路径都只调这一个函数。

也就是说 WeKit 的「兼容层」是**运行时后端的抽象层**，不是 Xposed API 的仿制实现。

### B.3 与 KdKit 的 BaseFeature / FeatureRegistry 对照

KdKit 现状（`KdKit:features/BaseFeature.kt`、`KdKit:features/FeatureRegistry.kt`）：

- 声明：手写清单 `FeatureRegistry.all`，共 52 项（`FeatureRegistry.kt:63-120`，逐条见 `:64-119`）。注释明确这是「唯一事实源」，设置页、README、门禁脚本都以它为基准（`:56-61`）。
- 基类字段：`id`（持久化 key，永不变）、`title`、`summary`、`category`、`defaultOn`、`hot`（`BaseFeature.kt:36-44`）
- `enable()`：`@Synchronized` 幂等；`hot` 为 false 且开关关闭时直接返回；**上次失败留下的半装钩子先 `Xp.unhookAll(id)` 再重装**（`BaseFeature.kt:68-86`）；`install()` 抛异常时 `unhookAll` 并 `HookAudit.markFeatureFailed`（`:104-111`）
- 归属靠 `Xp.under(id) { install() }`（`:85`），即 ThreadLocal 记录当前 feature，`Bridge.handleSink` 据此把 handle 记到名下（`KdKit:util/Xp.kt:49-55`）

差异（只列会影响移植的）：

- 注册方式：WeKit 注解 + KSP 自动生成；KdKit 手写列表。KdKit 的写法换来「顺序即 UI 顺序」和门禁脚本可解析，代价是新增功能要手改一处。
- 开关语义：WeKit 的 `isEnabled` 直接触发装/卸钩子（`SwitchFeature.kt:36-48`），没有「钩子常驻、调用点门控」这一层；KdKit 有 `hot` 概念，钩子常驻，回调里先问 `KdConfig.isOn`（`Xp.kt:179-182`）。这是 KdKit 更强的能力，不要为了对齐 WeKit 而退化。
- 失败回滚：两边都有，WeKit 在 `BaseFeature`，KdKit 在 `BaseFeature` 加 `Xp`/`HookHandles`。
- 进程过滤：WeKit 用 `targetProcesses: Set<TargetProcess>` 声明（`BaseFeature.kt:34-35`）；KdKit 靠 `KdEntry.onPackageLoaded` 只对宿主包名起 `HookCore`（`KdKit:KdEntry.kt:46-50`），没有 per-feature 的进程维度。

### B.4 KdKit 实际用到的 Xposed API 面（统计）

这是「免 root 内置模块要写多厚的兼容层」的直接依据。全部数字由 `grep` 在本机统计：

- `io.github.libxposed.api` 的 import 只有 4 行，分布在 2 个文件：`KdEntry.kt:3-5`、`hook/Bridge.kt:3`
- `io.github.libxposed.service` 的 import 3 行，全在 `config/KdConfigBridge.kt:6-8`
- 出现 `XposedInterface` 符号的文件 3 个：`config/KdConfigBridge.kt`、`features/host/AntiDetect.kt`、`hook/Bridge.kt`（后者是唯一真正调用 hook 的地方；`AntiDetect.kt:683` 只是把类名字符串列进反检测名单）
- `XposedInterface.X` 成员引用计数：`Chain` 2、`HookHandle` 1、`Hooker` 1、`ExceptionMode.PROTECTIVE` 1、`ExceptionMode.PASSTHROUGH` 1、`getRemotePreferences` 1
- `Xp.hook` / `findAndHookMethod` / `findAndHookConstructor` / `Bridge.hookMethod` / `hookCtor` / `hookAll*` 的匹配行 227 条（含注释）
- `param.result =` 9 处；`param.throwable =` 0 处；`Bridge.log` 2 处
- 52 个功能，`features/` 下 49 个 `.kt`

由此得出的最小 API 集合（全部集中在 `hook/Bridge.kt:113-183` 一个函数体内）：

- `XposedInterface.hook(Executable)` 返回 builder，链式 `setExceptionMode(ExceptionMode)` 与 `intercept(Hooker)`
- `Hooker.intercept(chain): Any?`
- `Chain.args`（`Array<Any?>` 语义，实际 `toTypedArray()` 后使用）、`Chain.thisObject`、`Chain.executable`、`Chain.proceed()`、`Chain.proceed(newArgs)`
- `HookHandle.unhook()`
- `XposedModule.log(int, String, String)`（`Bridge.kt:153`）

**不需要**的：`getInvoker` / `invokeOriginalMethod` / `newInstanceOrigin` / `deoptimize` / `getRemotePreferences`（宿主侧那 1 处属配置通道，且已有 null 回退，见 `KdConfigBridge.kt:95-105`）。KdKit 里 9 处 `invokeOriginal*` 类调用全部是自己的反射助手 `Helpers.callMethod` / `Helpers.getObjectField` / `Helpers.callStaticMethod`（`hook/Bridge.kt:196-214`），与框架无关。

---

## C. UI（重点：切换）

### C.1 整体结构

Activity 与路由：

- `SettingsActivity` 只有一个 `setContent`，按 `ThemeSettings.uiEngine` 分 M3 或 Nuke 两套（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/activity/settings/SettingsActivity.kt:112-133`）
- 路由是密封接口 + `NavKey`：`Main` / `Category(id)` / `License`（`SettingsActivity.kt:197-206`）

`SettingsRoot` 一次装配四样东西（`SettingsActivity.kt:208-244`）：

1. `rememberNavBackStack<SettingsRoute>(Main)`
2. `Navigator(backStack)`
3. `rememberPagerState(pageCount = TAB_ITEMS.size)`
4. `CompositionLocalProvider(LocalNavigator)` 包 `NavDisplay(backStack, onBack, transition, effects)`

`NavDisplay` 的三个 entry（`:224-236`）：

- `Main` 是四 tab 的 pager 容器
- `Category` 与 `License` 是栈页面，且都声明 `swipeDismiss = NavSwipeDirection.LeftToRight`（`:231`、`:234`）

返回键分两级（`:241-243`）：栈只剩一层且不在首 tab 时，返回键把 pager 滚回第 0 页；否则交给 `NavDisplay.onBack`，最终 `onFinish()`（`:218-220`）。

### C.2 Navigator

`class Navigator(val backStack: NavBackStack)`（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/ui/navigation/Navigator.kt:9-58`）。它只是个薄壳，但四处防抖都有理由：

- `push(key)`：与栈顶相同就丢弃（`:12-18`）。代码注释写「kang from KernelSU manager, with the anti-reenter pop fix from ReSukiSU manager」（`:8`）
- `replace(key)`、`replaceAll(keys)`（`:20-34`）
- `pop()`：100 ms 内重复调用直接丢弃，且栈只有一层时不弹（`:36-47`）
- `popUntil(predicate)`（`:49-53`）
- `LocalNavigator = staticCompositionLocalOf`（`:60-62`）

注意 `Navigator` 不持有任何 Compose 状态，`backStack` 本身就是可观察的，所以 `NavDisplay` 能直接吃到变化。

### C.3 NavDisplay 的效果与转场

效果 `NavDisplayEffects`（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/ui/navigation/M3NavEffects.kt:14-29`）：

- `enableCornerClip = true`（转场时页面被切成圆角卡片）
- `cornerClipRadius = rememberDeviceCornerRadius(defaultRadius = 32.dp)`（跟设备物理圆角走）
- `cornerClipMode = if (AOSP) NavCornerClipMode.All else NavCornerClipMode.Leading`（`:18`、`:23`）
- `dimAmount = 0.5f`、`backdropColor = MaterialTheme.colorScheme.surfaceContainer`
- `blockInputDuringTransition = false`（`:26`），转场期间手势仍可打断

转场选择器只有两行（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/ui/animation/predictiveback/WeKitNavTransition.kt:6-9`）：

- `AOSP` 到 `AospNavTransition`
- `MIUIX` 到 `top.yukonga.miuix.kmp.nav.transition.NavTransitions.MiuixDefault`

设置项与持久化：`enum PageTransitionAnimation { AOSP, MIUIX }`（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/ui/utils/theme/ThemeSettings.kt:39-46`）；状态 `:126-131`；写入 `:199-202`。另有 `predictiveBackEnabled`（`:120-123`）与 `appliedPredictiveBackEnabled`（`:124-125`，注释「安装平台标志是进程启动期操作」），UI 开关在 `activity/settings/SettingsPager.kt:555`。

`AospNavTransition` 本体（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/ui/animation/predictiveback/AospNavTransition.kt`）：

- 组装点只有一句：`navDirectionalTransition(push = ClassicActivityOpen, pop = ClassicActivityClose, predictivePop = CrossActivityPredictive)`（`:225-229`）。也就是 push、pop、手势预测是**三套独立参数**，不是一套动画反着放。
- `ClassicActivityOpen`（`:43-66`）：450 ms Tween（`:39-41`），`translationX = (1 - progress) * 96.dp`，进场页 alpha 用 settle 的 `elapsedMillis` 做延迟淡入（`:52-62`），非进场页 alpha 恒 1
- `ClassicActivityClose`（`:68-91`）：同样 450 ms，出场页 alpha 在 `CLOSE_FADE_OFFSET` 之后线性归零（`:77-87`）
- `CrossActivityPredictive`（`:93-223`）：commit 用 450 ms Tween、cancel 用 `Spring(stiffness = 1500f)`（`:96-98`）；scrim 在 commit 期按 `elapsedMillis / 450` 淡出（`:103-105`）；手势期有「贴边」逻辑，右滑时不贴边（`:122-126`）；commit 时叠一层阻尼正弦回弹（`:121`、`:231-244`）
- 三处常量决定观感：`CROSS_ACTIVITY_MIN_SCALE = 0.9`（缩小到 90%）、`CrossActivityDrift = 96.dp`（同向位移）、`CrossActivityEdgeMargin = 8.dp`（贴边余量）（`:34-37`）

缓动与几何工具：

- `FastOutExtraSlowIn`：两段三次贝塞尔在 (0.1666, 0.4) 拼接（`WeKit:.../animation/predictiveback/NavTransitionEasing.kt:8-25`）
- `BackGestureEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)`（`:27`）
- `topProgress(depth)` 与 `coverProgress(depth)`：把「相对深度」夹到 0 到 1（`:29-30`）
- 像素对齐 `snapScaleToPixelExtent` 与 `snapTranslationToPixelEdge`（`WeKit:.../NavTransitionGeometry.kt:7-19`）：缩放与位移都先 round 到整像素，否则细线会在动画中抖动
- 手势纵向跟随 `crossActivityYShift`：把手指相对位移做阻尼后映射成纵向平移，上限是「缩放后露出的边缘再减 margin」（`AospNavTransition.kt:249-263`）

### C.4 FloatingBottomBar

签名（`WeKit:app/src/main/java/dev/ujhhgtg/wekit/ui/content/FloatingBottomBar.kt:197-212`）：`items`、`selectedIndex: () -> Int`、`onSelected: (Int) -> Unit`、`backdrop: Backdrop`、`mode`（默认 `LiquidGlass`）、`colors`、`iconContent(…, previewSelected)`、`labelContent`、`onSelectedTabTap`、`onTabLongPress`、`liquidGlassBlurRadius = 4.dp`、`dynamicGravityHighlight = true`。

注意 `selectedIndex` 是 **lambda 而不是值**，配合 `rememberUpdatedState` 使用（`:246`），这样外部状态变化不会重组整个底栏。

状态与动画：

- `offsetAnimation: Animatable<Float>` 承担「橡皮筋」位移，`panelOffset` 由它与总宽度算出（`:232-243`），回弹用 `spring(1f, 300f, 0.5f)`（`:285`、`:292`）
- `DampedDragAnimation`（`:261-315`）承载指针交互：`pressedScale = 78f / 56f`（按下放大到 1.39），`onDragStarted` 记起始索引与落点索引（`:272-276`），`onDragStopped` 只在索引变化时回调 `onSelected`（`:277-287`），`onDrag` 按 `tabWidthPx` 换算成索引并同步 offset（`:295-305`）
- 外部状态跟随：`snapshotFlow { selectedIndexUpdated() }.collectLatest { … animateToValue }`（`:317-324`），用 `collectLatest` 让快速连点只跑最后一次
- `previewIndex` 由动画目标值派生（`:339-343`），所以「按下未松手」时图标就已经是选中态；注释说明这样做是为了让取消与程序化变更也能复位预览（`:336-338`）
- 无障碍与键盘：`semantics { selected; role = Role.Tab; onClick { … } }` 加 Enter/NumPadEnter/Spacebar 激活（`:352-370`）
- 液态玻璃高亮只在 `LiquidGlass` 且 SDK 不小于 33 时启用（`:395-400`），注释说这与旧 InstallerX 实现的兼容守卫一致

`FloatingBottomBar` 有三个内部 impl 细节值得注意（潜在移植成本）：

- 依赖 `top.yukonga.miuix.kmp.blur.*` 的 `Backdrop`、`rememberLayerBackdrop`、`drawBackdrop`、`BloomStroke`、`DeviceTilt`（`:82-92`）
- 依赖自研 `ui/content/animation/DampedDragAnimation.kt`（202 行）与 `InteractiveHighlight.kt`（122 行）
- 依赖 `ui/content/liquid/` 的 `innerShadow`、`lens`、`vibrancy`、`rememberCombinedBackdrop`（`:73-77`）

### C.5 内容分层与「tab 与内容分离」

`MainPagerScreen`（`WeKit:.../activity/settings/SettingsActivity.kt:246-318`）：

- 两层 Box：外层做背景，内层 `layerBackdrop(backdrop)` 包住 `HorizontalPager`（`:256-278`）。这个 backdrop 就是为了让底栏能对「页面内容」做背景模糊，而不是对整屏。
- `HorizontalPager(state = pagerState, key = { it })`（`:266-270`），四个 tab 各自是独立 `@Composable`（`:271-276`）
- 底栏叠在 pager 之上，`align(BottomCenter)`，底部留 `12.dp + 导航栏 inset`（`:254`、`:280-284`）
- 联动只有两行：`selectedIndex = { pagerState.targetPage }`（`:285`）、`onSelected = { scope.launch { pagerState.animateScrollToPage(it) } }`（`:286`）
- 图标切换用 `Crossfade(200ms)` 在 filled 与 outlined 之间切（`:294-305`）
- 底部留白常量 `CONTENT_BOTTOM_INSET = 88.dp`（`:333-334`）

用 `targetPage` 而不是 `currentPage` 是关键：拖到一半时底栏就跟着变，松手前预览已经到位（`:285`）。

### C.6「灵活切换」具体指什么

把上面的实现归纳成五条可复制的机制，每条都能在代码里指到点：

1. **两套预设可切换，而不是一套动画调参**：`AOSP` 与 `MIUIX` 是两个不同 `NavTransition` 实例（`WeKitNavTransition.kt:6-9`），并在设置里持久化（`ThemeSettings.kt:199-202`）。用户可以在「安卓原生感」和「Miuix 风格」之间选。
2. **push、pop、手势预测三态分离**：`navDirectionalTransition(push, pop, predictivePop)`（`AospNavTransition.kt:225-229`），每态各有自己的时长、缓动、scrim 与回弹（`:39-41`、`:96-98`）。
3. **底栏与内容解耦**：底栏自己跑阻尼拖拽动画（`FloatingBottomBar.kt:261-315`），内容由 Pager 的 `targetPage` 驱动（`SettingsActivity.kt:285-286`），两者通过 `snapshotFlow` 单向同步（`FloatingBottomBar.kt:317-324`）。所以拖底栏不会重建页面，拖页面也不会重建底栏。
4. **转场只裁一侧圆角**：`AOSP` 模式裁四角、`MIUIX` 模式只裁前缘（`M3NavEffects.kt:18-23`）。前者读起来是「整张卡片进来」，后者是「新卡片从右侧盖上」。
5. **转场期间不吞输入**：`blockInputDuringTransition = false`（`M3NavEffects.kt:26`），配合 `CrossActivityPredictive` 的 `cancel` 分支（`AospNavTransition.kt:97`）实现「拖到一半反悔能弹回」。

没有的东西（避免照着不存在的功能去找）：

- 没有共享元素转场：`SharedTransitionLayout` / `sharedBounds` / `animateShared*` 在 `WeKit:app/src` 全库 grep 无命中
- 没有「共享轴」（shared axis X/Y/Z）语义的转场：位移只有 `CrossActivityDrift = 96.dp` 的横向漂移（`AospNavTransition.kt:36`），纵向只有手势跟随（`:249-263`）
- 没有 Compose Navigation（`androidx.navigation`）参与：路由完全走 Miuix 的 `NavBackStack` 加自定义 `Navigator`

### C.7 可直接借鉴的代码骨架

四段，都是从原文件抽出的最小可运行形态。原文行号见每段末尾。

骨架一：Navigator（含两级返回与防抖）

```kotlin
// 来源 WeKit:app/src/main/java/dev/ujhhgtg/wekit/ui/navigation/Navigator.kt:9-62
class Navigator(val backStack: NavBackStack) {
    fun push(key: NavKey) {
        if (backStack.lastOrNull() == key) return   // 防重复入栈
        backStack.add(key)
    }

    private var lastPopTime = 0L
    fun pop() {
        val now = System.currentTimeMillis()
        if (now - lastPopTime < 100) return          // 防连续返回
        if (backStack.size <= 1) return
        lastPopTime = now
        backStack.removeLastOrNull()
    }

    fun current(): NavKey? = backStack.lastOrNull()
    fun size(): Int = backStack.size
}

val LocalNavigator = staticCompositionLocalOf<Navigator> { error("LocalNavigator not provided") }
```

骨架二：NavDisplay 装配（转场 + 效果 + 两级返回）

```kotlin
// 来源 WeKit:.../activity/settings/SettingsActivity.kt:208-244 与 ui/navigation/M3NavEffects.kt:14-29
@Composable
fun SettingsRoot(onFinish: () -> Unit) {
    val backStack = rememberNavBackStack<SettingsRoute>(SettingsRoute.Main)
    val navigator = remember(backStack) { Navigator(backStack) }
    val pagerState = rememberPagerState(pageCount = { TAB_ITEMS.size })
    val scope = rememberCoroutineScope()

    CompositionLocalProvider(LocalNavigator provides navigator) {
        NavDisplay(
            backStack = backStack,
            onBack = { if (navigator.size() <= 1) onFinish() else navigator.pop() },
            transition = weKitNavTransition(ThemeSettings.pageTransitionAnimation),
            effects = rememberM3NavEffects(),
        ) {
            entry<SettingsRoute.Main> { MainPagerScreen(pagerState, /* … */) }
            entry<SettingsRoute.Category>(swipeDismiss = NavSwipeDirection.LeftToRight) { key ->
                CategoryDetailScreen(key.id, onBack = navigator::pop)
            }
        }
    }

    // 栈根 + 非首 tab：返回键先回首页，再退出
    BackHandler(enabled = navigator.size() == 1 && pagerState.currentPage != 0) {
        scope.launch { pagerState.animateScrollToPage(0) }
    }
}

@Composable
fun rememberM3NavEffects(): NavDisplayEffects {
    val cornerRadius = rememberDeviceCornerRadius(defaultRadius = 32.dp)
    val roundAll = ThemeSettings.pageTransitionAnimation == PageTransitionAnimation.AOSP
    return remember(cornerRadius, roundAll) {
        NavDisplayEffects(
            enableCornerClip = true,
            cornerClipRadius = cornerRadius,
            cornerClipMode = if (roundAll) NavCornerClipMode.All else NavCornerClipMode.Leading,
            dimAmount = 0.5f,
            backdropColor = MaterialTheme.colorScheme.surfaceContainer,
            blockInputDuringTransition = false,
        )
    }
}
```

骨架三：底栏与 Pager 的单向同步

```kotlin
// 来源 WeKit:.../SettingsActivity.kt:246-318 与 ui/content/FloatingBottomBar.kt:317-343
@Composable
fun MainPagerScreen(pagerState: PagerState, onOpenCategory: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val backdrop = rememberLayerBackdrop()          // 只模糊"页面内容"，不含底栏
    val barBottom = 12.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
            HorizontalPager(state = pagerState, key = { it }) { page ->
                when (page) { 0 -> HomePager(); 1 -> FeaturesPager(onOpenCategory); /* … */ }
            }
        }
        FloatingBottomBar(
            items = TAB_ITEMS,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = barBottom),
            selectedIndex = { pagerState.targetPage },                       // 用 targetPage，拖动中立即可见
            onSelected = { scope.launch { pagerState.animateScrollToPage(it) } },
            backdrop = backdrop,
            iconContent = { item, index, _ ->
                Crossfade(index == pagerState.targetPage, animationSpec = tween(200)) { on ->
                    Icon(if (on) item.filled else item.outlined, contentDescription = null)
                }
            },
            labelContent = { item, _ -> Text(stringResource(item.labelRes), fontSize = 11.sp) },
        )
    }
}
```

骨架四：自定义 push/pop/手势预测三态转场

```kotlin
// 来源 WeKit:.../animation/predictiveback/AospNavTransition.kt:23-41, 93-140, 225-244
private const val MIN_SCALE = 0.9f
private val Drift = 96.dp
private val Motion = NavMotion(programmatic = NavSettleSpec.Tween(450, FastOutExtraSlowIn))

private val Open: NavTransition = navGraphicsTransition(motion = Motion, scrim = { 0f }) { scope ->
    val depth = scope.relativeDepth
    if (depth <= 0f) {
        val p = (1f + depth).coerceIn(0f, 1f)                       // topProgress
        translationX = (1f - p) * with(scope.density) { Drift.toPx() }
        alpha = if (scope.role == NavRole.Incoming) {
            val settle = scope.settle
            if (settle != null) ((settle.elapsedMillis - 50f) / 83f).coerceIn(0f, 1f)   // 延迟淡入
            else ((p - 0.12f) / 0.71f).coerceIn(0f, 1f)
        } else 1f
    } else {
        translationX = -depth.coerceIn(0f, 1f) * with(scope.density) { Drift.toPx() }
    }
}

private val Predictive: NavTransition = navGraphicsTransition(
    opaqueDepth = 1f,
    motion = NavMotion(
        commit = NavSettleSpec.Tween(450, FastOutExtraSlowIn),
        cancel = NavSettleSpec.Spring(stiffness = 1500f),
    ),
) { scope ->
    val g = scope.gesture ?: return@navGraphicsTransition
    val travel = if (scope.settle?.phase == NavSettlePhase.Commit) g.progress else (1f - depth)
    val eased = BackGestureEasing.transform(travel.coerceIn(0f, 1f))
    val live = MIN_SCALE + (1f - MIN_SCALE) * (1f - eased)
    scaleX = snapScaleToPixelExtent(live * bounceScale(scope.settle, g), scope.layoutSize.width.toFloat())
    scaleY = scaleX
}

val AospNavTransition: NavTransition =
    navDirectionalTransition(push = Open, pop = Close, predictivePop = Predictive)
```

骨架五：像素对齐工具（转场不抖的前提）

```kotlin
// 来源 WeKit:.../NavTransitionGeometry.kt:7-19
fun snapScaleToPixelExtent(scale: Float, extent: Float): Float =
    if (extent > 0f) (scale * extent).roundToInt() / extent else scale

fun snapTranslationToPixelEdge(
    translation: Float, scale: Float, extent: Float, pivotFraction: Float = 0.5f,
): Float {
    if (extent <= 0f) return translation
    val edgeOffset = extent * pivotFraction * (1f - scale)
    return (translation + edgeOffset).roundToInt() - edgeOffset
}
```

---

## 附录：未验证清单

以下条目本机无法确认，写进方案时必须当场复核：

1. Miuix `miuix-nav-android:0.9.4-rc01` 在**本机 Gradle 缓存中不存在**（缓存只有 `miuix-core`、`miuix-preference`、`miuix-shader`、`miuix-squircle`、`miuix-ui` 的 `0.9.3`）。`NavDisplay` / `NavTransition` / `NavBackStack` / `DampedDragAnimation` 的真实 API 签名要靠联网解析或读 Miuix 源码确认。本文对 `NavDisplay`、`NavSwipeDirection`、`NavTransition` 的用法全部转述自 WeKit 调用点，未独立验证。
2. `third_party/lsplant` 与 `third_party/xz-embedded` 是**未 checkout 的子模块**（目录为空；`git ls-tree` 只给出 gitlink）。因此 LSPlant 的内部实现、`InitInfo` 的真实字段顺序、`lsplant::Hook` 的返回值语义都无法在本机核对，只有 WeKit 侧调用点可证。
3. `docker`/设备相关的行为（首次注入是否真的在 `postAppSpecialize` 前完成 `get_module_dir`、`module.apk` 的实际大小、热安装是否被各家 Root 管理器接受）需要真机。
4. `customize.sh:59-63` 的 `case $?` 疑似死代码（见 A.8），未在真实安装里验证可达性。
5. KdKit 侧没有被本报告检查的部分：`h5/`、`kit/`、`infra/` 下的注入相关脚本，以及 `signing/` 里的签名材料如何处理。免 root 内置方案的风险评估依赖这些，见 WEKIT-PORT.md 第 3 节。
6. Mochi `0.3.0` 的 `MochiTabScaffold` 是否支持 Pager 手势或自带页面转场：只能从 AAR 的类名看到 `GlassTabState` 有 drag/press/release 动画（`ui/feice/mochi/basic/GlassTabState` 等），**没有源码**，API 语义未验证。
