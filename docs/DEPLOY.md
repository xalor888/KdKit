# 部署方式

KdKit 有三条部署路径，按"你能提供什么环境"选一条就行：

| 你的设备 | 用哪种 | 覆盖范围 |
|---|---|---|
| 有 root（Magisk） | **Vector / LSPosed** | 全部 54 个功能 |
| 没有 root | **LSPatch 内嵌** | 全部 54 个功能 |
| 有 root，不想装 LSPosed | **Zygisk 模块** | 全部 54 个功能（2.0.5 起） |

前两条是主力；第三条 2.0.5 起也已可用并随 Release 发布。下面逐个说清楚怎么装、怎么验证、出问题怎么查。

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

点它**优先打开真正的模块设置界面**（模块的 Mochi/MIUIX `MainActivity` 应用界面，
按分组列出全部 55 个功能，自动跳过模块新手引导）。

- **同一用户/分身用户里已装独立 KdKit 时**：打开的是该用户自己的 `MainActivity`（不会被跨用户
  拉去主空间）。内置模式（LSPatch / Zygisk）下宿主会每 1.5 秒自动从本用户的 `KdConfigProvider`
  拉取开关变更；你在设置页拨完留在设置页 1~2 秒即可（宿主回前台后也会立即拉齐），不会把你从设置页拽回快对。
- **纯单包 LSPatch（没装独立 KdKit）或当前用户下打不开 `MainActivity` 时**：才回退弹出宿主内的
  原生内置设置页（白底原生对话框，55 个功能分组），它直接写**当前宿主实例自己**的 `kdkit_host`；
  双开 / 分身数据独立时各写各的数据目录。

**2.0.7 为什么不再弹原生页**：2.0.6 在内置模式下强制弹原生页，且在宿主 Activity 上启动不存在包时
会被 `BaseCacheHybridActivity` 吞掉 `ActivityNotFoundException` 导致回退失效；2.0.7 改为通过
`applicationContext.startActivity` 启动并精确 `catch` 回退。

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

内嵌模式（LSPatch / Zygisk）没有框架守护进程，`getRemotePreferences()` 返回空表，
模块把它们判为 `EMBEDDED_LOCAL`：

1. 在快对「我的 → 设置 → KdKit 模块设置」点开宿主内内置设置页
2. 拨开关 → `KdConfigBridge.writeValues` 直接写**当前宿主实例**的
   `SharedPreferences("kdkit_host")`，并同步内存 reader
3. 热开关 1~2 秒生效；冷开关下次冷启动由后台线程从这份 `kdkit_host` 补读

双开 / 应用分身「数据独立」时每个实例有自己的数据目录，内置设置页写在哪个实例里就只影响哪个实例。
独立设置应用（若另外安装）的 Intent 推送通道 `ConfigReceiver` / `KdConfigPush.push` 仍保留，
用于旧版本兼容 / 手动推送；**2.0.6 起内置模式的设置入口不再跳独立应用**。

日志链路：

```
[KdKit] config channel=EMBEDDED_LOCAL (framework=LSPatch 1.2)
[KdKit] host config set: 1 key(s)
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

**可用，覆盖全部 54 个功能**（2026-12-27 在快对 7.14.0 / 1920、Android 16 模拟器 + Magisk 内置 Zygisk 实测）：
`HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped`，开屏/广告位/会员推广拦截、
配置推送与冷重启保持均通过。loader 通过 LSPlant 跑完整 HookCore；只有 LSPlant 初始化失败时才退回
`ArtMethod.entry_point_` 硬桩（仅覆盖视频讲解门控）。

### 装（随 Release 发布）

下载 Release 里的 `KdKit-zygisk-<版本>.zip`：

- **Magisk**：先在 Magisk 设置里打开内置 Zygisk（或改用 ZygiskNext；两者不要同时开），
  在 Magisk app 里刷入 zip（或 `magisk --install-module KdKit-zygisk-<版本>.zip`），重启。
- **KernelSU**：KernelSU 本体不带 Zygisk，先装 ZygiskNext / ReZygisk（或使用 KernelSU Next 的内置
  Zygisk），再在 KernelSU app 里刷入 zip（或 `ksud module install KdKit-zygisk-<版本>.zip`），重启。
- 目前只提供 `arm64-v8a` loader（`zygisk/arm64-v8a.so`）。模块目录 `/data/adb/modules/kdkit_zygisk/`
  内含 `module.prop`、`kdkit.apk`、`zygisk/arm64-v8a.so`。
- 改开关：可选装同版本的独立 `KdKit-<版本>.apk`（设置应用），在它里面拨开关会把配置推送到宿主；
  不装则使用默认配置。

### 验证

```bash
adb logcat -d | grep -E "KdKitZygisk|KdKit   :" | grep -E "hidden api|HookCore audit|HostMap fp|RemoveSplashAd|VipPromo"
```

正常输出：

```
I KdKitZygisk: hidden api exemptions set
I KdKitZygisk: LSPlant ready: skip ArtMethod fallback (full HookCore path)
I KdKit   : HostMap fp side=SEVEN140 ok=41 mismatch=0 missing=0
I KdKit   : HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped
I KdKit   : RemoveSplashAd: blocked InitActivity.x (splash banner)
I KdKit   : VipPromo: hid on setText "会员专享3900万视频资源 搜一题会一题"
```

如果看到 `LSPlant not ready: start ArtMethod fallback`，说明当前进程 LSPlant 初始化失败，只剩
`video_explain_unlock` 门控；带 logcat 反馈。

### 自己打包

```bash
module/scripts/make_zygisk_zip.sh <KdKit.apk> <out.zip>
# 默认读取 module/app/build/outputs/apk/release/app-release.apk，NDK 自动探测
# （优先 29.0.14033849，其次 ANDROID_NDK_HOME / $ANDROID_HOME/ndk 最新版）
```

脚本会从 `module/zygisk/native` 现场编译 `libkdkit_zygisk.so`（必须包含 `inline_hook.cpp`），
校验 `zygisk_module_entry` 与无未定义项目符号，然后组装 `module.prop + kdkit.apk + zygisk/arm64-v8a.so`
并输出 SHA-256。CI 的 `release` workflow 对每个版本 tag 自动产出该 zip 并附到 Release。

### 关掉 / 卸载

```bash
adb shell 'touch /data/adb/modules/kdkit_zygisk/disable'   # 临时关闭
adb reboot
# 或在 Magisk / KernelSU 管理器里直接卸载模块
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

`相册 → Movies → KdKit`，文件名 `kdkit_<时间戳>.mp4`（MPEG-TS 分片无损重封装为标准 MP4，写 `video/mp4`；若流不是 H.264/AAC 等无法重封装时才回退 `.ts` 并在 Toast 明确提示路径）。

设置页「视频讲解下载」那一行会显示上次结果，点一下直接打开相册。

也可以用：
```bash
adb shell 'ls -la /sdcard/Movies/KdKit/'
```
