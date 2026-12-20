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

> ⚠️ **打出来的这个包不要对外发布。**
> 它是把**快对**重新签名并内嵌模块的改包（含快对本体的全部代码）。
> 只给自己用，**别上传网盘、别发群、别放进 release** ——
> 公开仓库只发 `KdKit-<版本>.apk`（纯模块，不含快对）。
> 需要给别人的话，让对方自己按这节的方法打一遍。

**原理**：把 KdKit 的代码**打进快对 APK 里**，快对启动时自己加载。不需要 root，
不需要框架守护进程。代价是快对被重新签名了 —— 走服务端的功能（登录、支付）不保证。

**实测环境**：Android 16 / SDK 36，**没有 Magisk**，LSPatch JingMatrix v1.2 +
快对 7.13.2 (1910) + KdKit 2.0.0。完整记录在 `evidence/noroot-2026-12-20/README.md`。

---

### 你要准备什么

| 东西 | 从哪拿 |
|---|---|
| **LSPatch** | <https://github.com/JingMatrix/LSPatch/releases> 下载 `lspatch.jar`<br>**别用 LSPosed 官方 v0.6** —— 它在 Android 16 上会 `NoSuchFieldError: AppBindData#compatInfo` |
| **快对原版 APK** | 从手机里导出：`adb shell pm path com.kuaiduizuoye.scan` 拿到路径，再 `adb pull`<br>或者去 APKMirror / APKPure 下 7.13.2 |
| **KdKit 的 APK** | <https://github.com/xalor888/KdKit/releases> 下载 `KdKit-2.0.0.apk` |

三样东西放同一个目录，后面命令好写。

---

### 一条命令打包

仓库里有现成脚本：

```bash
module/scripts/pack_lspatch.sh
```

它会自动找最新的模块 APK 和 `work/apk_7132/` 下的 7.13.2 原版。输出长这样：

```
LSPatch  : .../work/vendor/lspatch-jm.jar
host     : .../work/apk_7132/com.kuaiduizuoye.scan-7.13.2.apk ( 48M)
module   : .../module/app/build/outputs/apk/release/app-release.apk ( 18M)
out      : .../work/noroot
sigbypass: level 2

产物 : .../work/noroot/com.kuaiduizuoye.scan-7.13.2-487-lspatched.apk
大小 :  66M (69129555 bytes)
```

### 手敲（不用脚本）

```bash
java -jar lspatch.jar -f -l 2 \
  -m KdKit-2.0.0.apk \
  com.kuaiduizuoye.scan-7.13.2.apk \
  -o ./out
```

| 参数 | 含义 |
|---|---|
| `-f` | 强制覆盖已有产物 |
| `-l 2` | 本地模式（不连电脑，模块直接嵌进去） |
| `-m` | 要内嵌的模块 APK |
| `-o` | 输出目录 |

产物是 `out/com.kuaiduizuoye.scan-7.13.2-<code>-lspatched.apk`，约 66~70 MB。

---

### 装

**只装一个包就行**：

```bash
# 1. 先卸掉原版快对（签名不同，装不上）
adb uninstall com.kuaiduizuoye.scan

# 2. 装打好包的快对 —— 就这一步
adb install -r out/com.kuaiduizuoye.scan-7.13.2-487-lspatched.apk
```

### 怎么改开关

快对里：**我的 → 设置 → 往下滚 → 「KdKit 模块设置」**。

点它直接弹出内置设置页（原生对话框，白底黑字），54 个功能按 5 个分组列出，
点一下即时生效，底部有「恢复推荐配置」。

**不需要装第二个 APK**。内置设置页是模块自己在宿主进程里画的。

> 如果你另外装了 KdKit 的独立设置应用，点那一行走的是它（界面更完整，
> 有图标、详情页、引擎切换）。两条路都通，装不装第二个包都能改开关。

**关键一步：迁移登录态。** 不迁的话拍题结果页会一直停在
「登录提醒 — 当前处于未登录状态」，连答案都出不来。

```bash
# 从旧版导出（装之前做）
adb shell 'su -c "cat /data/data/com.kuaiduizuoye.scan/shared_prefs/CommonPreference.xml"' \
  > CommonPreference.xml

# 装完之后导入
adb push CommonPreference.xml /sdcard/
adb shell 'su -c "cp /sdcard/CommonPreference.xml /data/data/com.kuaiduizuoye.scan/shared_prefs/"'
adb shell 'su -c "chown u0_a<UID>:u0_a<UID> /data/data/com.kuaiduizuoye.scan/shared_prefs/CommonPreference.xml"'
```

`CommonPreference.xml` 里的 `ACCOUNT_KDUSS` 就是登录票据。

> 没有 root 也没关系：LSPatch 打出来的包是 debuggable 的，
> `adb shell run-as com.kuaiduizuoye.scan cat shared_prefs/CommonPreference.xml` 能读能写。

---

### 验证装上了

```bash
adb logcat -d | grep -E "module loaded|HookCore audit"
```

应该看到：

```
module loaded (api=102, framework=LSPatch 1.2)
HookCore audit: ready 52/52 features, hooks 194 ok / 0 failed / 0 skipped
```

`failed` 必须是 0。

---

### 配置怎么同步

内嵌模式没有框架守护进程，`getRemotePreferences()` 返回空表。KdKit 走的是
**Intent 下行**：

1. 你在设置应用拨开关
2. 设置应用把配置打包成 JSON，塞进 `Intent` extra `kdkit_config`，拉起快对
3. 快对侧 `ConfigReceiver` 读到 extra → 写内存 + 落 `SharedPreferences("kdkit_host")`
4. 下次冷启动，后台线程从 `kdkit_host` 补读

日志链路：

```
[KdKit] pushed 1 keys to host
[KdKit] config applied from push: 1 key(s)
[KdKit] ConfigReceiver: applied 1 key(s) from settings app
[KdKit] config loaded from host prefs: 54 key(s)
```

> 2026-12-20 修过一个真 bug：`InitActivity` 是 `singleTask`，进程活着时第二次
> 推送走 `onNewIntent`，而 `ConfigReceiver` 只钩了 `onCreate` —— **第二次推送被
> 静默丢弃**。现在补了 `onNewIntent`，连推两次都生效。

---

### 已知限制

| 限制 | 说明 |
|---|---|
| **签名变了** | 走服务端校验的功能（登录续期、支付、部分活动）不保证能用 |
| **不能装原版** | 两个签名冲突，装了这个就得卸原版 |
| **升级要重打** | 每次 KdKit 或快对更新，都要重新跑一遍打包 |
| **`watermark_off` 未验证** | 它只在本地图片合成时触发，测试环境没走到那条路径 |

实测可用的：启动、拍题、视频讲解（不暂停 + 下载）、去广告、VIP 推广清理、跳过引导。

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
# 有 root 的机器
adb root
adb shell 'cat /data/data/com.kuaiduizuoye.scan/files/kdkit_capture.txt | tail -50'
```

**免 root（LSPatch）机器上 `adb root` 不成立**，两条路：

```bash
# ① 机器上有 su（模拟器 / 部分真机）
adb shell 'su 0 cat /data/data/com.kuaiduizuoye.scan/files/kdkit_capture.txt | tail -50'

# ② 什么都没有：先把宿主设成 debuggable 再重打（代价是能被调试，别用于日常）
module/scripts/pack_lspatch.sh -d      # 或 java -jar ... -d
adb shell 'run-as com.kuaiduizuoye.scan cat files/kdkit_capture.txt | tail -50'
```

诊断组的功能（`ad_probe` / `sign_observer` 等）会往这里写。
**不要**把这个文件传到公开渠道 —— 里面有请求签名。

> 排查提示：`grep` 返回 0 行**不等于没写入**。读不到 `/data/data` 时
> `cat` 会报 permission denied，别把「读不到」当成「没生效」——
> 本轮就踩过一次。

### 视频讲解下载存哪

`相册 → Movies → KdKit`，文件名 `kdkit_<时间戳>.ts`。

设置页「视频讲解下载」那一行会显示上次结果，点一下直接打开相册。

也可以用：
```bash
adb shell 'ls -la /sdcard/Movies/KdKit/'
```
