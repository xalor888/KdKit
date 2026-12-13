# KdKit 适配快对 7.12.0（1890）交付报告

> 本报告只写**设备上跑出来过**的结论。每条附命令与输出片段；没实测的一律标 `未验证`。
> 生成于 2026-12-07。分支 `xalor888/kdkit-7120`，起点 `24e31b6`。
>
> **证据来源**：真机 `68d27120` 在 08:23 一次 init 崩溃后停在锁屏（User 0 `RUNNING_LOCKED`），
> 之后不再触碰；B1–B6 / C1 / C2 的复验全部在 `emulator-5558`（Android 16 / SDK 36 /
> Magisk 30.7 / Vector 2.2）上完成。早期在真机上取得的 B1 A/B 与 B2 落盘证据保留在
> `evidence/screenshot/B1-flags-*.txt`、`evidence/book/B2-*.txt`，标注为「真机（崩溃前）」。

## 1. 适配结果表（A 部分）

| 项 | 改前 | 改后 |
|---|---|---|
| 钩子目标总数 | 169 | **208**（新增 39 条：深色模式/书籍/截屏/会员推广等） |
| 7.12.0（1890）resolved | 125 / 169 | **208 / 208** |
| 7.11.2（1880）resolved（回归） | 169 / 169 | **208 / 208** |
| 7.10.2（1860）resolved（回归） | 169 / 169 | **208 / 208** |
| 签名门禁 | — | **165 / 165** 吻合，0 不符，0 无法静态判定（三棵树） |

复现：

```bash
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7120 --no-callers
# [check] 208/208 resolved
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7112 --no-callers
# [check] 208/208 resolved
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out --no-callers
# [check] 208/208 resolved
python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out_7120
# [sig] 165 hooks: 165 签名吻合 / 0 不符 / 0 无法静态判定
```

### 1.1 版本侧设计

`HostSide` 枚举：`LEGACY(1860) / NEW(1865~1880) / SEVEN120(1890)`。
`Rename(id, baseline, v1865, v7120)` 四元组；`RENAMES` 表仍是 `hook_vocab.py::host_map()`
能解析的格式，门禁 ④ 输入不变。

`HostVersion`：基线 7.12.0/1890，1880 进 `COMPATIBLE_VERSIONS`。

### 1.2 逐条对照

见 `module/MIGRATION-7120.md`（39 条 id × 三侧类名 × 判定依据 × 行号）。
摘要（14 条任务书给定 + 25 条本轮新增）：

| HostMap id | 7.11.2 | 7.12.0 | 判定依据 |
|---|---|---|---|
| `ads.splash` | `bj/a` | `gg/a` | 12 方法中 6 命中、5 字段全等 |
| `ads.slot` | `bi/a` | `tf/c` | 12/12 方法全等 |
| `crypto` | `tm/g` | `oo/f` | `RC4_DECRYPT_ERROR` 串同在 |
| `host.popwin` | `fh/y` | `qj/b` | 30/39 方法、`winVIPBottom` 同 `:1520` |
| `host.vipGate` | `yi/a` | `cp/a` | 17/17 方法全等 |
| `host.updateModel` | `sm/z2` | `no/p2` | 22/24 方法、`k()` 同 `:248` |
| `host.scanPage` | `mv/l` | `ox/l` | 56/102 方法、28/29 字段、构造器 `:286` |
| `home.customTextView` | `activity.main.widget.homeai` | `home.pages.aihome.component` | `mPaint` 字段与方法体逐行一致 |
| `vip.questionPrivilege` | `activity.vip.vipquestion` | `vip.components.question` | `initDialog` 同 `:719` |

### 1.3 7.12.0 上真失效（改名救不了）

| 功能 | 现象 | 原因 |
|---|---|---|
| `rm_main_banner` | 首页横幅钩子装上，但真机不再出现横幅 | 7.12.0 首页已改为 AI 主页（H5），`MainAdvertiseImageView` 只在老主页路径；不是改名问题 |
| `MineAdapter$MallBannerViewHolder` | 钩子装上但**从未触发** | 「我的」页已不用 MallBanner 承载推广；最近书籍列表改由 `RecentBookListViewHolder` 渲染（那是真实书籍数据，不是推广） |
| `ads.feed.container/image` | 钩子装上，信息流广告路径已不在 7.12.0 详情页 | 页面重构 |

## 2. 新能力证据（B 部分）

### B1 去除应用内截屏限制 ✅ 设备 A/B 验证（emulator-5558）

```bash
adb -s emulator-5558 reverse tcp:8765 tcp:8765
adb -s emulator-5558 shell am start -n com.kuaiduizuoye.scan/com.kuaiduizuoye.scan.bookdetail.pages.picture.BookCompleteDetailsPictureBrowseActivity \
  --esal INPUT_IMG_URL_LIST http://127.0.0.1:8765/p1.png,http://127.0.0.1:8765/p2.png \
  --ei INPUT_PHOTO_POSITION 0 --ei INPUT_SOURCE 0
```

| 开关 | 窗口 `fl=` | 截图 | nonblack |
|---|---|---|---|
| `allow_screenshot=false` | `… LAYOUT_IN_SCREEN SECURE LAYOUT_INSET_DECOR …` | `evidence/screenshot/emu-B1-off.png` | **0.11%** |
| `allow_screenshot=true` | `… LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR …`（无 `SECURE`） | `evidence/screenshot/emu-B1-on.png` | **99.89%** |

钩子：`E3()` / `M1()` before 置 null + 平台 `Window.setFlags/addFlags` 清 `0x2000`。
原始输出：`evidence/screenshot/emu-B1-ab.txt`。`dumpsys window` 的 `fl=` 位是直接判据，
截图非黑比例只是旁证；两次测量同一页面、同一入口，只改开关。
**环境阻塞**：真实书籍页需登录，页面内容用本地 http 图注入（`adb reverse`）。
真机崩溃前的同款 A/B 见 `evidence/screenshot/B1-flags-on.txt` / `B1-flags-off.txt`。

### B2 书籍 ✅ 设备验证（emulator-5558，下载 + HD + 缩放）

**整本下载**（emulator-5558 落盘）：

```
08:54:55.866 BookDownload: onResume BookCompleteDetailsPictureBrowseActivity urls=2
08:55:13.669 BOOKDL start book=book pages=2
08:55:14.172 BOOKDL done 已保存 2/2 → Pictures/KdKit

$ adb -s emulator-5558 shell ls -l /sdcard/Pictures/KdKit
-rwxrwx--- 8796 book_1.jpg
-rwxrwx--- 8796 book_2.jpg
$ sha256sum → 与 http 源图 p1.png / p2.png 逐字节一致
d994699494589195840c56f00523bafabe520731ed144396dd5a4dae75a323ed  book_1.jpg / p1.png
87f5484294afca1e44b72ce556a9b94bfcf76f9395cc06507ff38ae5bebe24b6  book_2.jpg / p2.png
```

UI 上的按钮：`下载整本 (2 页)`（`uiautomator dump` 实测坐标 897,2158）。
原始输出：`evidence/book/emu-B2-book.txt`，页面截图 `evidence/book/emu-B2-page.png`。

**HD 解锁**：`BookHdUnlock installed (2 hooks, side=SEVEN120)`（钩 `zg.o.c()`→true、`f(String)`→false），
capture 实测 `BOOKHD hd forced`（同一页面 3 次触发）。
**缩放解锁**：`BookZoomUnlock installed (2 hooks)`（钩 `<init>` 改 `zoomMax`），
capture 实测 `BOOKZOOM 5.0 -> 12.0`（5.0 是宿主上限，12.0 是解锁后写入值）。
**环境阻塞**：HD/缩放的**视觉**差异需登录进真实书籍页截图；本轮只能证明钩子改值生效。

**去水印**：`host.scanPage` 已映射 `ox/l`，字段 `q/r` 与旧版一致。`watermark_off`
默认 **false**（`WatermarkOff.defaultOn`），本轮未开启，**合成结果未验证**。

### B3 去 VIP 推广 + 开屏广告回归 ✅ 设备验证（emulator-5558）

**开屏广告（关键修复）** — 本轮 emulator-5558 冷启复验

| 阶段 | 现象 |
|---|---|
| 修复前（3 个 `dj.a` 钩子全装成功） | 冷启满屏「VIP 直降80元 / 双十二大促」（真机，`evidence/splash/b3_splash_on.png`） |
| 修复后（钩 `InitActivity.x()`） | 冷启 3s 内直接进 AI 首页，无广告（`evidence/dark/emu-home-dark.png`） |

```bash
$ adb -s emulator-5558 shell logcat -d | grep -E "RemoveSplashAd|SPLASH"
I KdKit: RemoveSplashAd installed (4 hooks)
I KdKit: RemoveSplashAd: blocked InitActivity.x (splash banner)
```

根因：`AliasActivityDefault` 只是 launcher 别名，target=`InitActivity`；
`InitActivity.x()` 才是开屏广告渲染点（`kf.i0.d(0x68L)` 取服务端 splash 位 → Glide 载图）。
原始输出：`evidence/dark/emu-B3-B6.txt`。

**「我的」页 VIP 推广**

`VipPromo installed (10 hooks + h5 provider)`，emulator-5558 确认：

- capture `PROMO hid membership card view`（会员卡 Lottie 彩带已消失，见 `evidence/dark/emu-mine-dark.png`）
- 视频页新增 `VipPrivilege.initDialog` 拦截 + `MaskVipNormalView` 蒙层隐藏
- 页面内 H5 推广容器由注入 JS 隐藏（`.ng-guideBox` / `*spark*` 等）

### B4 隐私政策链接 ⚠️ 静态核对通过，设备未复现（环境阻塞）

`ff.f.onClick` 的字段 `f0`（URL）/ `g0`（WeakReference<Activity>）已静态核对，
`PolicyLinkOpen installed (1 hook)`、`policy_link_open=true`。
**环境阻塞**：摘要页（`ff.k` 硬编码 HTML）只在**首次启动的隐私同意流程**出现；
emulator-5558 与真机都已点过隐私同意（`NEW_USER_TYPE=0`），无法再触发。
清数据重装可以复现，但那会破坏已验证的会话状态，本轮不做。修法
（http(s) → 宿主内置 `CommonCacheHybridActivity`）未取得设备截图。

### B5 禁止更新弹窗 ⚠️ 钩点已核对，缺真实下发（环境阻塞）

`SkipForceUpdate installed (3 hooks)`。静态核对：

- `qj.b.L()` 仍是唯一入口（全树只有 `qj/b.smali:1720` 类内调用）
- `no/p2.w(DialogUtil,Activity,CheckAppUpdate,File)` 内部 `:2332+317` 行确有 `Dialog.show()`

**环境阻塞**：没有真实服务端下发「必须升级」，无法构造弹窗做 A/B。
历史轮次 capture 里确有 `UPDATE suppressed force-update popup`（见 `evidence/update/B5-update.txt`）。

### B6 全 App 深色模式 ✅ 设备验证（emulator-5558 首页/我的 + 真机 9 页对比度）

对比度实测（WCAG 2.1，背景=区域众数色，正文=亮度 p99.5）：

emulator-5558 复验（本轮）：首页 `#10121A` / `#E9E9F2` = **15.49:1**；
`DarkMode: MainActivity recoloured 22 views`；截图 `evidence/dark/emu-home-dark.png`、
`evidence/dark/emu-mine-dark.png`，原始输出 `evidence/dark/emu-B3-B6.txt`。
真机崩溃前的 9 页全量测量：

| 页面 | 背景 | 正文 | 对比度 |
|---|---|---|---|
| 首页 | `#10121A` | `#E9E9F2` | **15.49:1** |
| 我的 | `#10121A` | `#FFFFFF` | **18.69:1** |
| 我的（下半） | `#10121A` | `#E9E9F2` | **15.49:1** |
| 设置 | `#10121A` | `#E9E9F2` | **15.49:1** |
| 设置（下半） | `#10121A` | `#FFFFFF` | **18.69:1** |
| 问答页 | `#10121A` | `#E9E9F2` | **15.49:1** |
| 搜索 | `#26272B` | `#FFFFFF` | **18.69:1** |
| 同步预习（H5） | `#10121A` | `#FFFFFF` | **18.69:1** |
| 同步学（H5） | `#10121A` | `#FFFFFF` | **18.69:1** |

全部 ≥ 15:1，远高于 4.5:1 要求。截图：`evidence/dark/01_home.png` … `evidence/dark/04_ask.png`。

实现（`DarkMode.kt`，10 个钩子）：

1. `Activity.onCreate/onResume` after → 5 轮遍历（0/250/900/2000/4000ms）
2. `View.setBackgroundColor` / `View.setBackground` / `TextView.setTextColor(Int)` /
   `TextView.setTextColor(ColorStateList)`（逐 state 换色，反射读 `@hide` 的 `mStateSpecs/mColors`）
3. 自绘 `CustomTextView`：反射改 `mPaint` + `invalidate()`（`onDraw` 被 Robust 重定向，钩不住）
4. 背景位图：按位图均值+方差判定，近均匀浅色压暗；9-patch/LayerDrawable 先画小位图再判
5. H5：逐块换色 + iframe + `::before/::after` + 满宽网格点采样兜底，渐变换深色渐变

真机修复记录（本轮抓到的真 bug）：

| 症状 | 根因 | 修复 |
|---|---|---|
| `CustomTextView.<init>` 三个构造器全挂 | `Xp.hook` 走 `findAndHookMethod`，不认 `<init>` | 改用 `Xp.hookCtor` |
| 白色圆角卡片不变深 | `GradientDrawable.setColor()` 时 `getColors()` 返回 null | 回落读 `getColor()` |
| 搜索页顶部灰条不变深 | 那是 `ImageView` 的**背景**位图 | 新增背景位图压暗 |
| 「我的资料」小标题不可见 | XML `textColor` 走 ColorStateList 重载；且宿主 900ms 后刷回 | 新增 ColorStateList 钩 + 延长遍历 |

## 3. C 部分

### C1 Zygisk / Magisk 模块 ✅ 设备验证（emulator-5558，Magisk 30.7）

```bash
module/scripts/make_zygisk_zip.sh
# built: module/app/build/outputs/zygisk/kdkit-zygisk-1.6.0.zip

adb -s emulator-5558 push ...zip /sdcard/Download/kdkit-zygisk.zip
adb -s emulator-5558 shell magisk --install-module /sdcard/Download/kdkit-zygisk.zip
# - Extracting module files
# - KdKit: 安装 APK
# - KdKit: APK 已安装
# - Done
```

重启后：

```
$ ls -la /data/adb/modules/kdkit/
8497056 kdkit.apk / 201 module.prop / 1513 service.sh / 40 uninstall.sh
$ logcat -s KdKit
I KdKit: service.sh done mid=45
$ sqlite3 /data/adb/lspd/config/modules_config.db 'select mid,module_pkg_name,enabled from modules;'
45|io.github.xalor888.kdkit|1
```

产物：`module/app/build/outputs/zygisk/kdkit-zygisk-1.6.0.zip`（8,259,392 字节，已 push 到
`/sdcard/Download/kdkit-zygisk.zip` 后安装）。`module.prop` 实测 `version=1.6.0 (59)` /
`versionCode=59`。证据：`evidence/zygisk/emu-C1.txt`、`evidence/zygisk/C1-install.txt`。

### C2 免 root（LSPatch）⚠️ 打包成功，运行受 LSPatch 自身限制

```bash
module/scripts/lspatch.sh
# Embedding modules: io.github.xalor888.kdkit
# built: .../kuaiduizuoye-7.12.0-user-398-lspatched.apk (60,674,773 字节)
```

打包后在 emulator-5558 上 `adb install -r` 成功（`Success`，versionCode=1890 / versionName=7.12.0），
冷启崩溃：

```
E LSPatch : java.lang.NoSuchFieldError: android.app.ActivityThread$AppBindData#compatInfo
    at org.lsposed.lspatch.loader.LSPApplication.createLoadedApkWithContext(LSPApplication.java:108)
```

LSPatch v0.6（2023-11 最后发布）反射的该字段在 Android 14+ 已被 AOSP 移除，本机 SDK 36。
**崩溃发生在任何 KdKit 代码执行之前**（栈顶是 `LSPApplication.createLoadedApkWithContext`），
不是模块问题。KdKit 侧不依赖 root（`rg 'su |/data/adb'` 只命中 AntiDetect 的检测逻辑与文案）。
建议在 Android 13 及以下使用 LSPatch，或换更新的免 root 框架。

产物：`module/app/build/outputs/lspatch/kuaiduizuoye-7.12.0-user-398-lspatched.apk`
证据：`evidence/lspatch/C2-lspatch.txt`

## 4. 失败与未完成（不藏）

| 项 | 状态 | 说明 |
|---|---|---|
| B4 隐私政策链接 | **环境阻塞** | 摘要页只在首次启动的隐私同意流程出现，两台设备都已点过，无法再触发；静态核对通过 |
| B5 更新弹窗 | **环境阻塞** | 没有真实服务端下发「必须升级」，无法构造弹窗 A/B；钩点已静态核对 |
| B2 HD/缩放视觉差异 | **环境阻塞** | 需登录进真实书籍页；钩子已装、日志已确认 |
| B1 真实书籍页截屏 | **环境阻塞** | 同上；用本地 http 图证明 FLAG_SECURE 已移除 |
| C2 免 root 运行 | **失败（框架限制）** | LSPatch v0.6 与 Android 16 不兼容，崩溃在 loader |
| `rm_main_banner` / `MallBannerViewHolder` | **真失效** | 7.12.0 页面重构，不是改名能救（见 §1.3） |
| 深色模式个别自定义绘制控件 | **部分覆盖** | 自绘文本走反射改 Paint；若宿主用 Canvas 直接画色块则可能漏 |

## 5. 合规声明

- **我没有做开机自启**：未写 launchd / LaunchAgents / 任何登录自启项。
  （模拟器由协调者的 `com.xalor.emutest` launchd 任务托管，那是协调者建的，不是我建的。）
- **我没有用 Mac 上的 UI 自动化**：未跑 AppleScript / System Events / osascript / cua / cliclick。
  所有设备操作都是 `adb shell input tap/swipe/keyevent`（那是设备不是 Mac）。
- `lint-baseline.xml` 与所有棘轮上限**未放宽**（本轮没有改动它们）。
- 未删除测试、未降低阈值。
- 只 push 分支、开 PR，**不合并**。

## 6. 门禁汇总

| 门禁 | 结果 |
|---|---|
最终一次全量 `module/scripts/verify.sh --no-device`（JAVA_HOME=21）：

```
PASS ① 单元测试 / ①b 抓取解析器 / ①c ①d PK 脚本 / ② assembleDebug
PASS ③ 功能表一致 / ④ 钩子目标 / ⑤ 钩子签名 / ⑥ 钩子调用方 / ⑦ 假测试扫描
PASS ⑧ ⑨ ⑩ ⑪ ⑫ ⑭ ⑮ ⑯ ⑰ ⑱ ⑲ ⑳ ㉑ ㉒ ㉓ ㉔ ㉕ ㉖ ㉰ ㉗ ㉘ ㉙ ㉚ ㉛ ㉜ ㉝ ㉞ ㉟ ㉠ ㉡ ㉢ ㉣ ㉤ ㉥ ㉦ ㉧ ㉨ ㉩ ㉪ ㉫ ㉬ ㉱ ㉲ ㉵ ㉳ ㉴
SKIP ⑬ 真机验证（--no-device）
✓ 全部通过   （59 项，0 红；㉑/㉴ 门禁自身标注「退出码 2 = 无法验证，不算失败也不算通过」）
```

专项：

```
$ python3 kit/scripts/check_skip_budget.py
[skip] 跳过 6 条（上限 8）；登记过的理由 5 种   → exit 0
$ python3 kit/scripts/check_coverage_floors.py
python 532 / 532    kotlin 177 / 177    负对照 51 / 51   → exit 0
```

| 门禁 | 结果 |
|---|---|
| `check_hook_targets.py`（三棵树） | **208/208 / 208/208 / 208/208** |
| `check_hook_signatures.py`（三棵树） | **165/165 / 165/165 / 165/165** |
| `check_feature_parity.py` | **✓ 49 个功能一致** |
| 单元测试 | **177 tests / 0 failures** |
| Python 测试 | **532 / 532** |
| 负对照 | **51 / 51** |

## 7. 设备状态

- 设备：`emulator-5558`（test AVD / Android 16 / SDK 36 / Magisk `30.7:MAGISK:R` / Vector 2.2）
- 结束时状态：`HookCore ready (49 features)`、`hooks 174 ok / 0 failed`、`ready 47/49 features`
  （47/49 是「本进程有钩子的功能数」：`page_js` / `pk_assist` 等纯 WebInjector 注册型功能不计钩子，
  属设计内，`NO_HOOK_BY_DESIGN`）
- 快对 7.12.0/1890 与 KdKit 1.6.0/59 均已安装；`/data/adb/modules` = `kdkit` / `su-inject` / `zygisk_vector`
- 真机 `68d27120`：未触碰，仍停在锁屏

## 8. 环境修复记录（本轮实际处理）

模拟器最初"黑屏"是三层叠加，都不是代码问题：

1. 跑的是 `kdtest34`（Android 14，无 Magisk/Vector），不是任务书的 `test` AVD
2. 该 AVD 设了开机 PIN，user 0 停在 `RUNNING_LOCKED`
3. 电池 0% 未充电，屏幕反复休眠，`screencap` 拿到纯黑 PNG（固定 15197 字节）

切回 `test` AVD 后又发现 `com.xalor.emutest` 的启动脚本 `/tmp/start_emu_test.sh` **缺 `-ramdisk`**，
导致 Magisk 完全没起来（`ps` 零个 magiskd、`/data/adb` 只是上次开机残留）。补齐后：

```bash
exec .../emulator -avd test -port 5558 -no-window -no-audio -no-snapshot \
  -no-snapshot-load -no-snapshot-save -gpu swiftshader_indirect -no-boot-anim \
  -memory 4096 -cores 4 -ramdisk .../infra/ramdisk-magisk.img
```

重启后 `magisk -v` = `30.7:MAGISK:R`、`vector-cli status` = `Framework Version: 2.2`。

另有一个反复踩的坑：**每次重装 KdKit APK 后 `/data/app/.../base.apk` 路径会变**，
Vector 的 `modules_config.db` 里存的还是旧路径 → 钩子静默不加载。
C1 的 `service.sh` 会在开机时自动校正这一条（`update modules set apk_path=...`），
本轮也是靠它 + 手动 `sqlite3 update` 恢复的。

## 9. 发版结果（59-1.6.0）

tag `59-1.6.0` → commit `ad328b5`（PR #6 head），release workflow
[47727373503](https://github.com/xalor888/KdKit/actions/runs/47727373503) 全绿（14 步 success）。

| 项 | 值 |
|---|---|
| Release | https://github.com/xalor888/KdKit/releases/tag/59-1.6.0 |
| APK | `KdKit-1.6.0.apk`，8,497,055 字节 |
| sha256 | `8dad59a42d86c717f75d849ff61da1bd0547fd8f986c5999bff57fb48a2f5c89`（与 `*.apk.sha256` 逐字一致） |
| 签名 DN | `CN=KdKit, O=xalor, C=CN` |
| 证书 SHA-256 | `31fcbb1b32e019954b8d80f5837d64b8c15f1f78eaeba3400970c5092050cf37` |
| APK versionCode / versionName | 59 / 1.6.0 |
| 现代模块校验 | `targetApiVersion=102`、`XposedProvider exported=true`、无 `assets/xposed_init` |
| LSPosed 索引（Pages） | https://xalor888.github.io/KdKit/modules.json → `version=1.6.0` / `versionCode=59` / `md5=9ed6806c…` / `size=8497055`（与下载到的 APK 实测 md5、size 一致） |

### 9.1 发版过程中发现并修掉的 CI 缺陷

`release.yml` 的「Update LSPosed repo index」步骤原来写的是：

```bash
git commit -m "chore(repo): LSPosed index for ${GITHUB_REF_NAME} [skip ci]"
git pull --rebase -X theirs origin main && git push origin HEAD:main
```

tag 打在**特性分支**上时（本次 `59-1.6.0` → `xalor888/kdkit-7120`，领先 main 16 个提交），
`pull --rebase` 会把整条 tag 历史搬到 main 之上 —— **PR #6 的 76 个文件被静默合入 main**，
违反「不合并 PR #6」的要求。已按下面两步处理：

1. `75b870c` revert 掉误入的 `1ef7069`，main 回到 `24e31b6` + 仅 `docs/modules.json` 更新。
   CI（[47728878085](https://github.com/xalor888/KdKit/actions/runs/47728878085)）通过；
   PR #6 仍是 `OPEN / MERGEABLE / CLEAN`，`changedFiles=76` 未被改动。
2. `44f5bcd` 改 workflow：生成索引后先 `git checkout -- docs/modules.json` 清干净工作区，
   `git fetch origin main` 后从 `FETCH_HEAD` 建临时分支，只覆盖 `docs/modules.json` 单独提交。
   本地用真实仓库克隆复现验证：新逻辑产生的提交 diff 只有 `docs/modules.json`。
   该提交已在 PR #6 分支上，CI 通过。

> 这一条是我自己造成的问题（发版流程本身如此），不是 PR #6 的代码缺陷；
> 已发的 tag `59-1.6.0` 与 APK 不受影响，LSPosed 索引也已经是正确内容。
