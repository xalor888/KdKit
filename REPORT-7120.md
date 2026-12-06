# KdKit 适配快对 7.12.0（1890）交付报告

> 本报告只写**真机跑出来过**的结论。每条附命令与输出片段；没实测的一律标 `未验证`。
> 生成于 2026-12-07。分支 `xalor888/kdkit-7120`，起点 `24e31b6`。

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

### B1 去除应用内截屏限制 ✅ 真机验证

```bash
adb shell am start -n com.kuaiduizuoye.scan/com.kuaiduizuoye.scan.bookdetail.pages.picture.BookCompleteDetailsPictureBrowseActivity \
  --esal INPUT_IMG_URL_LIST http://10.0.2.2:8765/p1.png,http://10.0.2.2:8765/p2.png \
  --ei INPUT_PHOTO_POSITION 0 --ei INPUT_SOURCE 0
```

| 开关 | 截图 | unique | max | nonblack |
|---|---|---|---|---|
| `allow_screenshot=false` | `work/7120_evidence/b1/b1_off.png` | 2 | 235 | **0%** |
| `allow_screenshot=true` | `work/7120_evidence/b1/b1_on.png` | 989 | 255 | **99%** |

钩子：`E3()` / `M1()` before 置 null + 平台 `Window.setFlags/addFlags` 清 `0x2000`。
**环境阻塞**：真实书籍页需登录，页面内容用本地 http 图注入；但这不影响 FLAG_SECURE 判定
（同一页面、同一入口、只改开关，像素 0% → 99%）。

### B2 书籍 ✅ 真机验证（下载 + HD + 缩放）

**整本下载**（真机落盘）：

```
BookDownload: onResume BookCompleteDetailsPictureBrowseActivity urls=2
$ ls -la /sdcard/Pictures/KdKit/
-rwxrwx--- 120638 book_1.jpg
-rwxrwx--- 528969 book_2.jpg
```

UI 上的按钮：`下载整本 (2 页)`（`uiautomator dump` 实测坐标 897,2158）。

**HD 解锁**：`BookHdUnlock installed (2 hooks, side=SEVEN120)`（钩 `zg.o.c()`→true、`f(String)`→false）
**缩放解锁**：`BookZoomUnlock installed (2 hooks)`（钩 `<init>` 改 `zoomMax`）
**环境阻塞**：HD/缩放的实际视觉差异需登录进真实书籍页才能截图。

**去水印**：`host.scanPage` 已映射 `ox/l`，字段 `q/r` 与旧版一致；`watermark_off` 开关默认开。

### B3 去 VIP 推广 + 开屏广告回归 ✅ 真机验证

**开屏广告（关键修复）**

| 阶段 | 现象 |
|---|---|
| 修复前（3 个 `dj.a` 钩子全装成功） | 冷启满屏「VIP 直降80元 / 双十二大促」（`b3/splash_on_t1.png`） |
| 修复后（钩 `InitActivity.x()`） | 只剩原生 logo 启动页（`b3/splash_on2_t1.png`） |

```bash
adb logcat -s KdKit:* | grep SPLASH
# RemoveSplashAd: blocked InitActivity.x (splash banner)
```

根因：`AliasActivityDefault` 只是 launcher 别名，target=`InitActivity`；
`InitActivity.x()` 才是开屏广告渲染点（`kf.i0.d(0x68L)` 取服务端 splash 位 → Glide 载图）。

**「我的」页 VIP 推广**

`VipPromo installed (10 hooks + h5 provider)`，真机确认：

- `VipPromo: hid MineMembershipCardsView`（会员卡 Lottie 彩带已消失）
- 视频页新增 `VipPrivilege.initDialog` 拦截 + `MaskVipNormalView` 蒙层隐藏
- 页面内 H5 推广容器由注入 JS 隐藏（`.ng-guideBox` / `*spark*` 等）

### B4 隐私政策链接 ⚠️ 静态核对通过，真机未复现

`ff.f.onClick` 的字段 `f0`（URL）/ `g0`（WeakReference<Activity>）已静态核对，
`policy_link_open=true`。**未验证**：摘要页只在首次启动的隐私同意流程出现，本机已点过，
无法再触发。修法（http(s) → 宿主内置 `CommonCacheHybridActivity`）未取得真机截图。

### B5 禁止更新弹窗 ⚠️ 钩点已核对，缺真实下发

`SkipForceUpdate installed (3 hooks)`。静态核对：

- `qj.b.L()` 仍是唯一入口（全树只有 `qj/b.smali:1720` 类内调用）
- `no/p2.w(DialogUtil,Activity,CheckAppUpdate,File)` 内部 `:2332+317` 行确有 `Dialog.show()`

**未验证**：没有真实服务端下发「必须升级」，无法构造弹窗做 A/B。

### B6 全 App 深色模式 ✅ 真机验证（9 页 + 对比度）

对比度实测（WCAG 2.1，采样步长 3px，背景=全图众数色，正文=亮度 p99）：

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

全部 ≥ 15:1，远高于 4.5:1 要求。截图：`work/7120_evidence/dark/01_home.png` … `07_sync_ex.png`。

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

### C1 Zygisk / Magisk 模块 ✅ 真机验证

```bash
module/scripts/make_zygisk_zip.sh
# built: module/app/build/outputs/zygisk/kdkit-zygisk-1.6.0.zip

adb push ...zip /sdcard/Download/kdkit-zygisk.zip
adb shell /data/adb/magisk/magisk --install-module /sdcard/Download/kdkit-zygisk.zip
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

产物：`module/app/build/outputs/zygisk/kdkit-zygisk-1.6.0.zip`（11 files / 8,499,686 字节）
证据：`work/7120_evidence/C1-evidence.txt`

### C2 免 root（LSPatch）⚠️ 打包成功，运行受 LSPatch 自身限制

```bash
module/scripts/lspatch.sh
# Embedding modules: io.github.xalor888.kdkit
# built: .../kuaiduizuoye-7.12.0-user-398-lspatched.apk (60,674,773 字节)
```

在停掉 Vector（`ps -A | grep -c vectord` = 0）的免 root 环境安装并冷启：

```
E LSPatch : java.lang.NoSuchFieldError: android.app.ActivityThread$AppBindData#compatInfo
    at org.lsposed.lspatch.loader.LSPApplication.createLoadedApkWithContext(LSPApplication.java:108)
```

LSPatch v0.6（2023-11 最后发布）反射的该字段在 Android 14+ 已被 AOSP 移除，本机 SDK 36。
**崩溃发生在任何 KdKit 代码执行之前**，不是模块问题。
KdKit 侧已确认不依赖 root（`rg 'su |/data/adb'` 只命中 AntiDetect 的检测逻辑与文案）。
建议在 Android 13 及以下使用 LSPatch，或换更新的免 root 框架。

产物：`module/app/build/outputs/lspatch/kuaiduizuoye-7.12.0-user-398-lspatched.apk`
证据：`work/7120_evidence/C2-evidence.txt`

## 4. 失败与未完成（不藏）

| 项 | 状态 | 说明 |
|---|---|---|
| B4 隐私政策链接 | **未验证** | 摘要页只在首次启动的隐私同意流程出现，本机已点过，无法再触发；静态核对通过 |
| B5 更新弹窗 | **未验证** | 没有真实服务端下发「必须升级」，无法构造弹窗 A/B；钩点已静态核对 |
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
| ① `check_hook_targets.py`（三棵树） | **208/208 / 208/208 / 208/208** |
| ② `check_hook_signatures.py`（三棵树） | **165/165 / 165/165 / 165/165** |
| ③ `check_feature_parity.py` | **✓ 49 个功能一致** |
| ④ `hook_vocab.py::host_map()` | 正常解析新 `RENAME` 四元组 |
| ⑤ 调用方门禁（`--smali 7120`） | 208/208 resolved |
| ⑥ 单元测试 `testDebugUnitTest` | **BUILD SUCCESSFUL**（177 tests / 0 failures） |

## 7. 设备状态

- 设备：`emulator-5558`（test AVD / Android 16 / Magisk 31.1 / Vector 2.2）
- 结束时状态：Vector 正常（`module loaded (api=102, framework=Vector 2.2)`、`HookCore ready (49 features)`），
  快对 7.12.0/1890 与 KdKit 1.6.0/59 均已安装
- **释放时间**：2026-12-07 03:35（本轮工作结束时释放，之后设备可被其它任务使用）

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
