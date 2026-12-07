# 适配快对 7.12.0 / 1890

> 基线：`reference/apks/kuaiduizuoye-7.12.0-user.apk`（sha256 `55f8844c…a4d1`，
> versionCode **1890**，versionName **7.12.0**）。解包树 `work/apktool_out_7120`
> （7 个 dex，703MB）。对照树 `work/apktool_out_7112`（7.11.2/1880）。

## 一句话结论

7.12.0 的 R8 映射**整体重排了第三套**：169 个钩子目标里 44 个在 1890 树上解析不到
（改前 `125/169`）。本次把 `HostMap` 从"两侧"扩成"三侧"（`LEGACY` / `NEW` / `SEVEN120`），
并把方法名平移单独建表；改后**三棵树全部 169/169**，签名 137/137 全吻合，
调用方 0 无调用。老版本（1860/1865/1870/1880）的候选名与解析顺序**逐字节未变**。

## 门禁结果（命令 + 真实输出）

```bash
# 改前（7.12.0）
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7120 --no-callers
# → [check] 125/169 resolved   （44 个 MISSING-CLASS / MISSING-METHOD）

# 改后
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7120 --no-callers
# → [check] host-map: tree=1890 — 52 个目标的类名来自 HostMap 翻译
# → [check] 169/169 resolved
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7112 --no-callers
# → [check] 169/169 resolved
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out --no-callers      # 7.10.2/1860
# → [check] 169/169 resolved

python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out_7120 --quiet
# → [sig] 137 hooks: 137 签名吻合 / 0 不符 / 0 无法静态判定
python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out_7112 --quiet
# → [sig] 137 hooks: 137 签名吻合 / 0 不符 / 0 无法静态判定

python3 kit/scripts/check_hook_callers.py --smali work/apktool_out_7120 --quiet
# → [callers] 137 个目标：137 有外部调用 / 0 无调用方 / 0 仅自调用 / 0 已登记死代码
python3 kit/scripts/check_hook_callers.py --smali work/apktool_out_7112 --quiet
# → [callers] 137 个目标：137 有外部调用 / 0 无调用方
```

`verify.sh` 现在认 `KD_APK_TREE`（默认 `work/apktool_out`）：

```bash
KD_APK_TREE=work/apktool_out_7120 ./module/scripts/verify.sh
KD_APK_TREE=work/apktool_out_7112 ./module/scripts/verify.sh     # 旧版回归
```

## 类名映射（`HostMap.RENAMES` 第 4 列）

行号均为 `work/apktool_out_7120` 的 smali 行号；"判定依据"是逐条核验方式。

| id | 7.11.2/1880 | 7.12.0/1890 | 判定依据（文件:行） |
|---|---|---|---|
| `ads.splash` | `bj.a` | `gg.a` | 12 方法逐条同名、字段 `a/b/c/d` + `changeQuickRedirect` 全等；`j(Activity)` `:396`、`k()Z` `:730`、`g()Z` `:119` 与 7112 的 `bj/a` 同号同签名；调用点 `gg/g$a:131 → gg/g.a()` 对 `bj/f$a:131 → bj/f.a()` |
| `ads.slot` | `bi.a` | `tf.c` | 12/12 方法全等：`d(I)/f(I)/h(I)` 返回 `InitAdConfig$ListItem$AdlistItem`（`:624/:1453/:1653`），`j()Z` `:2998`、`k()Z` `:3097`；字段全等 |
| `ads.popup.showArg` | `dh.a` | `qj.a` | 3/3 抽象方法全等（`a(String)`/`b(String)`/`c()Z`）；`PopupAdvertisementDialog.g(ZLqj/a;)` `:916` 的第二个形参就是它（7112 是 `g(ZLdh/a;)`） |
| `crypto` | `tm.g` | `oo.f` | 方法名整类平移（见下表），字段 `a` 队列 / `b` 密钥 / `c` 锁数组 / `d` 单例全等；`RC4_DECRYPT_ERROR` / `RC4_KEY_ERROR` / `updateKey()  key : ` 串同在 |
| `host.popwin` | `fh.y` | `qj.b` | 39 方法里 30 同名；`H(String,Popwindow$ListItem)` `:1254`、`L()` `:2113`、`F()` `:767`；`winVIPBottom` 字符串同行号组 |
| `host.updateModel` | `sm.z2` | `no.p2` | 22/24 方法同名；`k(CheckAppUpdate)` `:248`（7112 同号）；`no/p2$b.a` `:222` 读 `CommonPreference->FORCE_UPDATE` |
| `host.parentmode` | `sl.b` | `tl.b` | 16/17 方法同名；`f()` 返回 `ParentCtrlData` `:2144`；写侧 `l(ParentCtrlData,int,Callback)` `:1169` |
| `host.pagehelper` | `ns.f` | `qu.f` | 17/19 方法同名；`a(qu/f$e,String,Map,Class,int,JSONObject,JSONObject)` `:30`（7112 同号） |
| `host.pagehelper.cb` | `ns.f$e` | `qu.f$e` | 同上首参接口 |
| `host.bodyClass` | `il.a` | `hk.a` | 18/19 方法同名；`getBody()[B` `:1459`，内部调 `HWRequest->getBody()[B` |
| `host.antidetect` | `bj.f` | `gg.g` | 4/4 方法全等：`a()Z` `:11`、`c(Context)Z` `:138`、`d()Z` `:253`、`b(Context)` `:22`；调用点 `gg/g$a:131` 对 `bj/f$a:131` |
| `host.vipGate` | `yi.a` | `cp.a` | 17/17 方法全等；`p()Z` `:2139`、`n()Z` `:1800`（与 7112 同号） |
| `host.scanPage` | `mv.l` | `ox.l` | 56/102 方法同名、28/29 字段；14 形参构造器 `:286` 同签名；`iput-boolean p12→q` / `p13→r` 与 7112 逐行一致 |
| `fastad.initArg` | `wc.a` | `vc.a` | 2/2 抽象方法全等（`fail(ILjava/lang/String;)V` + `success()V`）；四个 `init*` 的形参（`initCsjSDK(Lvc/a;)V` `:242`） |

### 纯搬包（类名不变，只换包路径）

| id | 7.11.2 包路径 | 7.12.0 包路径 | 锚点（文件:行） |
|---|---|---|---|
| `ads.mainBanner` | `...activity.main.widget.MainAdvertiseImageView` | `...oldmain.components.MainAdvertiseImageView` | `show(Fragment)` `:495`、`showOrHideAdvertise(Z)` `:627` |
| `ads.feed.container` | `...activity.advertisement.sell.widget.DetailSellAdxContainerAdView` | `...impad.components.sell.DetailSellAdxContainerAdView` | `setAdData(List)` `:612` |
| `ads.feed.image` | `...activity.advertisement.sell.widget.DetailSellAdxImageAdView` | `...impad.components.sell.DetailSellAdxImageAdView` | `showData()` `:484` |
| `ads.popup.dialog` | `...activity.advertisement.popup.widget.PopupAdvertisementDialog` | `...impad.components.popup.PopupAdvertisementDialog` | `g(Z,qj/a)` `:916` |
| `vip.payDialog` | `...activity.main.util.MainBottomPayDialog` | `...maindialog.components.pay.MainBottomPayDialog` | `Q(qj/a)` `:1044`、`R(FragmentActivity)` `:1055` |
| `vip.membershipCard` | `...activity.mine.widget.MineMembershipCardsView` | `...mine.pages.mine.membership.MineMembershipCardsView` | `bindView(ConfMyCard,Z)` `:7209` |
| `vip.statusAction` | `...web.actions.VipCurrentStatusWebAction` | `...vip.bridge.VipCurrentStatusWebAction` | `onAction(Activity,JSONObject,ReturnCallback)` `:169` |
| `pay.fetchInfos` | `...web.actions.FetchPayInfosAction` | `...pay.bridge.FetchPayInfosAction` | `onAction(...)` `:31` |
| `vip.limitModel` | `...web.VipLimitViewModel` | `...vip.components.limit.VipLimitViewModel` | `b(String,int,Function2)` `:290` |

## 方法名平移（`HostMap.MEMBERS`）

7.12.0 只有三类动了方法名。**其余 160 多个目标方法名一个都没变**（变的是类名）。

### `oo.f`（RC4，整类平移）

按"方法体归一化后 SequenceMatcher=1.00 + 常量串一致"逐条配对：

| 7.11.2 | 7.12.0 | 依据 |
|---|---|---|
| `h(String)String` | `g(String)String` `:1571` | 5 条 `RC4Helper`/`commonDecryptString…` 串全等 |
| `i(String)String` | `h(String)String` `:2221` | 同形（只打 `error`） |
| `k(Object)Object` | `j(Object)Object` `:2849` | 方法体全等 |
| `t(Object,Z)Object` | `q(Object,Z)Object` `:8968` | `RC4Helper`/`encrypt(T source, boolean isNew)` 串全等 |
| `o(String,RC4,Z)String` | `m(String,RC4,Z)String` `:575` | 解密实现全等 |
| `p(String,Z)String` | `n(String,Z)String` `:794` | 转调 `m(...)`，与 7112 转调 `o(...)` 同形 |
| `u(String,RC4)String` | `r(String,RC4)String` `:1275` | 加密实现全等 |
| `z()V` | `v()V` `:9343` | `updateKey()  key : ` 6 条串全等 |
| `l(Object,Z)Object` | `k(Object,Z)Object` `:2939` | 3 条 `RC4_DECRYPT_ERROR`/`RC4_KEY_ERROR` 串全等 |
| `m(String)String` | `g(String)String` `:1571` | 转调 `p(String,Z)` → 7120 转调 `n(String,Z)` |

### 其它两个类

| 7.11.2 | 7.12.0 | 依据 |
|---|---|---|
| `MainBottomPayDialog.P(qj/a)` `:1044` | `Q(qj/a)` `:1044` | 同号同签名；原 `Q(FragmentActivity)` 顺延成 `R` `:1055` |
| `CommonWebPictureBrowseActivity.o2(Bitmap)Bitmap` `:343` | `K1(Bitmap)Bitmap` `:119` | 方法体（水印位图 + `Canvas.drawBitmap` + `Math.random`）逐行同构 |
| `CommonWebPictureBrowseActivity.v2(Z,RelativeLayout)` `:1867` | `R1(Z,RelativeLayout)` `:1643` | 同签名、同 `setVisibility(0/8)` 分支 |

## 7.12.0 上**真失效**的功能（改名救不回来）

下面这些是本次静态核验里发现的、**不是"换个名字"能解决的**，如实列出：

1. **`web_picture_watermark` 的主钩点语义变了。** 7112 的 `o2(Bitmap)` 是"合成水印后返回"，
   7120 的 `K1(Bitmap)` 仍是同构方法（可钩），但 7120 新增了 `DebugPreference.KEY_DEBUG_PICTURE_SCREENSHOT_TEST_SWITCH_ENABLE`
   的开关分支（`BookCompleteDetailsPictureBrowseActivity.E3` 里可见）——**是否真的还会画水印，
   必须真机验证**。本轮只做到"钩子挂上"，真机截图见 `REPORT.md`。
2. **`SkipForceUpdate` 的 `L()` 不再是唯一入口。** 7120 里 `qj.b.L()` 只有**一处**调用
   （`qj/b.smali:1720`，来自 `H()` 的 `winForceUpdate` 分支），而真正决定"要不要弹"的
   `no/p2.k(CheckAppUpdate)`（`:248`）由 `no/p2.w()`（`:2653`）调用。⇒ 只钩 `L()` 会漏掉
   非弹窗路径；本次已改为**同时**钩 `no/p2.k`（见 B5）。
3. **`vip_unlock` 的 `aj.a.p()/n()` 在 1890 里对应 `cp.a.p()/n()`，但 1890 新增了 `zg/o`
   的 HD 特权判定**（`o.c()` = `dj/b.w() || o.a()`）。只翻 `cp.a` 的名字盖不到书籍清晰度
   这条新链路 —— 已在 B2 里单独补 `zg/o.c()`/`o.f()` 钩点。
4. **`ov.l`→`ox.l` 构造器在 1890 里只剩 4 个调用点**（`ox/p:2607`、`ox/o:2225/4865`、
   `ImageListScreenKt:6841`），7112 的调用点分布不同。钩子本身能挂（169/169 已证），
   但"每次合成都会走它"这个前提需要真机再确认。

## 兼容性保证

`HostMap.candidates()` 的三侧顺序：

* `LEGACY`（≤1860）：`[baseline, v1865]` —— 与加 1890 之前**逐字节相同**；
* `NEW`（1865/1870/1880）：`[v1865, baseline]` —— 与加 1890 之前**逐字节相同**；
* `SEVEN120`（1890）：`[v7120 ?: baseline]` —— **不拿基线兜底**。1890 里 `di.a`/`fh.a`/`aj.a`
  等基线短名仍在，但指向别的类；拿它们兜底会"钩到错的方法"，比 MISSING 更难发现。

`HostVersion`：基线 `7.12.0/1890`；`COMPATIBLE_VERSIONS` 含 `7.11.2/1880`、`7.11.0/1870`、
`6.21.11/1865`、`7.10.2/1860`、`7.10.0/1850`、`7.9.0/1840`。
