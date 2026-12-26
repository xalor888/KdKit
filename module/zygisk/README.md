# KdKit Zygisk 模块

快对（`com.kuaiduizuoye.scan`）的 Zygisk 自给自足增强模块：不依赖 LSPosed / Vector，
通过原生 Zygisk loader 在宿主进程里加载本模块 APK 的 dex，用 LSPlant 跑完整 `HookCore`
（54 个功能，与 LSPosed/Vector、LSPatch 同一套代码）。

## 状态

- **2026-12-27 实测（快对 7.14.0 / 1920，Android 16 arm64 模拟器 + Magisk 30.7 内置 Zygisk）**：
  - `LSPlant init = true` / `LSPlant ready: skip ArtMethod fallback`
  - `HostMap fp side=SEVEN140 ok=41 mismatch=0 missing=0`
  - `HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped`
  - 冷启动：`RemoveSplashAd: blocked InitActivity.x`、`blocked ad slot read`、`VipPromo` 隐藏/拦截生效
  - 配置推送：`ConfigReceiver: applied N key(s) from settings app` → 写宿主 `kdkit_host.xml`；
    冷重启 `config loaded from host prefs: N key(s)` 并补启停 `hot=false` 功能
- 仅提供 `arm64-v8a` loader。依赖 Zygisk 环境：Magisk 内置 Zygisk、ZygiskNext / ReZygisk
  （KernelSU 需先装其中之一；KernelSU Next 可用内置 Zygisk）。

## 发布物

Release 里的 `KdKit-zygisk-<版本>.zip`，结构：

```
module.prop                        id=kdkit_zygisk
kdkit.apk                          模块本体（4 dex + jniLibs 依赖库，与 KdKit-<版本>.apk 同一份）
zygisk/arm64-v8a.so                原生 loader（由 module/zygisk/native 编译）
customize.sh                       安装时设权限
META-INF/com/google/android/...    Magisk 安装入口
```

刷入后模块位于 `/data/adb/modules/kdkit_zygisk/`。改开关可选装独立 `KdKit-<版本>.apk`。

## 链路

```
Magisk/KernelSU Zygisk
  → preAppSpecialize（root）：用 getModuleDir() 的 fd 读 kdkit.apk 到内存
  → postAppSpecialize（app uid）：
      ├─ VMRuntime.setHiddenApiExemptions（hidden API 豁免）
      ├─ 从 APK 解出 liblsplant/liboat_hook64/libshadowhook 到 app 私有目录 kdkit_libs/
      ├─ 把 kdkit.apk 写到 app 目录（留档）
      ├─ 全部 dex 一起塞进 InMemoryDexClassLoader(ByteBuffer[], parent)
      ├─ RegisterNatives（nativeSetLibDir / nativeInitHook / nativeUnhook / nativeHook）
      ├─ ZygiskEntry.attach()：LSPlant Init（自带 ARM64 inline hook + libart 符号解析）
      │    → Hooks.iface = ZygiskXposed → 轮询宿主 PathClassLoader → HookCore.start()
      └─ LSPlant 就绪时跳过 ArtMethod 硬桩；失败才退回 9 个 ArtMethod 硬桩（仅视频讲解门控）
```

### 关键修复（2.0.5）

1. **补齐 `inline_hook.cpp` 编译**：漏编时 loader 有未定义符号 `kdkit_inline_hook_probe`，
   Zygisk dlopen 直接失败；打包脚本现在会校验导出/未定义符号。
2. **`libxposed.api` 改为 `implementation`**：Zygisk 下没有框架提供 API 类，
   `compileOnly` 会让 `ZygiskXposed` 报 `NoClassDefFoundError: Lio/github/libxposed/api/XposedInterface;`。
3. **dex 用单个 `InMemoryDexClassLoader(ByteBuffer[], parent)`**：未 minify 的 APK 里
   KdKit 类（classes3）与 Kotlin stdlib（classes4）互相依赖（`kotlin.Function` 在 classes3），
   父子链总有方向看不见；单个 DexPathList 与正常安装一致。
4. **真正启动 `HookCore.start()`**：`ZygiskEntry` 轮询到宿主 PathClassLoader（`ActivityThread.mBoundApplication.info`）
   后用反射启动 HookCore；此前只设置了 `Hooks.iface`，只有 ArtMethod 硬桩在跑。
5. **LSPlant 正确契约 + 多钩子链**：LSPlant `Hook(target, hooker_object, callbackMethod)` 的
   `callbackMethod` 必须是 `hooker_object` 类上的 `Object callback(Object[])`；同一方法只能 Hook
   一次，`ZygiskXposed.MultiHook` 在回调里串联多个功能 hooker；`backup` 是实例 Method，
   非静态/构造器用 `invoke(thisObject, args...)`，静态用 `invoke(null, args...)`。
6. **`RegisterNatives` 4 个方法全注册**（原来只传 3 个，`nativeHook` 未绑定）。
7. **hidden API 豁免**：`Process.killProcessQuiet` 等 hidden 方法在 Zygisk 路径默认不可反射，
   `ExitGuard` 会少 1 条钩子；`setHiddenApiExemptions(["L"])` 后恢复 5/5。

## 构建

```bash
# 一键编译 loader + 打包（NDK 自动探测，优先 29.0.14033849）
module/scripts/make_zygisk_zip.sh \
  module/app/build/outputs/apk/release/app-release.apk \
  work/KdKit-zygisk-<version>.zip
```

手动编译 loader：

```bash
NDK=$HOME/Library/Android/sdk/ndk/29.0.14033849
cd module/zygisk
$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android24-clang++ \
  -shared -fPIC -std=c++20 -O2 -static-libstdc++ \
  -Inative/include -I. \
  native/kdkit_zygisk.cpp native/art_symbols.cpp native/lsplant_bridge.cpp \
  native/artmethod_hook.cpp native/inline_hook.cpp \
  native/third_party/liblzma-android.a \
  -o /tmp/libkdkit_zygisk.so -llog -lz -ldl
```

## 待改进

- 仅 `arm64-v8a`；32 位 ABI 未打包。
- 冷启动时 loader 要 1 秒多加载/初始化，极早期（Application.onCreate 之前）的宿主逻辑可能
  在钩子装好前执行；实测 7.14.0 开屏/广告位/会员推广拦截正常，但如果某些机型上开屏抢先，
  可反馈 logcat 再优化预热。
- `ZygiskXposed.getInvoker` / `hookClassInitializer` / `replaceHook` 未实现（当前 54 个功能未用到）。
