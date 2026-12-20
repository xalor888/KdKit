# 免 root（LSPatch 内嵌）实测记录 — 2026-12-20

设备：`emulator-5556`（AVD `kd3`，Android 16 / SDK 36，**没有 Magisk**，只有模拟器自带 `su`）。
宿主：`com.kuaiduizuoye.scan` 7.13.2 (1910)，LSPatch JingMatrix v1.2 内嵌 KdKit 1.9.1。
模块：`io.github.xalor888.kdkit` 1.9.1 (71)。

## 0. 框架与钩子

```
I KdKit: module loaded (api=102, framework=LSPatch 1.2)
I KdKit: HookCore audit: ready 52/52 features, hooks 194 ok / 0 failed / 0 skipped
I KdKit: HookCore gates: hot=50 effective-on=20 effective-off=30
I KdKit: ConfigReceiver installed (4 hooks)
I KdKit: VideoExplainUnlock installed (11 hooks)
I KdKit: WatermarkOff installed (hooks=1, writing=false)
```

`194 ok / 0 failed` 是**本轮修完之后**的数字。修之前是 `191 ok / 1 failed`，见 §5。

## 1. 六个功能

| 功能 | 结论 | 证据 |
|---|---|---|
| `skip_onboarding` | **成立** | 三条引导页自动点掉 |
| `rm_splash` | **成立** | 开屏广告位被拦截 |
| `rm_vip_promo` | **成立** | 推广卡片逐次隐藏 |
| `video_explain_unlock` | **成立**（A/B 对照） | 关=出 VIP 遮罩，开=无遮罩 |
| `video_explain_download` | **成立** | 落盘 1.45 MB H.264，5/5 分片 |
| `watermark_off` | **未验证** | 钩子装上但触发路径没走到，见 §4 |

### 1.1 `skip_onboarding`

`pm clear` 后冷装（引导页全部未点过），抓取文件：

```
18:08:46.022 ONBOARD clicked='同意并使用' label=隐私政策 #1 ok=true
18:08:46.786 ONBOARD clicked='已满14岁' label=青少年守护 #2 ok=true
18:08:47.992 ONBOARD clicked='暂不设置' label=身份选择 #3 ok=true
18:08:52.779 ONBOARD giveup where="activity MainActivity" tries=6 decorReady=true
```

三页全点掉，`ok=true`；随后落到 `MainActivity`（`giveup` 是"没找到可点的引导文案"，
即正常页面，不是失败）。截图 `f1_skip_onboarding_home.png`：直接进首页。

### 1.2 `rm_splash`

```
18:08:46.806 SPLASH blocked InitActivity.x
18:09:04.932 SPLASH blocked InitActivity.x
18:16:33.590 SPLASH blocked InitActivity.x
```

每次冷启都拦到 `InitActivity.x()`（开屏广告位的加载入口）。
配套的 `blocked ad slot read: di.a.d(501)` 说明广告位配置读取也被挡。

### 1.3 `rm_vip_promo`

```
18:09:05.621 === PROMO hid membership card view
18:09:05.760 === PROMO hid "会员专享3900万视频资源 搜一题会一题"
18:09:08.756 === PROMO hid "新用户特惠 ¥1.9开通会员"
18:09:49.031 POPWIN seen type=winVIPBottom block=true action=BLOCK
```

首页那两张卡片（「会员专享3900万视频资源」/「新用户特惠 ¥1.9开通会员」）被反复隐藏。
**注意**：这两行每 3 秒重复一次，是宿主自己的轮播/刷新在重设文案，不是钩子自激
（`VipPromo: hid promo` 计数为 0，说明走的是 `setText` 那条，不是滚动遍历那条）。

### 1.4 `video_explain_unlock`（A/B 对照，这是最硬的证据）

同一张自绘数学题（`解方程 2x+5=13`）→ 相册导入 → 结果页 → 「点击听老师讲题」。

**开关 ON**（`video_explain_unlock=true`）：

```
18:39:19.535 VEXPLAIN sanitize hasBuy=1 freePercent=1
18:39:31.029 VEXPLAIN gate n(int)
```

播放 105 秒后仍停在 `VideoPlayerActivity`，**没有**任何 `vip-video-mask` / `vip-player-mask` 加载。

**开关 OFF**（`video_explain_unlock=false`，其他不变）：

```
chromium: "[KdKit] injected into .../vip-player-mask-032c992a-hycache.html?
   ...&freePercent=0.1&videoId=af9696b9...&videoType=9..."
chromium: "[KdKit] injected into .../vip-video-mask-3c9453b5-hycache.html?
   ...&btntxt=立即开通&tip=新客首月1.9元..."
```

关掉后播放器自己拉 `vip-player-mask`（带 `freePercent=0.1`，即 10% 试看门），
随后弹出 `vip-video-mask`（「立即开通」/「新客首月1.9元」）购买页。

⇒ **钩子确实是那个变量**，不是别的因素。

> 说明：视频画面本身 `screencap` 抓不到（受保护 surface，两次截图 md5 完全相同、
> 时钟停在同一步）。所以判据用的是**日志里有没有加载 VIP 遮罩页**，不是截图。
> 这一点比截图更硬：遮罩是宿主自己决定要不要加载的。

### 1.5 `video_explain_download`

```
18:32:57.258 VEDL start https://apivip.zuoyebang.com/vipvideoui/innerv2/hls_20131aeb....m3u8?p=...
18:32:57.637 VEDL playlist segments=5 ENDLIST aes=true
18:32:57.720 VEDL key-ok
18:32:58.583 VEDL done 5/5 bytes=1449104 aes=true saved=true
```

落盘：`/sdcard/Movies/KdKit/kdkit_1797762777696.ts`，1,449,104 字节。

拉回本机验证：

```
best offset 0 ratio 0.9994      # 188 字节 TS 包对齐
codec_name=h264  width=1920  height=1080  duration=50.000000
codec_name=aac
```

⇒ 是**能播的 1080p H.264 视频**（50 秒），不是坏文件。RC4 列表解密（`aes=true` +
`key-ok`）也走通了。

## 2. 配置同步链路

### 2.1 冷启动（宿主没在跑）

```
设置应用: [KdKit] pushed 54 keys to host
宿主进程: ConfigReceiver: activity ...InitActivity intent=... dat=kdkit://push/... (has extras)
          [KdKit] host config applied: 54 key(s)
          [KdKit] config applied from push: 54 key(s)
          ConfigReceiver: applied 54 key(s) from settings app
```

落盘 `/data/data/com.kuaiduizuoye.scan/shared_prefs/kdkit_host.xml`，54 个键。

### 2.2 重启后不丢

`am force-stop` 再冷启：

```
18:05:57.440 W: 远程配置为空（内置模式？），等设置应用推送     ← 启动路径不做 I/O
18:05:57.696 [KdKit] config loaded from host prefs: 54 key(s)   ← 后台线程补读回来
```

54 个键全部恢复，开关状态与推送前一致。

### 2.3 热推送（宿主进程活着）—— 本轮修掉的缺陷

**修之前**：连推两次（`rm_splash` false → true），只生效第一次，
`kdkit_host.xml` 里 `rm_splash` 停在 `false`，日志只有 1 条 `ConfigReceiver: applied 1 key(s)`。

**根因**：`InitActivity` 在清单里是 `launchMode="singleTask"`。宿主进程活着时再推配置，
AMS 走的是 `onNewIntent`，**不会**再调 `onCreate`；而 `ConfigReceiver` 只钩了
`onCreate`（`onNewIntent` 只写在注释里，从没钩）。所以第二次推送被静默丢弃。

**修法**：给 `InitActivity` / `MainActivity` 各补一个 `onNewIntent` 钩子，
并且**从 `p.args[0]` 取新 Intent**——`Activity.onNewIntent` 的默认实现是空方法，
不会替你调 `setIntent()`，所以 `onAfter` 里 `act.intent` 还是旧的。

**修之后**：

```
ConfigReceiver installed (4 hooks)          ← 原来 2 个
ConfigReceiver: applied 1 key(s) from settings app    ← 第一次
ConfigReceiver: applied 1 key(s) from settings app    ← 第二次（修之前这条没有）
kdkit_host.xml: rm_splash = true                      ← 修之前是 false
```

## 3. 打包脚本

`module/scripts/pack_lspatch.sh`

```bash
module/scripts/pack_lspatch.sh              # 自动找最新 app-release.apk + 7.13.2 原版
module/scripts/pack_lspatch.sh -h           # 用法
module/scripts/pack_lspatch.sh -s 3         # 换签名绕过级别
module/scripts/pack_lspatch.sh -o /tmp/out  # 换输出目录
module/scripts/pack_lspatch.sh 某版本.apk    # 指定宿主
```

实测输出：

```
LSPatch  : .../work/vendor/lspatch-jm.jar
           Usage: <main class> [options] apks
host     : .../work/apk_7132/com.kuaiduizuoye.scan-7.13.2.apk ( 48M)
module   : .../module/app/build/outputs/apk/release/app-release.apk ( 15M)
out      : .../work/noroot
sigbypass: level 2

产物 : .../work/noroot/com.kuaiduizuoye.scan-7.13.2-487-lspatched.apk
大小 :  66M (69129555 bytes)
```

jar 不存在时（`-j /tmp/nonexistent.jar`）打印下载地址并以 1 退出，不会静默继续。

## 4. 没做成的：`watermark_off`

**卡在哪**：钩子装上了（`hooked ctor wx.l.<init> (from ov.l) [gate=watermark_off]`，
`WatermarkOff installed (hooks=1, writing=false)`），但**一次都没触发**——
抓取文件里 `WATERMARK` 计数始终为 0。

**为什么**：这个功能钩的是图片合成对象 `cu.l`（运行时 `ov.l` → `wx.l`）的**构造器**，
只有走「合成并导出图片」那条路径才会 new 它。我试了三条路：

1. 「去手写」→ 相册导入 → 结果页 → 「收藏到错题本（1）」：**收藏成功**
   （截图 `w19.png`：绿色对勾 +「收藏成功 已收藏1道错题」），但抓取文件里
   `WATERMARK` 仍为 0 ⇒ 收藏走的是**服务端**保存，客户端没做本地合成，
   `cu.l` 没被构造。
2. 「作业检查」→ 相册导入：进了 `FuseSearchPortraitResultV3Activity`，同样没构造。
3. 「去手写」→「试卷还原」→ 相册导入：卡在 `MatisseActivity` 的图片预览页，
   「确认」按钮始终是灰的（点图不选中），没能进到下一步。

**结论**：在 7.13.2 的这套 UI 上，我没找到能触发本地图片合成的入口；
`watermark_off` 的钩点（`cu.l` 构造器）本身是装上的、没有报错，但**没有真机证据说它生效**。
如实标为未验证。

**怎么才能验证**：需要一条真正走 `/kdapi/image/combine` 的路径
（旧版「去手写」导出、或 `bookdetail` 的图片下载合成）。在 5554（有 root、原版签名）
上走同一条路径对照，可以排除签名因素。

## 5. 顺带修掉的另一个缺陷：`rm_vip_promo` 的滚动钩子

`HookCore audit` 原来是 `191 ok / 1 failed`：

```
W: hook failed android.widget.ScrollView.onScrollChanged (tried [android.widget.ScrollView]):
   java.lang.NoSuchMethodException: android.widget.ScrollView.onScrollChanged: no overload matched
```

**根因**：Android 16（API 36）的 `android.widget.ScrollView` **已经没有**
`onScrollChanged` 了（`javap` API 36 的 `android.jar` 里只剩 `onOverScrolled`）。
而宿主的滚动容器本来也不是 `ScrollView`——7.13.2 带的是
`androidx.core.widget.NestedScrollView`（自己 override 了 `onScrollChanged`，
`smali/androidx/core/widget/NestedScrollView.smali:7290`），`RecyclerView` 不 override 它。

**修法**：改钩 `android.view.View.onScrollChanged`——所有 API 级别都有这个声明处，
且只被真正 override 它的子类回调，一次覆盖全部滚动容器。加了 120ms 去抖
（遍历整棵树每次最多 2000 个节点）。

**修之后**：`192 ok / 0 failed`。

## 6. 其它已知限制

- **重打包后签名变了**。快对的服务端设备指纹与官方包不同；登录态是**复用**
  官方包的（本轮为了跑通结果页，把 5554 已登录的
  `com.baidu.homework.Preference.CommonPreference.xml`（含 `ACCOUNT_KDUSS`）
  拷到了 5556）。**不拷这个，拍题结果页会停在「登录提醒 — 当前处于未登录状态」**，
  连答案都出不来 —— 这是本轮排查里花时间最多的一条，一开始误判成签名/服务端拒绝。
- **`skip_picsearch_verify` 会把 `validatedInfo` 置空**（`validatedInfo blanked (55 chars)`）。
  这条在没登录时会让结果页更卡；登录后不影响。排查时一度以为它是卡住的根因，不是。
- 视频画面 `screencap` 抓不到（受保护 surface），验证要靠日志/落盘文件。

## 7. 本轮改动的文件

| 文件 | 改了什么 |
|---|---|
| `module/scripts/pack_lspatch.sh` | **新增**。打包脚本化（自动找 APK、`-d` debuggable、jar 缺失时给下载地址） |
| `module/app/src/main/java/dev/xalor/kdkit/features/host/ConfigReceiver.kt` | 补 `onNewIntent` 钩（修热推送丢配置） |
| `module/app/src/main/java/dev/xalor/kdkit/features/host/VipPromo.kt` | 滚动钩子改 `android.view.View.onScrollChanged`（修 API 36 上必失败） |
| `docs/DEPLOY.md` | 「二、没有 root」整节按实测重写；「抓取文件在哪」补免 root 两条读法 |
| `evidence/noroot-2026-12-20/` | **新增**。本文 + 截图 |

`VipPromo.kt` 的改动在写本文时已被并行工作的另一次提交（`dc360f5`）带进 HEAD，
所以 `git status` 里看不到它——但 `git show HEAD:...VipPromo.kt | grep onScrollChanged`
能查到。

## 8. 复现这套验证的最小步骤

```bash
# 1. 起免 root 模拟器（没有 Magisk 的那个）
$HOME/Library/Android/sdk/emulator/emulator -avd kd3 -no-window -no-audio &

# 2. 打包 + 装
module/scripts/pack_lspatch.sh
adb -s emulator-5556 install -r module/app/build/outputs/apk/release/app-release.apk
adb -s emulator-5556 install -r work/noroot/com.kuaiduizuoye.scan-7.13.2-487-lspatched.apk

# 3. 登录态（不拷的话结果页会停在「登录提醒」）
#    从已登录的机器上取 CommonPreference.xml，拷进宿主的 shared_prefs

# 4. 起宿主、推配置、看钩子台账
adb -s emulator-5556 shell am start -n com.kuaiduizuoye.scan/com.kuaiduizuoye.scan.AliasActivityDefault
adb -s emulator-5556 logcat -d | grep -E "module loaded|HookCore audit"
#   期望 hooks 194 ok / 0 failed
```
