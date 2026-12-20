# KdKit Zygisk 模块

## 现状：**检测到不支持就干净跳过**（Android 16）

loader、dex 加载、ART 符号解析、shadowhook 初始化全部打通，最后一步
shadowhook 装不上 —— 真正的原因是 **`Alloc island for exit failed`**：
arm64 的 inline hook 需要在目标函数 ±128MB 内找一块空地放分支岛，
libart 周围没有这样的空洞。

之前以为是 SELinux 的 `execmod` 拒绝，`setenforce 0` 之后照样失败才定位到这里。

**关键设计**：`kdkit_lsplant_init()` 里先做一次**探针 hook**。探针失败就
根本不调 `LSPlant::Init()` —— 因为 Init 内部会 hook 十几个 ART 函数，
中途失败会留下半挂状态，之后 ART 一调用就 SIGSEGV（实测把宿主和 zygote
一起带崩过）。现在探针拦住之后，宿主正常启动：

```
W KdKitZygisk: probe: hook failed (Alloc island for exit failed) -> 放弃 LSPlant
E KdKitZygisk: 这个进程不允许改代码页，跳过 LSPlant（Zygisk 路径不可用）
I KdKit       : HookCore gates: hot=50 effective-on=38 effective-off=12
```

也就是说 **Zygisk 路径不可用时，KdKit 主体照常工作**（这时由 Vector 提供 hook 能力）。

模块目录里留了 `disable` 标记；正常使用请走 **Vector 2.2（root）** 或
**LSPatch 内嵌（免 root）** 两条路。

完整的逐条死路记录见 `work/evidence/7132/SESSION.md` 的「Zygisk hook 引擎」一节。

## 已经跑通的部分

```
onLoad
  → preAppSpecialize 命中 com.kuaiduizuoye.scan
  → 用 getModuleDir() 的 fd 读走 kdkit.apk（此时还是 root）
  → postAppSpecialize:
      ├─ 从 APK 的 lib/arm64-v8a/ 解出 3 个 .so，写到 app_data_dir/kdkit_libs/
      ├─ 自写 zip 解析取出 4 个 classes*.dex → InMemoryDexClassLoader
      ├─ RegisterNatives 绑上 nativeSetLibDir / nativeInitHook / nativeHook
      └─ ZygiskEntry.attach() → shadowhook_init → LSPlant Init
```

## 三个必踩的坑

1. **模块 .so 的 `$ORIGIN` 是空路径**。Magisk 用
   `android_dlopen_ext("/jit-cache", ANDROID_DLEXT_USE_LIBRARY_FD)` 从 memfd
   加载模块，`DT_NEEDED` 里的依赖全找不到 → 模块被标 `zygisk/unloaded`。
   依赖库必须运行期按绝对路径 `dlopen`。

2. **依赖库不能放 `/data/adb`**。specialization 之后进程是 `untrusted_app`，
   读不了 adb 目录（linker 报 `library not found`，不是 permission denied）。
   也不能在 `preAppSpecialize` 往 app 数据目录写（还在 zygote 域，`EACCES`）。
   只能在 `postAppSpecialize` 里从内存中的 APK 解出来、写进 app 自己的目录。

3. **ART 符号在 `.gnu_debugdata` 里，而且带 `.__uniq` 后缀**。
   Android 16 的 libart 只导出 25 个符号，LSPlant 要的 43 个基本都不在。
   压缩的 mini symtab 在 section header 里，而 section header 表**不在任何
   PT_LOAD 里**（内存镜像读不到），必须读磁盘上的 libart.so。
   解 xz 不能用系统的 `/system/lib64/liblzma.so`（那是 7-Zip 的 SDK，
   没有 `lzma_stream_decoder`），要静态链 xz 5.6.3。
   符号名带 `.__uniq.<hash>`（LTO 改名），比较时要剥掉。

## 文件

| 路径 | 作用 |
|---|---|
| `native/kdkit_zygisk.cpp` | Zygisk 入口：specialization、读 APK、解 dex、调 Kotlin |
| `native/art_symbols.cpp` | libart 符号解析：dlsym → dynsym → mini symtab → 别名表 |
| `native/lsplant_bridge.cpp` | shadowhook + LSPlant 初始化与 hook 桥 |
| `native/prebuilt/arm64-v8a/` | 预编译 `liblsplant.so`（打过 JIT 可选化补丁）、`libshadowhook.so`（自己编的 2.0.1，含 execmod 规避）、`libshadowhook_nothing.so` |
| `native/third_party/liblzma-android.a` | 静态 xz 5.6.3（解 `.gnu_debugdata` 用） |

## 构建

```bash
NDK=$HOME/Library/Android/sdk/ndk/29.0.14033849
$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android24-clang++ \
  -shared -fPIC -std=c++20 -O2 -static-libstdc++ \
  -Inative/include -I. \
  native/kdkit_zygisk.cpp native/art_symbols.cpp native/lsplant_bridge.cpp \
  native/third_party/liblzma-android.a \
  -o /tmp/libkdkit_zygisk.so -llog -lz -ldl
```

部署（root 设备）：

```bash
adb push /tmp/libkdkit_zygisk.so /data/adb/modules/kdkit_zygisk_skel/zygisk/arm64-v8a.so
adb push <app-release.apk>      /data/adb/modules/kdkit_zygisk_skel/kdkit.apk
adb shell 'chcon u:object_r:system_file:s0 /data/adb/modules/kdkit_zygisk_skel/zygisk/arm64-v8a.so /data/adb/modules/kdkit_zygisk_skel/kdkit.apk'
adb shell 'rm -f /data/adb/modules/kdkit_zygisk_skel/zygisk/unloaded'
adb reboot
```
