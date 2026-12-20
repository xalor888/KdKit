# KdKit Zygisk 模块
## 状态：**已跑通，覆盖全部 54 个功能**

2026-12-20 实测 `HookCore ready (54 features)` / `hooks 194 ok / 0 failed / 0 skipped`。

Zygisk 路径不再依赖 Vector / LSPosed。三条路径现在等价：

| 路径 | 覆盖 |
|---|---|
| Vector / LSPosed | 54/54 |
| LSPatch 内嵌（免 root） | 54/54 |
| **Zygisk 自给自足** | **54/54** |

### 五个关键突破

1. **`findLibartBase()` 取错段** —— 这个 ROM 上 libart 有两个 `off==0` 的映射
   （`r--s` 是 APEX verity 共享映射，`r--p` 才是真基址）。取错第一个 ⇒
   所有符号地址落在只读数据段 ⇒ 一调用就 `SEGV_ACCERR`。
   **这一条解释了之前所有"符号解析成功但一崩"的现象。**
2. **自己写 ARM64 inline hook 引擎**（`inline_hook.cpp`）—— shadowhook 找不到
   分支岛，但实测有 33 个候选空洞在 ±128MB 内。自己扫 maps + `MAP_FIXED_NOREPLACE`。
3. **`libxposed.api` 要 `implementation`** —— Zygisk 下没有框架提供这些类。
4. **`InMemoryDexClassLoader(ByteBuffer[])` 只让前两个 dex 可见** ——
   改成逐个 dex 建 loader 串父子链。
5. **`ZygiskEntry → Hooks` 的赋值要用反射** —— 跨 dex 直接引用会让 R8
   把类型编进错误的 dex 常量池。

### 架构

```
postAppSpecialize
  ├─ 逐个 dex 建 InMemoryDexClassLoader 父子链
  ├─ RegisterNatives
  ├─ attach() → nativeInitHook()
  │    ├─ inline hook 引擎找分支岛
  │    ├─ LSPlant Init → 1（用我们的引擎做 inline_hooker）
  │    └─ Hooks.iface = ZygiskXposed（反射）
  ├─ 12 个 ArtMethod 数据写 hook（视频 + 去截屏）
  └─ HookCore 54 features / 194 hooks 经 LSPlant
```

### 坑（都已修）

* `mprotect(RX)` 之后不能再写 ⇒ 池子保持 RW，写完 `flushPool()`
* **必须先 flush 池子再改目标函数**，反过来执行到 RW 页会 `SEGV_ACCERR`
* 目标函数 < 16 字节时改了会覆盖相邻函数 ⇒ 长度守卫
* 改完恢复目标页原权限，不留 RWX
* 从 `/data/app` 扫 lib 目录在 pre 阶段 `errno=13`（SELinux）⇒ 用 APK 里的 jniLibs


## 现状：**多目标 ArtMethod hook + `video_explain_unlock` 门控已打通（真机验证，2026-12-20）**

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

### 目标表：从「只钩 1 个」到 9 个（2026-12-20）

`artmethod_hook.cpp` 里有一张 `gT[T_COUNT]` 目标表，poller 逐个等类加载 → `GetMethodID`
→ 换 `entry_point_`。**9 个全部 `HOOK OK`**（真机日志见下）：

| # | target | 开关开时的桩动作 |
|---|---|---|
| 1 | `com.zybang.sdk.player.ui.component.mask.d#n(I)Z` | 返回 `false`（放行） |
| 2 | `com.zybang.sdk.player.ui.component.mask.d#m()V` | 跳过：不盖会员蒙层 |
| 3 | `com.zybang.sdk.player.ui.component.mask.d#h()V` | 跳过：不进「重新播放」完成态 |
| 4 | `MaskVipNormalView#showUpdateUIData()V` | 跳过：不刷新 VIP 蒙层数据 |
| 5 | `MultipleVideoBean#getUrl()Ljava/lang/String;` | 只观察：原值返回 + 打 URL 日志 |
| 6 | `MultipleVideoBean#setHasBuy(I)V` | 参数强制 1 |
| 7 | `MaskVipNormalView#setAdBtnShow(Z)V` | 参数强制 true |
| 8 | `MaskSVipNormalView#setAdBtnShow(Z)V` | 参数强制 true |
| 9 | `MaskSVipWebViewYinLiuView#setAdBtnShow(Z)V` | 参数强制 true |

（1-4 是 2026-12-20 补的「关键 4 个」；5 是 `getUrl` 观察；6-9 是对齐宿主
`VideoExplainUnlock` 的同类钩子，顺手补上。）

### 功能开关：HookCore 的等价物（`video_explain_unlock`）

`artmethod_hook.cpp` 里 `refreshGate()` 轮询（200ms，热开关）：

- 读 `<app_data_dir>/shared_prefs/kdkit_host.xml`（宿主 `SharedPreferences("kdkit_host")`）
  的 `<boolean name="video_explain_unlock" value="true|false" />`；
  没有就退到 `<app_data_dir>/shared_prefs/kdkit.xml`；
- 都没有这个 key → 取 KdKit 的 `defaultOn=false` → **不拦截，桩转发**；
- **开 → 桩拦截**（上表动作）；**关 → 桩转发原 `entry_point_`**（不是拦截，原方法照跑）；
- 状态变化打 `gate video_explain_unlock=0/1 (...)` 日志，1 秒内生效（不用重启宿主）。

### ⚠️ 转发（开关关）必须用汇编写 —— C 里 call 原 `entry_point_` 会 SIGSEGV

这是 2026-12-20 踩的新坑（真机 `signal 11`）：在 C 桩里
`((jboolean(*)(void*,void*,jint)) orig)(am, self, arg)` 直接调原 entry point，
gate 切 0 后第一次 `n()` 宿主就 `Process ... exited due to signal 11 (Segmentation fault)`。
原因：ART arm64 quick 调用约定里 **`x19` = `Thread*`（rSELF）**，是 callee-saved；
C 编译器会把 x19 拿去当局部变量 —— 原方法一读 rSELF 就崩。
**修法**：gate 检查 + 转发用一段手写汇编（`kdkit_stub_*` 是 `__asm__` 里的裸函数）：
只有一个 `adrp x16...; ldr w16...; cbnz` 判断 gate，gate 关时 **一个寄存器都不碰**
直接 `br x16` 到保存的原 entry point；gate 开才 `b` 进 C 处理函数（它只读参数/打日志/返回常量，
不调原方法）。`getUrl` 的桩是 `stp x19,x20` 保存后 `blr` 原函数（x19 原封不动）再回 C 打日志。
回退日志见 `work/evidence/7132/zygisk-multihook-2026-12-20.log`。

### 真机验证（emulator-5554，Android 16 arm64，2026-12-20）

`adb -s emulator-5554`，Magisk ramdisk 启动（`ps -A | grep -c magisk` ≥ 1），
push `libkdkit_zygisk.so` → reboot → `am start` 主界面 → 拍题答疑 → 相册导入
`/sdcard/DCIM/Camera/q2_math.jpg` → 结果页 → 「点击听老师讲题」→ VideoPlayerActivity。

**9 个 `HOOK OK`（同一进程 3073 的一次启动，字段同前）**：

```
I KdKitZygisk: HOOK OK: com.zybang.sdk.player.ui.component.mask.d#n(I)Z entry_point_ 0x797dc471b0 -> stub 0x7699c76fe0
I KdKitZygisk: HOOK OK: com.zybang.sdk.player.ui.component.mask.d#m()V entry_point_ 0x797dc47240 -> stub 0x7699c77010
I KdKitZygisk: HOOK OK: com.zybang.sdk.player.ui.component.mask.d#h()V entry_point_ 0x797dc47258 -> stub 0x7699c77040
I KdKitZygisk: HOOK OK: com.zybang.sdk.player.ui.component.mask.MaskVipNormalView#showUpdateUIData()V entry_point_ 0x797dc470a8 -> stub 0x7699c77070
I KdKitZygisk: HOOK OK: com.zybang.sdk.player.ui.model.MultipleVideoBean#getUrl()Ljava/lang/String; entry_point_ 0x797dc472b8 -> stub 0x7699c77220
I KdKitZygisk: HOOK OK: com.zybang.sdk.player.ui.model.MultipleVideoBean#setHasBuy(I)V entry_point_ 0x797dc471c8 -> stub 0x7699c770a0
I KdKitZygisk: HOOK OK: com.zybang.sdk.player.ui.component.mask.MaskVipNormalView#setAdBtnShow(Z)V entry_point_ 0x797dc471f8 -> stub 0x7699c77100
I KdKitZygisk: HOOK OK: com.zybang.sdk.player.ui.component.mask.MaskSVipNormalView#setAdBtnShow(Z)V entry_point_ 0x797dc47210 -> stub 0x7699c77160
I KdKitZygisk: HOOK OK: com.zybang.sdk.player.ui.component.mask.MaskSVipWebViewYinLiuView#setAdBtnShow(Z)V entry_point_ 0x797dc47228 -> stub 0x7699c771c0
```

**gate=1（`video_explain_unlock=true`）**——n 恒 false、getUrl 观察、过 16.8s 门：

```
I KdKitZygisk: gate video_explain_unlock=1 (.../kdkit_host.xml) prev=0
I KdKitZygisk: HOOKED MultipleVideoBean.getUrl() ->  (#1)
I KdKitZygisk: HOOKED MultipleVideoBean.getUrl() ->  (#2)
I KdKitZygisk: HOOKED MultipleVideoBean.getUrl() ->  (#3)
I KdKitZygisk: HOOKED mask.d.n(I)Z arg=141 -> false
I KdKitZygisk: HOOKED mask.d.n(I)Z arg=880 -> false
I KdKitZygisk: HOOKED mask.d.n(I)Z arg=1003 -> false
I KdKitZygisk: HOOKED mask.d.n(I)Z arg=42001 -> false      # 42 秒，远超 16.8s 门（早前一轮 gate=1 同 build 观测）
```

**gate=0（`video_explain_unlock=false`）**——转发回原方法，原门禁照常触发（不崩）：

```
I KdKitZygisk: gate video_explain_unlock=0 (.../kdkit_host.xml) prev=1
（随后 16.8s 处画面停、出现「新用户专享特惠，￥1.9开通会员」＝原 VIP 蒙层）
```
截图：`work/evidence/7132/zygisk-final-gate0-vipmask.png`（gate0 原样被拦）、
`work/evidence/7132/zygisk-final-gate1-25s.png`（gate1 25 秒仍在播）。
全程宿主进程 3073 没有死过（`ps -A | grep kuaidui`）。

### 安全设计（"不许把宿主搞崩"）

1. 写之前查 `/proc/self/maps`，ArtMethod 所在页必须**可写**，不可写就放弃；
2. 原 `entry_point_` 必须落在**可执行**页，否则说明偏移不对，放弃；
3. 写完读回校验，不一致立刻回滚；
4. 任何一步失败只打日志、不动别的东西 —— 干净降级；
5. 模块 `.so` **不能 dlclose**（桩在它里面），所以调用方跳过
   `DLCLOSE_MODULE_LIBRARY`；
6. `kdkit_probe_hook()` 探针**保留** —— LSPlant 依旧不初始化，避免半挂状态；
7. gate 关闭的「转发」走**汇编尾跳**（不碰 x19/Thread*，见上）——C 里 call 原入口会崩；
8. 每轮 poller 会看 `entry_point_` 有没有被 ART 改回来（JIT 重编译）→ 有就重新装。

### 已知限制

* 只改了 `entry_point_`，**没有**改 `data_`（JNI/quick 元数据）。
* 目标类/方法是**写死**在 `artmethod_hook.cpp` 的 gT 表里的（9 个），
  不是通用 hook API。
* 桩函数 ABI 假设 art quick 调用约定（`x0=ArtMethod*, x1=this, x2=arg0`，
  返回值 `w0`）。实测成立，但换 ART 版本要重新确认。
* **Zygisk 路径只覆盖 host `VideoExplainUnlock` 的 11 个钩子里的 9 个**：
  没做 `MultipleVideoAction.onAction` / `PlatformVerticalVideoAction.onAction`
  （要改 JSON 的 hasBuy/freePercent，整个 sanitize 没搬）、`VideoExplainLayer.loadUrlVideo`，
  也没有 WebView 注入通道（host 的 H5 第二道 10% 门 `GATE2_JS` 与 CSS）。
  所以它**还不是 host 全量方案的等价物**：能挡 n/m/h/showUpdateUIData 这条门，
  但 host 那层「把 JSON 洗成已购」的兜底没有。
* 只钩了 `setAdBtnShow` 三个实现类（照 host 的清单）；`n30.a.b` 的激励广告 gate 没钩。

完整的逐条死路记录见 `work/evidence/7132/SESSION.md` 的「Zygisk hook 引擎」一节；
本轮日志件 `work/evidence/7132/zygisk-multihook-2026-12-20.log`。

## 已经跑通的部分

```
onLoad
  → preAppSpecialize 命中 com.kuaiduizuoye.scan
  → 用 getModuleDir() 的 fd 读走 kdkit.apk（此时还是 root）
  → postAppSpecialize:
      ├─ 从 APK 的 lib/arm64-v8a/ 解出 3 个 .so，写到 app_data_dir/kdkit_libs/
      ├─ 自写 zip 解析取出 4 个 classes*.dex → InMemoryDexClassLoader
      ├─ RegisterNatives 绑上 nativeSetLibDir / nativeInitHook / nativeHook
      ├─ ZygiskEntry.attach() → shadowhook_init → LSPlant Init（probe 失败 → 放弃）
      └─ kdkit_start_artmethod_hook() → poller: 9 个目标 ArtMethod entry_point_ hook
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

4. **（2026-12-20）转发 stub 必须汇编尾跳**：C 里 `call` 原 `entry_point_` 会让
   `x19`（Thread*）被编译器占用 → SIGSEGV。`br x16` 一个寄存器都不动；
   见上「⚠️」一节。

## 文件

| 路径 | 作用 |
|---|---|
| `native/kdkit_zygisk.cpp` | Zygisk 入口：specialization、读 APK、解 dex、调 Kotlin、`kdkit_set_data_dir()` |
| `native/art_symbols.cpp` | libart 符号解析：dlsym → dynsym → mini symtab → 别名表 |
| `native/lsplant_bridge.cpp` | shadowhook + LSPlant 初始化与 hook 桥（probe 保留） |
| `native/artmethod_hook.cpp` | **ArtMethod `entry_point_` 数据写 hook**：gT 目标表(9) + gate 轮询 + 汇编桩/转发 |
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
