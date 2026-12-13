# 适配快对 7.13.0 / 1900（第四套 R8 映射）

> 目标包：`com.kuaiduizuoye.scan` 7.13.0 / versionCode **1900**（arm64）。
> 解包树：`work/apktool_out_7130`（apktool 3.0.3，60 413 个 smali）。
> 对照树：`work/apktool_out_7120`（7.12.0 / 1890，60 260 个 smali）。
> 复现命令见文末「门禁结果」。

## 一句话结论

7.13.0 是**第四套** R8 映射。与 1890 相比，这一轮不是"整体重排"，而是**短名整体平移**
（`qj→wj`、`no→to`、`tl→zl`、`qu→yu`、`hk→nk`、`gg→mg`、`cp→ip`、`oo→uo`、`ox→wx`、
`kf→qf`、`zg→fh`、`ff→mf`、`tf→zf`、`dj→jj` 等）。方法名、字段、绝大多数方法体
**逐行不变** —— 19 条映射的锚点方法在 7120 与 7130 两棵树里**行号相同**（下表）。

改前：1900 树上 214 条目标只解析 147 条（67 条 MISSING），170 条签名 67 条不符；
改后：**214/214 解析、170/170 签名吻合、0 无调用方**（167 USED + 3 条已登记的生命周期/
布局构造特例）。真机冷启动从 `108 ok / 69 failed` 变为 **`180 ok / 0 failed`**。

## 类名映射（`HostMap.RENAMES` 第 5 列 `v7130`）

行号为 `work/apktool_out_7120` 与 `work/apktool_out_7130` 的 `.method` 行号；两棵树
同号是"方法体没动"的强证据（方法体有增删会整体平移）。判定依据还包括：
方法数相同、共享签名比例、归一化方法体哈希（自类型抹平后）一致。

| id | 7.12.0 / 1890 | 7.13.0 / 1900 | 方法数 | 锚点（7120 : 7130） |
|---|---|---|---|---|
| `ads.splash` | `gg.a` | `mg.a` | 12 / 12 | `j(Activity)` `:396` : `:396`；`k()Z` `:730` : `:730`；`g()Z` `:119` : `:119` |
| `ads.slot` | `tf.c` | `zf.c` | 12 / 12 | `d(I)` `:624`；`f(I)` `:1453`；`h(I)` `:1653`；`j()Z` `:2998`；`k()Z` `:3097`（全部同号） |
| `ads.popup.showArg` | `qj.a` | `wj.a` | 3 / 3 | 两个抽象方法 `a(String)`/`b(String)` 与 `c()Z`，3/3 方法体哈希一致 |
| `crypto` | `oo.f` | `uo.f` | 24 / 24 | `g/h/i/k/t/v` 全部同号（`:1571` `:2221` `:2679` `:2939` `:9306` `:9343`）；字段 `a/b/c/d` 同型 |
| `host.popwin` | `qj.b` | `wj.b` | 39 / 39 | `H(String,ListItem)` `:1254`；`F()` `:767`；`L()` `:2113`；字段 9/9 同名同型（`h` 的接口类型随 `qj/a→wj/a` 变） |
| `host.updateModel` | `no.p2` | `to.p2` | 24 / 24 | `k(CheckAppUpdate)` `:248`；`w(DialogUtil,Activity,CheckAppUpdate,File)` `:2332` |
| `host.parentmode` | `tl.b` | `zl.b` | 17 / 17 | `f()` `:2144`；`l(ParentCtrlData,int,Callback)` `:1169` |
| `host.pagehelper` | `qu.f` | `yu.f` | 19 / 19 | `a(qu/f$e,…)` `:30`（7130 为 `a(yu/f$e,…)` `:30`） |
| `host.pagehelper.cb` | `qu.f$e` | `yu.f$e` | 2 / 2 | 2/2 方法体哈希一致 |
| `host.bodyClass` | `hk.a` | `nk.a` | 19 / 19 | `getBody()[B` `:1459`；18/19 签名共享，15/19 方法体哈希一致 |
| `host.antidetect` | `gg.g` | `mg.g` | 4 / 4 | `a()Z` `:11`；`c(Context)Z` `:138`；`d()Z` `:253`（4/4 方法体哈希一致） |
| `host.vipGate` | `cp.a` | `ip.a` | 17 / 17 | `n()Z` `:1800`；`p()Z` `:2139`（与 7.12 同号；`aj.a` 在 1900 只剩 2 个静态方法，确认已不是闸门） |
| `host.scanPage` | `ox.l` | `wx.l` | 102 / 102 | 14 形参构造器 `:124`；字段 `q`/`r` 位置一致 |
| `fastad.initArg` | `vc.a` | `bd.a` | 2 / 2 | `fail(ILjava/lang/String;)V` + `success()V`；`FastAdCsjManager.initCsjSDK(Lvc/a;)` `:242` → `(Lbd/a;)` `:242`（四个 SDK 的 `init*` 全部同号） |
| `book.hdPrivilege` | `zg.o` | `fh.o` | 9 / 9 | `c()Z` `:179`；`f(String)Z` `:389` |
| `book.zoomConst` | `to.c` | `zo.c` | 1 / 1（只有 `<clinit>`） | `<clinit>` 里 `const/high16 0x40a00000`（5.0f）写进 `b:F`，字段 `a/b/c` 同型同值 |
| `policy.linkSpan` | `ff.f` | `mf.f` | 4 / 4 | `onClick(View)` `:121` |
| `policy.summary` | `ff.k` | `mf.k` | 31 / 31 | 同签名集 22/31；`q()`/`u(String,TextView)` 同构 |
| `ads.floatWindow` | `kf.i0` | `qf.i0` | 36 / 36 | `g()` `:2699`（首页浮窗）；`h()` `:2847`（「我的」浮窗）；36/36 方法体哈希**全部一致** |

### 纯搬包（1890 的包路径在 1900 原样保留，不新增列）

以下 id 在 1900 上仍用 `v7120` 那一列（`HostMap.nameFor` 的 fallback），本次**逐条确认
类仍在原路径**且方法签名一致：

| id | 类（1890 = 1900） | 方法 |
|---|---|---|
| `ads.mainBanner` | `oldmain.components.MainAdvertiseImageView` | `show(Fragment)` / `showOrHideAdvertise(Z)` |
| `ads.feed.container` | `impad.components.sell.DetailSellAdxContainerAdView` | `setAdData(List)` |
| `ads.feed.image` | `impad.components.sell.DetailSellAdxImageAdView` | `showData()` |
| `ads.popup.dialog` | `impad.components.popup.PopupAdvertisementDialog` | `g(Z,wj/a)`（形参接口跟着改名） |
| `vip.payDialog` | `maindialog.components.pay.MainBottomPayDialog` | `Q(wj/a)` `:1044` / `R(FragmentActivity)` `:1055` |
| `vip.membershipCard` | `mine.pages.mine.membership.MineMembershipCardsView` | `bindView(ConfMyCard,Z)` |
| `vip.statusAction` | `vip.bridge.VipCurrentStatusWebAction` | `onAction(Activity,JSONObject,ReturnCallback)` |
| `pay.fetchInfos` | `pay.bridge.FetchPayInfosAction` | `onAction(...)` |
| `vip.limitModel` | `vip.components.limit.VipLimitViewModel` | `b(String,int,Function2)` |
| `host.bookPicturePage` | `bookdetail.pages.picture.BookCompleteDetailsPictureBrowseActivity` | `E3()`（原 `i4`）/ `onCreate` / `onResume` |
| `mine.mallBanner` | `mine.pages.mine.adapter.MallBannerAdapter` | `e(...)` / `instantiateItem` |
| `hybrid.cachePage` | `hybrid.pages.web.CommonCacheHybridActivity` | 整类 |
| `mine.mallBannerVh` | `mine.pages.mine.adapter.MineAdapter$MallBannerViewHolder` | `<init>(View)` |
| `book.touchImage` | `bookdetail.pages.picture.zoom.BookDetailCompleteTouchImageView` | 三个构造器；`zoomMax` 字段仍在 `:67` |
| `mine.aiFragment` | `mine.pages.mine.MineAiFragment` | `b1(...)`（原 `Z0` 的 7120 名）；`Z0()` 仍存在 |
| `book.answerAdapter` | `bookdetail.pages.answer.CheckHomeworkAdapter` | `f(List,String)` `:663` |
| `home.customTextView` | `home.pages.aihome.component.CustomTextView` | `onDraw` / 三个构造器（10/10 方法体一致） |
| `vip.questionPrivilege` | `vip.components.question.VipPrivilege` | `initDialog(Activity,String×5)` `:719` |

## 方法名平移（`HostMap.MEMBERS`）

**1900 不需要新增方法名条目。**

* `crypto`（`uo.f`）的方法名与 1890（`oo.f`）完全一致：`g/h/i/j/k/l/m/n/o/p/q/r/t/u/v/s/f` 等
  24 个方法逐条同名，15/24 方法体哈希一致，差异只出现在返回类型 `r40/w→z40/w` 与
  `PatchProxy` 补丁号（`0x2c70→0x2cc2` 一类）。因此 `MemberRename("vm.g#…","…","…","f")`
  这些条目在 1900 上继续有效：基线名 `h/i/k/t` → 1900 宿主名 `h/i/k/t`（与 1890 列相同）。
* `MainBottomPayDialog`：1900 仍是 `P(wj/a)` / `Q(wj/a)` / `R(FragmentActivity)`，
  与 1890 的 `P/Q/R` 相同（只有形参接口从 `qj/a` 换成 `wj/a`）。
* `CommonWebPictureBrowseActivity`：1900 仍是 `K1(Bitmap)` `:119`、`R1(Z,RelativeLayout)`
  `:1643`、`M1()` `:882`（与 1890 同号），所以 `o2→K1 / v2→R1 / q2→M1` 继续有效。
* `BookCompleteDetailsPictureBrowseActivity`：`E3()` 在 1900 仍是 `:854`（与 1890 同号）。
* `MineAiFragment`：Lottie 应用点仍是 `b1(...)`（7130 行号 `:516`，与 1890 相同）。

## 与 7.12.0 的行为差异（不是改名能解决的）

1. **`aj.a` 彻底变成另一个类。** 1900 的 `aj.a` 只剩 2 个静态方法（`a`/`b`）；会员判定
   确实在 `ip.a`（`p():2139`、`n():1800`）。所以 `VipUnlock` 必须走 `SEVEN130` 列，
   不能再拿 `aj.a` 当候选。
2. **`ip.a` 这个名字在 1890 里是 `VoiceController`（合成类，2 个方法）**，在 1900 里是
   17 个方法的会员闸门。这就是"同名不同类"最典型的形态，也是 `candidates` 在 1890/1900
   两侧都只给一个名字、不兜底的原因。
3. **`gg.a`/`tf.c`/`qj.a`/`vc.a`/`hk.a` 这些 1890 名在 1900 里仍然存在，但都是空壳**
   （分别只剩 5/2/5/2/2 个方法，且与 1890 的方法集 0 交集）。若拿 1890 名兜底，
   运行时会"钩上但永不触发"。
4. **`ff.k`（隐私政策摘要页）在 1900 的方法数仍是 31，但只有 22 个签名共享**；
   钩点 `q()`/`u(String,TextView)` 仍在，行为需要真机再确认（本轮只做静态 + 冷启动验证）。

## 门禁结果（命令 + 真实输出）

```bash
# 改前（7.13.0 树）
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7130 --no-callers
# → [check] 147/214 resolved
python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out_7130 --quiet
# → [sig] 170 hooks: 103 签名吻合 / 67 不符 / 0 无法静态判定

# 改后（三棵/四棵树全部 214/214、170/170）
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7130 --no-callers
# → [check] 214/214 resolved
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7120 --no-callers
# → [check] 214/214 resolved
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7112 --no-callers
# → [check] 214/214 resolved
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out --no-callers          # 7.10.2/1860
# → [check] 214/214 resolved

python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out_7130 --quiet
# → [sig] 170 hooks: 170 签名吻合 / 0 不符 / 0 无法静态判定
python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out_7120 --quiet
# → [sig] 170 hooks: 170 签名吻合 / 0 不符 / 0 无法静态判定
python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out --quiet
# → [sig] 170 hooks: 170 签名吻合 / 0 不符 / 0 无法静态判定

python3 kit/scripts/check_hook_callers.py --smali work/apktool_out_7130 --quiet
# → [callers] 170 个目标：167 有外部调用 / 0 无调用方 / 0 仅自调用 / 3 已登记死代码
python3 kit/scripts/check_hook_callers.py --smali work/apktool_out_7120 --quiet
# → [callers] 170 个目标：167 有外部调用 / 0 无调用方 / 0 仅自调用 / 3 已登记死代码
```

## 真机（68d27120 / M332BF，快对 7.13.0 / 1900，LSPosed 2.2.2）

同一台设备、同一宿主版本，只换模块：

| | 模块版本 | `HookCore audit` | `hook failed` 行 |
|---|---|---|---|
| 改前 | 1.6.1 / 60 | `108 ok / 69 failed` | 59（51 个唯一目标，含 6 条 ctor） |
| 改后 | 1.6.2 / 61 | **`180 ok / 0 failed`** | **0** |

逐项 gate 计数（改后冷启动，`grep '[gate=…]'`）：

| gate | 改前 | 改后 |
|---|---|---|
| `vip_unlock` | 0 | 3 |
| `rm_splash` | 1 | 4 |
| `rm_main_banner` | 0 | 4 |
| `rm_feed_ad` | 0 | 2 |
| `rm_popup` | 0 | 1 |
| `rm_adconfig` | 0 | 5 |
| `book_hd_unlock` | 0 | 2 |
| `rm_vip_promo` | 3 | 10 |
| `dark_mode` | 7 | 11 |
| `video_explain_unlock` | 4 | 4 |

原始日志：`evidence/hostmap-7130/logcat-before-1.6.1.txt.gz`、
`evidence/hostmap-7130/logcat-after-1.6.2.txt.gz`（为控制仓库体积只保留含 `KdKit` 的行；
改前冷启动原始 14 602 行、改后 15 108 行，过滤后分别 564 / 540 行）。

发布后用 **正式 Release APK**（`KdKit-1.6.2.apk`，来自 tag `61-1.6.2`）复跑一次冷启动：
`HookCore audit: ready 48/50 features, hooks 180 ok / 0 failed`，`hook failed` 0 行、
`hooked` 119 行，与本地构建一致（`evidence/hostmap-7130/release-verify.txt` +
`logcat-release-1.6.2.txt.gz`）。

功能侧可见证据（改后冷却期，宿主 pid 不变）：

* `blocked ad slot read: di.a.d(501)` —— `rm_adconfig` 在 7.13.0 上真的拦住了广告位读取；
* `SPLASH blocked InitActivity.x` —— 开屏拦截生效；
* 热开关：`rm_splash` 关闭时同进程再进 `InitActivity`，`SPLASH blocked` 计数 46→46；
  打开再进，46→47（pid 全程 18560）—— 见 `evidence/hostmap-7130/hot-toggle.txt`。

## 兼容性

`HostMap.candidates()` 四侧顺序：

* `LEGACY`（≤1860）：`[baseline, v1865]` —— 与加 1890 之前逐字节相同；
* `NEW`（1865/1870/1880）：`[v1865, baseline]` —— 同上；
* `SEVEN120`（1890）：`[v7120 ?: baseline]` —— 不拿基线兜底；
* `SEVEN130`（1900）：`[v7130 ?: v7120 ?: baseline]` —— 只用自己的列；纯搬包条目
  （没有 `v7130`）回落到 `v7120`，因为它们在新版里路径没变。

`HostVersion`：基线升到 `7.13.0/1900`；`COMPATIBLE_VERSIONS` 新增 `7.12.0/1890`，
并保留 7.11.2 / 7.11.0 / 6.21.11 / 7.10.2 / 7.10.0 / 7.9.0。
