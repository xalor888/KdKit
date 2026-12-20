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

**实测环境**：AVD `kd3`（Android 16 / SDK 36，**没有 Magisk**）+ LSPatch JingMatrix v1.2
+ 快对 7.13.2 (1910) + KdKit 1.9.1 (71)。
完整实测记录（含每条日志与截图）在 `evidence/noroot-2026-12-20/README.md`。

### 准备

- `work/vendor/lspatch-jm.jar` —— **JingMatrix 的 LSPatch v1.2**
  （LSPosed 官方 v0.6 在 Android 16 上会 `NoSuchFieldError: AppBindData#compatInfo`，别用）
- 快对原版 APK：`work/apk_7132/com.kuaiduizuoye.scan-7.13.2.apk`
- KdKit 的 `app-release.apk`（`module/app/build/outputs/apk/release/`）

### 打包

一条命令，自动找最新的模块 APK 和 7.13.2 原版：

```bash
module/scripts/pack_lspatch.sh
```

```
LSPatch  : .../work/vendor/lspatch-jm.jar
host     : .../work/apk_7132/com.kuaiduizuoye.scan-7.13.2.apk ( 48M)
module   : .../module/app/build/outputs/apk/release/app-release.apk ( 15M)
out      : .../work/noroot
sigbypass: level 2

产物 : .../work/noroot/com.kuaiduizuoye.scan-7.13.2-487-lspatched.apk
大小 :  66M (69129555 bytes)
```

参数：

| 参数 | 含义 |
|---|---|
| （无） | 自动找最新 `app-release.apk` + `work/apk_7132/` 下的 7.13.2 |
| `-s LEVEL` | 签名绕过级别，默认 **2**（pm + openat）。3 会 instrument 原生读 APK，宿主可能自检出来 |
| `-o DIR` | 输出目录，默认 `work/noroot` |
| `-m APK` | 指定模块 APK |
| `-j JAR` | 指定 lspatch jar（也可用 `LSPATCH_JAR` 环境变量） |
| `某版本.apk` | 指定宿主 APK |

jar 不存在时会打印下载地址并退出 1，不会静默继续。

等价的手敲命令（脚本做的就是这件事）：

```bash
java -jar work/vendor/lspatch-jm.jar -f -l 2 \
  -m module/app/build/outputs/apk/release/app-release.apk \
  work/apk_7132/com.kuaiduizuoye.scan-7.13.2.apk \
  -o work/noroot
```

参数含义：`-f` 强制覆盖；`-l 2` 签名绕过级别；`-m` 要内嵌的模块 APK；`-o` 输出目录。

### 装

```bash
adb -s <设备> install -r module/app/build/outputs/apk/release/app-release.apk
adb -s <设备> install -r work/noroot/com.kuaiduizuoye.scan-7.13.2-487-lspatched.apk
```

**注意**：装了这个之后**不要再装原版快对**，两个签名不同会冲突。

### 验证

```bash
adb -s <设备> logcat -d | grep -E "module loaded|HookCore audit"
```

实测输出：

```
module loaded (api=102, framework=LSPatch 1.2)
HookCore audit: ready 52/52 features, hooks 194 ok / 0 failed / 0 skipped
HookCore gates: hot=50 effective-on=20 effective-off=30
```

`hooks <N> ok / 0 failed` 是硬指标：只要 `failed` 不是 0，就说明有钩点没挂上
（下面「已知限制」里记了一个曾经长期存在的 1 failed，已修）。

### 六个功能的验证结果

在 `emulator-5556`（无 Magisk）上逐个实测，证据见 `evidence/noroot-2026-12-20/`。

| 功能 | 结果 | 证据 |
|---|---|---|
| `skip_onboarding` | **成立** | 三条引导页自动点掉，`ok=true`，直接进首页 |
| `rm_splash` | **成立** | 每次冷启 `SPLASH blocked InitActivity.x` |
| `rm_vip_promo` | **成立** | `PROMO hid "会员专享3900万视频资源…"` / `"新用户特惠 ¥1.9开通会员"` |
| `video_explain_unlock` | **成立**（A/B 对照） | 关=加载 `vip-player-mask`(freePercent=0.1) + `vip-video-mask`；开=无遮罩，播到结束 |
| `video_explain_download` | **成立** | 5/5 分片，1,449,104 字节，拉回验证是 h264 1920×1080 / 50s |
| `watermark_off` | **未验证** | 钩子装上但触发路径没走到，见下 |

#### `skip_onboarding`

清数据后冷装，抓取文件 `files/kdkit_capture.txt`：

```
18:08:46.022 ONBOARD clicked='同意并使用' label=隐私政策 #1 ok=true
18:08:46.786 ONBOARD clicked='已满14岁' label=青少年守护 #2 ok=true
18:08:47.992 ONBOARD clicked='暂不设置' label=身份选择 #3 ok=true
```

#### `rm_splash` / `rm_vip_promo`

```
18:08:46.806 SPLASH blocked InitActivity.x
18:09:05.760 === PROMO hid "会员专享3900万视频资源 搜一题会一题"
18:09:08.756 === PROMO hid "新用户特惠 ¥1.9开通会员"
18:09:49.031 POPWIN seen type=winVIPBottom block=true action=BLOCK
```

> 那两行 `PROMO hid` 每 3 秒重复一次，是**宿主自己的轮播在重设文案**，不是钩子自激
> （`VipPromo: hid promo` 计数为 0，说明走 `setText` 那条而不是滚动遍历那条）。

#### `video_explain_unlock`

同一张自绘数学题（`解方程 2x+5=13`）→ 相册导入 → 结果页 →「点击听老师讲题」。

开关 **ON**：

```
18:39:19.535 VEXPLAIN sanitize hasBuy=1 freePercent=1
18:39:31.029 VEXPLAIN gate n(int)
```

播放 105 秒后仍在 `VideoPlayerActivity`，**没有**加载任何 VIP 遮罩页。

开关 **OFF**（其它不变）：

```
chromium: "[KdKit] injected into .../vip-player-mask-032c992a-hycache.html?...&freePercent=0.1&..."
chromium: "[KdKit] injected into .../vip-video-mask-3c9453b5-hycache.html?...&btntxt=立即开通&tip=新客首月1.9元..."
```

⇒ 钩子确实是那个变量。

> 视频画面 `screencap` 抓不到（受保护 surface：两次截图 md5 完全相同、时钟不走），
> 所以判据用**日志里有没有加载 VIP 遮罩页**——这比截图更硬，遮罩是宿主自己决定要不要加载的。

#### `video_explain_download`

```
18:32:57.258 VEDL start https://apivip.zuoyebang.com/vipvideoui/innerv2/hls_20131aeb....m3u8?p=...
18:32:57.637 VEDL playlist segments=5 ENDLIST aes=true
18:32:57.720 VEDL key-ok
18:32:58.583 VEDL done 5/5 bytes=1449104 aes=true saved=true
```

落盘 `/sdcard/Movies/KdKit/kdkit_*.ts`；拉回本机 `ffprobe`：`h264 1920x1080 duration=50.0`，
188 字节 TS 包对齐率 99.94% ⇒ 能播的真视频。

#### `watermark_off` —— 没验证出来

钩子装上了（`hooked ctor wx.l.<init> (from ov.l) [gate=watermark_off]`，
`WatermarkOff installed (hooks=1, writing=false)`），但抓取文件里 `WATERMARK` 计数始终 0。

这个功能钩的是图片合成对象 `cu.l`（运行时 `ov.l`→`wx.l`）的**构造器**，
只有走「本地合成并导出图片」才会 new 它。试了三条路都没进到合成：

1. 「去手写」→ 相册导入 →「收藏到错题本（1）」：**收藏成功**，
   但那是**服务端**保存，客户端没做本地合成；
2. 「作业检查」→ 相册导入：进了 `FuseSearchPortraitResultV3Activity`，同样没构造；
3. 「去手写」→「试卷还原」→ 相册导入：卡在图片预览页，「确认」一直是灰的。

⇒ 钩点本身装上、没报错，但**没有真机证据说它生效**，如实标未验证。
要验证需要一条真正走 `/kdapi/image/combine` 的路径。

### 配置怎么同步

内嵌模式没有框架守护进程，`getRemotePreferences()` 返回空表。KdKit 走的是
**Intent 下行**：

1. 你在设置应用拨开关
2. 设置应用把配置打包成 JSON，塞进 `Intent` extra `kdkit_config`，拉起快对
3. 快对侧 `ConfigReceiver`（钩 `InitActivity` / `MainActivity` 的
   `onCreate` **和** `onNewIntent`）读到 extra → 写内存 + 落
   `SharedPreferences("kdkit_host")`
4. 下次冷启动，后台线程从 `kdkit_host` 补读

实测日志链路：

**冷启动推送（宿主没在跑）**

```
设置应用: [KdKit] pushed 54 keys to host
宿主进程: ConfigReceiver: activity ...InitActivity intent=... dat=kdkit://push/... (has extras)
          [KdKit] host config applied: 54 key(s)
          [KdKit] config applied from push: 54 key(s)
          ConfigReceiver: applied 54 key(s) from settings app
```

**重启不丢**（`am force-stop` 再冷启）

```
W: 远程配置为空（内置模式？），等设置应用推送      ← 启动路径不做 I/O
[KdKit] config loaded from host prefs: 54 key(s)  ← 后台线程补读回来
```

54 个键全部恢复。

**热推送（宿主进程活着）**——这条本轮修过，见下。

### 本轮修掉的两个缺陷

#### 1. 热推送丢配置（`onNewIntent` 从没钩）

**现象**：宿主进程活着时连推两次（`rm_splash` false→true），只生效第一次，
`kdkit_host.xml` 里 `rm_splash` 停在 `false`，日志只有 1 条 `ConfigReceiver: applied 1 key(s)`。

**根因**：`InitActivity` 是 `launchMode="singleTask"`，进程活着时再推配置走
`onNewIntent`，**不会**再调 `onCreate`；而 `ConfigReceiver` 只钩了 `onCreate`
（`onNewIntent` 只写在注释里）。

**修法**：给 `InitActivity` / `MainActivity` 各补一个 `onNewIntent` 钩子，并且
**从 `p.args[0]` 取新 Intent**——`Activity.onNewIntent` 默认实现是空方法，不会替你调
`setIntent()`，所以 `onAfter` 里 `act.intent` 还是旧的。

**修后**：`ConfigReceiver installed (4 hooks)`（原来 2 个），两次推送都生效，
`rm_splash=true`。

#### 2. `rm_vip_promo` 的滚动钩子常驻 1 failed

**现象**：`HookCore audit: hooks 191 ok / 1 failed`，失败项
`android.widget.ScrollView.onScrollChanged`。

**根因**：Android 16（API 36）的 `ScrollView` **已经没有** `onScrollChanged`
（`javap` API 36 的 `android.jar` 只剩 `onOverScrolled`）。而宿主滚动容器本来也不是
`ScrollView`——7.13.2 带的是 `androidx.core.widget.NestedScrollView`
（自己 override 了 `onScrollChanged`），`RecyclerView` 不 override 它。

**修法**：改钩 `android.view.View.onScrollChanged`——所有 API 都有这个声明处，
只被真正 override 它的子类回调，一次覆盖全部滚动容器；加 120ms 去抖。

**修后**：`192 ok / 0 failed`。

### 已知限制

- **重打包后签名变了**，快对的服务端设备指纹与官方包不同。
- **登录态要自己解决**。本轮为了跑通结果页，把主力机已登录的
  `com.baidu.homework.Preference.CommonPreference.xml`（含 `ACCOUNT_KDUSS`）
  拷到了测试机。**不拷这个，拍题结果页会停在「登录提醒 — 当前处于未登录状态」**，
  连答案都出不来——这一条在排查里最费时间，一开始误判成「签名变了导致服务端拒绝」。
- **`skip_picsearch_verify` 会把 `validatedInfo` 置空**（`validatedInfo blanked (55 chars)`）。
  未登录时会让结果页更卡；登录后不影响。
- **视频画面抓不到**（受保护 surface），验证要靠日志/落盘文件，不能靠截图。
- 走服务端的路径（登录、支付、会员订单）**不保证**与原版一致；
  实测可用的是：启动、拍题、作业检查、视频讲解（含下载）、去广告、跳过引导。
- `watermark_off` **未验证**（见上）。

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
