# 部署方式

KdKit 有三条部署路径，按"你能提供什么环境"选一条就行：

| 你的设备 | 用哪种 | 覆盖范围 |
|---|---|---|
| 有 root（Magisk） | **Vector / LSPosed** | 全部 54 个功能 |
| 没有 root | **LSPatch 内嵌** | 全部 54 个功能 |
| 有 root，不想装 LSPosed | **Zygisk 模块** | 目前只有视频讲解门禁 |

前两条是主力，第三条是实验性的。下面逐个说清楚怎么装、怎么验证、出问题怎么查。

---

## 一、有 root：Vector / LSPosed

### 装

1. 装框架：**Vector**（推荐，Android 16 上验证过）或 **LSPosed**
2. 装 KdKit：
   ```
   adb install -r KdKit-<版本>.apk
   ```
   或者在框架的「模块仓库」里加 `https://xalor888.github.io/KdKit/repo.json`，
   之后能在框架里直接看到更新
3. 框架里**启用 KdKit**，作用域勾选 **快对**（`com.kuaiduizuoye.scan`）
4. 强制停止快对，重新打开

### 验证装上了

```bash
adb logcat -d | grep -E "module loaded|HookCore audit"
```

应该看到：

```
module loaded (api=102, framework=Vector ...)
HookCore audit: ready 52/52 features, hooks 186 ok / 0 failed
```

`hooks N ok / M failed` 里 **failed 必须是 0**。有 failed 说明某个钩子的目标方法
在新版快对里改名了，日志里会有 `SKIPPED(fingerprint mismatch)`。

### 改配置

打开 KdKit 设置应用 → 拨开关 → **1~2 秒生效**（大部分是热开关，不用重启快对）。

---

## 二、没有 root：LSPatch 内嵌

原理：把 KdKit 的代码**打进快对 APK 里**，快对启动时自己加载。不需要框架守护进程。

### 准备

- `work/vendor/lspatch-jm.jar` —— **JingMatrix 的 LSPatch v1.2**
  （LSPosed 官方 v0.6 在 Android 16 上会 `NoSuchFieldError: AppBindData#compatInfo`，别用）
- 快对原版 APK（7.13.2）
- KdKit 的 `app-release.apk`

### 打包

```bash
java -jar lspatch-jm.jar -f -l 2 \
  -m KdKit-<版本>.apk \
  快对-7.13.2.apk \
  -o ./out
```

参数含义：
- `-f` 强制覆盖
- `-l 2` 本地模式（不用连电脑）
- `-m` 要内嵌的模块 APK

产物是 `out/com.kuaiduizuoye.scan-7.13.2-<code>-lspatched.apk`，约 69 MB。

### 装

```bash
adb install -r out/com.kuaiduizuoye.scan-7.13.2-<code>-lspatched.apk
adb install -r KdKit-<版本>.apk        # 设置应用照常装
```

**注意**：装了这个之后**不要再装原版快对**，两个签名不同会冲突。

### 验证

```bash
adb logcat -d | grep -E "module loaded|HookCore audit"
```

```
module loaded (api=102, framework=LSPatch 1.2)
HookCore audit: ready 52/52 features, hooks 188 ok / 0 failed
```

### 配置怎么同步

内嵌模式没有框架守护进程，`getRemotePreferences()` 返回空表。KdKit 走的是
**Intent 下行**：

1. 你在设置应用拨开关
2. 设置应用把配置打包成 JSON，塞进 `Intent` extra `kdkit_config`，拉起快对
3. 快对侧 `ConfigReceiver`（钩 `InitActivity.onCreate` / `MainActivity.onCreate`）
   读到 extra → 写内存 + 落 `SharedPreferences("kdkit_host")`
4. 下次冷启动，后台线程从 `kdkit_host` 补读

日志链路：

```
[KdKit] pushed 1 keys to host
[KdKit] config applied from push: 1 key(s)
[KdKit] ConfigReceiver: applied 1 key(s) from settings app
[KdKit] config loaded from host prefs: 1 key(s)
```

### 已知限制

- 重打包后**签名变了**，快对的签名校验、服务端设备指纹与官方包不同
- 登录态、支付这类走服务端的路径**不保证**
- 实测可用的：启动、拍题、视频讲解、去广告

---

## 三、有 root 不想装 LSPosed：Zygisk 模块

### 现状

**实验性**。只装了一个 hook（视频讲解的 10% 门禁），其余功能仍需要 Vector/LSPosed。

原因写在 `module/zygisk/README.md`：arm64 的 inline hook 要在目标函数 ±128MB
内放分支岛，libart 周围没有空洞，LSPlant 初始化会失败（`Alloc island for exit failed`）。
现在用的是 `ArtMethod.entry_point_` 数据写，绕开了这个限制，但只覆盖一个方法。

### 装

模块目录 `/data/adb/modules/kdkit_zygisk_skel/` 里有 `disable` 标记（默认关闭）。
启用：

```bash
adb root
adb shell 'rm -f /data/adb/modules/kdkit_zygisk_skel/disable'
adb shell 'rm -f /data/adb/modules/kdkit_zygisk_skel/zygisk/unloaded'
adb reboot
```

### 验证

```bash
adb logcat -d | grep KdKitZygisk
```

正常的输出长这样：

```
I KdKitZygisk: onLoad
I KdKitZygisk: preAppSpecialize hit: uid=10221 moduleDir=70
I KdKitZygisk: pre read kdkit.apk: 16051558 bytes
I KdKitZygisk: dex count=4
I KdKitZygisk: RegisterNatives -> 0
I KdKitZygisk: entry_point_ 实测偏移 = 24 (文档值 32)
I KdKitZygisk: HOOK OK: com.zybang.sdk.player.ui.component.mask.d#n(I)Z
I KdKitZygisk: HOOKED mask.d.n(I)Z arg=42008 -> false
```

关键三行：
- `entry_point_ 实测偏移 = 24` —— 运行期扫出来的，不是硬编码
- `HOOK OK` —— 装上了
- `HOOKED ... -> false` —— 真的在被调用

如果看到 `probe: hook failed ... 跳过 LSPlant`，那是**正常的** ——
探针拦住了半初始化的 LSPlant，否则宿主会崩。

### 更新模块

改了 `module/zygisk/native/` 的代码后：

```bash
NDK=$HOME/Library/Android/sdk/ndk/29.0.14033849
cd module/zygisk/native
$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android24-clang++ \
  -shared -fPIC -std=c++20 -O2 -static-libstdc++ -Iinclude -I. \
  kdkit_zygisk.cpp art_symbols.cpp lsplant_bridge.cpp artmethod_hook.cpp \
  third_party/liblzma-android.a \
  -o /tmp/libkdkit_zygisk.so -llog -lz -ldl

adb push /tmp/libkdkit_zygisk.so /data/adb/modules/kdkit_zygisk_skel/zygisk/arm64-v8a.so
adb push <KdKit.apk> /data/adb/modules/kdkit_zygisk_skel/kdkit.apk
adb shell 'chcon u:object_r:system_file:s0 /data/adb/modules/kdkit_zygisk_skel/zygisk/*.so'
adb reboot
```

### 关掉

```bash
adb shell 'touch /data/adb/modules/kdkit_zygisk_skel/disable'
adb reboot
```

---

## 四、出问题怎么查

### 钩子没装上

```bash
adb logcat -d | grep -E "SKIPPED|not found|failed" | grep KdKit
```

- `SKIPPED(fingerprint mismatch)` —— 快对换版了，钩子的目标方法签名变了。
  跑 `python3 kit/scripts/hostmap_fingerprint.py --diff <新解包树>` 看改名。
- `ClassNotFoundException` —— 类名不对，可能是版本不匹配。

### 开关拨了没反应

1. 先确认配置到了宿主：
   ```bash
   adb shell 'cat /data/data/com.kuaiduizuoye.scan/shared_prefs/kdkit_host.xml'
   ```
   （LSPatch 模式）或看 Vector 的远程配置。

2. 再看这个功能的钩子装没装：
   ```bash
   adb logcat -d | grep "feature on: <功能 id>"
   ```

3. 热开关是**调用点判定**，钩子常驻。如果钩子装了但没效果，说明判定点不对，
   或者宿主走了另一条路径。

### 抓取文件在哪

```bash
adb root
adb shell 'cat /data/data/com.kuaiduizuoye.scan/files/kdkit_capture.txt | tail -50'
```

诊断组的功能（`ad_probe` / `sign_observer` 等）会往这里写。
**不要**把这个文件传到公开渠道 —— 里面有请求签名。

### 视频讲解下载存哪

`相册 → Movies → KdKit`，文件名 `kdkit_<时间戳>.ts`。

设置页「视频讲解下载」那一行会显示上次结果，点一下直接打开相册。

也可以用：
```bash
adb shell 'ls -la /sdcard/Movies/KdKit/'
```
