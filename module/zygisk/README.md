# KdKit Zygisk 模块

## 现状：**hook 引擎已打通（真机验证）** —— 走 ArtMethod entry_point_ 数据写

shadowhook / LSPlant 那条路**走不通**，原因已经定位清楚：arm64 的 inline hook
需要在目标函数 ±128MB 内找一块空地放分支岛，`libart` 周围没有这样的空洞 ⇒
`Alloc island for exit failed`。任何"在 libart 旁边弄一块可执行内存"的尝试
（mprotect RWX / 两段式 / memfd+mremap / 整段 PT_LOAD+mremap / mmap MAP_FIXED）
都会让宿主 SIGSEGV。

**换的思路**：不碰代码页，改**数据**。

ART 里每个方法是一个 `art::ArtMethod` 对象（普通可写数据），它的
`entry_point_` 字段就是"调用这个方法时跳到哪"。把这个指针改掉 = 改一个
函数指针，**没有距离限制**，所以不需要分支岛、不需要 mmap、不需要 mprotect。
桩函数直接放在我们模块 `.so` 自己的 `.text` 里（本来就 RX）。

### 偏移是实测出来的，不是猜的

文档写的 `entry_point_@32` 在 Android 16 的 libart 上**不对**。运行期把
`ptr_sized_fields_` 区间每个 8 字节槽都读出来、按"哪个槽落在可执行页"定位：

```
I KdKitZygisk: --- ArtMethod 0x76c0252b70 layout ---
I KdKitZygisk:   +16: 0x767e5d2c84
I KdKitZygisk:   +24: 0x7a67dc6120   <== EXEC
I KdKitZygisk:   +32: 0x18280001026936d8
I KdKitZygisk:   +40: 0xffff001600004d1e
I KdKitZygisk:   +48: 0x767e5d3730
I KdKitZygisk: entry_point_ 实测偏移 = 24 (文档值 32)
I KdKitZygisk: HOOK OK: com.zybang.sdk.player.ui.component.mask.d#n(I)Z entry_point_ 0x7a67dc6120 -> stub 0x776be3000c
```

### 真机验证（emulator-5554，Android 16 arm64）

桩函数会打日志，所以"hook 真的在跑"有直接证据 —— 每秒一次、参数是毫秒进度：

```
I KdKitZygisk: HOOKED mask.d.n(I)Z arg=992 -> false
I KdKitZygisk: HOOKED mask.d.n(I)Z arg=2008 -> false
...
I KdKitZygisk: HOOKED mask.d.n(I)Z arg=45005 -> false     # 45 秒，远超 10% 门
```

`videoTime=168` ⇒ 10% 门 = **16.8 秒**。日志跑到 45 秒、55 次调用全部返回
`false`，画面在 31 秒时手写「①同时(+)(-)同一个数 ②同…」仍在继续，
**没有暂停、没有 VIP 蒙层、没有跳购买页**，宿主进程 PID 全程不变、无 SIGSEGV。

### 安全设计（"不许把宿主搞崩"）

1. 写之前查 `/proc/self/maps`，ArtMethod 所在页必须**可写**，不可写就放弃；
2. 原 `entry_point_` 必须落在**可执行**页，否则说明偏移不对，放弃；
3. 写完读回校验，不一致立刻回滚；
4. 任何一步失败只打日志、不动别的东西 —— 干净降级；
5. 模块 `.so` **不能 dlclose**（桩在它里面），所以调用方跳过
   `DLCLOSE_MODULE_LIBRARY`；
6. `kdkit_probe_hook()` 探针**保留** —— LSPlant 依旧不初始化，避免半挂状态。

### 已知限制

* 只改了 `entry_point_`，**没有**改 `data_`（JNI/quick 元数据）。对本例这种
  "整个方法恒返回 false"够用；要拿原方法参数做逻辑的话需要再处理。
* 目标类/方法是**写死**在 `artmethod_hook.cpp` 里的（最小验证目标），
  不是通用 hook API。
* 桩函数 ABI 假设 art quick 调用约定（`x0=ArtMethod*, x1=this, x2=arg0`，
  返回值 `w0`）。实测成立，但换 ART 版本要重新确认。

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
| `native/artmethod_hook.cpp` | **ArtMethod `entry_point_` 数据写 hook**（绕开 ±128MB 分支岛；含布局实测与安全校验） |
| `native/prebuilt/arm64-v8a/` | 预编译 `liblsplant.so`（打过 JIT 可选化补丁）、`libshadowhook.so`（自己编的 2.0.1，含 execmod 规避）、`libshadowhook_nothing.so` |
| `native/third_party/liblzma-android.a` | 静态 xz 5.6.3（解 `.gnu_debugdata` 用） |

## 构建

```bash
NDK=$HOME/Library/Android/sdk/ndk/29.0.14033849
$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android24-clang++ \
  -shared -fPIC -std=c++20 -O2 -static-libstdc++ \
  -Inative/include -I. \
  native/kdkit_zygisk.cpp native/art_symbols.cpp native/lsplant_bridge.cpp \
  native/artmethod_hook.cpp \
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
