# 适配快对 7.14.0 / 1920（正式版）与 6.24.13 / 1925（内测版）

> 目标包 A：`com.kuaiduizuoye.scan` **7.14.0 / 1920**（arm64，50,689,262 B，
> sha256 `5987c5df676768168c5ff93ef38fbe65e7a523667fa132e28a1f7800d1339c5d`）。
> 解包树：`work/apktool_out_7140`（61,049 个 smali）。对照树：`work/apktool_out_7132`（7.13.2 / 1910，60,413 个）。
>
> 目标包 B：`com.kuaiduizuoye.scan` **6.24.13 / 1925**（内测包
> `math-753ccb3574f2f52913a365ce03d811f5(1).apk`，50,503,346 B，
> sha256 `3dcd52f1a78ad8960fed0473a52450411031beeb7aff0b91dfce8625b9e04683`）。
> 解包树：`work/apktool_out_beta_1226`（60,632 个 smali）。

## 结论

两个包是**两套新的 R8 映射**，互不相同，也都不等于 7.13.2/1910（`uo.f` 一侧）：

| | 7.14.0 / 1920 | 6.24.13 / 1925 |
|---|---|---|
| HostMap 侧 | 第五套 `HostSide.SEVEN140` | 第六套 `HostSide.BETA62413` |
| 类映射列 | `v7140` | `v62413` |
| 类指纹 | 41 / 41 条 `ok=41 mismatch=0 missing=0` | 同左 |

本轮把 `HostMap.RENAMES` 从 39 条扩到 **41 条**（新增 `vexplain.rewardGate` /
`vexplain.rewardIface`），每条都按"类指纹 + 方法签名 + 字段/字符串锚点"核对过，
两个新版本全部目标都有名字；没有"仅回退旧短名"的条目。

`HostVersion` 的主基线升到 **7.14.0 / 1920**；`:1920` 与 `:1925` 在 `HostMap.detect()`
里各走自己的一侧，`:1910` / `:1900` / `:1890` / `:1880` / `:1860` 等旧版保留兼容。

## 类名映射（`HostMap.RENAMES` 新列）

短名类（41 条全部列在 `HostMap.kt` 的 `RENAMES`；下表列出发生重命名的 21 条）：

| id | 7.13.2 / 1910 | 7.14.0 / 1920 | 6.24.13 / 1925 |
|---|---|---|---|
| `ads.splash` | `mg.a` | `lg.a` | `gg.a` |
| `ads.slot` | `zf.c` | `yf.f` | `tf.f` |
| `ads.popup.showArg` | `wj.a` | `ck.a` | `xj.a` |
| `crypto` | `uo.f` | `jp.f` | `ep.f` |
| `vexplain.rewardGate` | `n30.a` | `d40.a` | `x30.a` |
| `vexplain.rewardIface` | `n30.b` | `d40.b` | `x30.b` |
| `host.popwin` | `wj.b` | `ck.f` | `xj.f` |
| `host.updateModel` | `to.p2` | `com.kuaiduizuoye.scan.utils.UpdateChecker` | 同左 |
| `host.parentmode` | `zl.b` | `im.b` | `dm.b` |
| `host.pagehelper` | `yu.f` | `ov.f` | `iv.f` |
| `host.pagehelper.cb` | `yu.f\$e` | `ov.f\$e` | `iv.f\$e` |
| `host.bodyClass` | `nk.a` | `uk.a` | `pk.a` |
| `host.antidetect` | `mg.g` | `lg.g` | `gg.g` |
| `host.vipGate` | `ip.a` | `xp.a` | `sp.a` |
| `host.scanPage` | `wx.l` | `ny.l` | `hy.l` |
| `fastad.initArg` | `bd.a` | `ad.a` | `vc.a` |
| `book.hdPrivilege` | `fh.o` | `fh.s` | `ah.s` |
| `book.zoomConst` | `zo.c` | `op.c` | `jp.c` |
| `policy.linkSpan` | `mf.f` | `lf.h` | `ff.h` |
| `policy.summary` | `mf.k` | `lf.m` | `ff.m` |
| `ads.floatWindow` | `qf.i0` | `pf.u0` | `kf.u0` |

纯搬包类（`ads.mainBanner` / `ads.feed.container` / `ads.feed.image` /
`ads.popup.dialog` / `vip.payDialog` / `vip.membershipCard` / `vip.tabConfig` /
`vip.titleTab` / `vip.statusAction` / `pay.fetchInfos` / `vip.limitModel` /
`host.bookPicturePage` / `mine.mallBanner` / `hybrid.cachePage` / `mine.mallBannerVh` /
`book.touchImage` / `mine.aiFragment` / `book.answerAdapter` / `home.customTextView` /
`vip.questionPrivilege`）在两个新版本里包路径不变，沿用 `v7130`/`v7120` 列。

### 为什么 `host.updateModel` 长了个语义名

7.14.0 与 6.24.13 把强制更新判定模型从 `to.p2` 改成
`com.kuaiduizuoye.scan.utils.UpdateChecker`（真实类，不是短名）。方法表里能看到
`k(CheckAppUpdate)` 的等价物是 `l(CheckAppUpdate)`，`w(DialogUtil,Activity,CheckAppUpdate,File)`
的等价物是 `x(...)`，另外多了一个 `y()`；方法体锚点（`CheckAppUpdate` /
`DialogUtil` / `ForceUpdate` 分支）逐条对上。

## 方法名平移（`HostMap.MEMBERS` 新增 12 条）

| 类 | 7.13.2 方法 | 7.14.0 / 6.24.13 方法 | 依据 |
|---|---|---|---|
| `ads.slot` (`di.a`) | `d` `f` `h` `j` `k` | `f` `h` `j` `l` `m` | 新增 2 个 synthetic lambda，方法整体 +2；`d(I)`/`f(I)`/`h(I)` 返回 `InitAdConfig$ListItem$AdlistItem`，`j()Z`/`k()Z` 对到 `l()Z`/`m()Z` |
| `host.popwin` (`hh.y`) | `F` `H` `L` | `J` `L` `P` | 旧 `F()` 的 body = 新 `J()`（`AbSdk…I0 → H0`、同一 `zyb://kd-vip/page/vip-buy-paisou`）、`H(String,ListItem)` = `L(...)`、旧 `L()` = 新 `P()`（`FORCE_UPDATE` → `UpdateChecker.u`） |
| `host.updateModel` (`um.z2`) | `k` `w` | `l` `x` | `l(CheckAppUpdate)` / `x(DialogUtil,Activity,CheckAppUpdate,File)` 与旧 `k` / `w` 的方法体逐句同构 |
| `host.parentmode` (`ul.b`) | `f` `l` | `h` `n` | 新增 2 个 synthetic lambda 在前，方法整体 +2；旧 `f()LParentCtrlData;` → `h()`；旧 `l(ParentCtrlData,int,Callback)` → `n(...)`（`n`/`r` 同签名，按 `updateServerCurrentMode` body 区分） |
| `mine.aiFragment` (`MineAiFragment`) | `Z0` | `e1` | 旧 `b1(View,View,TemplateItems,String,ConfMyCard,LottieAnimationView,i)` → `e1(...)`（旧私有 `e1(View,View,ConfMyCard)` 已消失） |

`ads.slot` 的 5 条新增对全部在 `HostMap.kt` 的 `MEMBERS`；`member_map` 的键按基线字面量建，
所以调用点仍写 `"di.a"` / `"hh.y"` / `"um.z2"` / `"ul.b"`，不需要改功能代码。

## 静态门禁（两棵新树）

```bash
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_7140 --no-callers
# [check] 233/233 resolved
python3 kit/scripts/check_hook_targets.py --smali work/apktool_out_beta_1226 --no-callers
# [check] 233/233 resolved

python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out_7140 --quiet
# [sig] 187 hooks: 186 签名吻合 / 0 不符 / 1 无法静态判定
python3 kit/scripts/check_hook_signatures.py --smali work/apktool_out_beta_1226 --quiet
# 同左（1 条是 `mask.d.<init>` 的构造器签名，工具静态不可解，不是本轮新增）

python3 kit/scripts/check_hook_callers.py --smali work/apktool_out_7140 --quiet
# [callers] 187 个目标：182 有外部调用 / 0 无调用方 / 0 仅自调用 / 5 已登记死代码
python3 kit/scripts/check_hook_callers.py --smali work/apktool_out_beta_1226 --quiet
# 同左

python3 kit/scripts/hostmap_fingerprint.py --verify-kotlin work/apktool_out_7140
# [fp] kotlin-vs-tree side=SEVEN140: 41 entries, 0 mismatched, 0 missing
python3 kit/scripts/hostmap_fingerprint.py --verify-kotlin work/apktool_out_beta_1226
# [fp] kotlin-vs-tree side=BETA62413: 41 entries, 0 mismatched, 0 missing
```

旧树同步复核（`work/apktool_out` 1860、`work/apktool_out_7112` 1880、`work/apktool_out_7120` 1890、
`work/apktool_out_7132` 1910）：`--verify-kotlin` 全部 `41 entries, 0 mismatched, 0 missing`。

## 真机（免 root，`emulator-5556` / AVD `kd3`，Android 16 / SDK 36，LSPatch 1.2）

用 `module/scripts/pack_lspatch.sh` 分别内嵌本轮 **`app-release.apk`（KdKit 2.0.3 / 75，
sha256 `7ec9d9886d82ac364d17cee78eb8e65ca883005e51d8d0643f0b5f760c72ac5d`）**
到两个宿主原包，装后冷启动（`am force-stop` → `logcat -c` → 起 `AliasActivityDefault`）：

### 7.14.0 / 1920

```
[KdKit] module loaded (api=102, framework=LSPatch 1.2)
[KdKit] HostMap fp side=SEVEN140 ok=41 mismatch=0 missing=0
[KdKit] host com.kuaiduizuoye.scan 7.14.0 (1920) sdk=36
[KdKit] HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped
[KdKit] blocked ad slot read: di.a.d(501)
[KdKit] RemoveSplashAd: blocked InitActivity.x (splash banner)
[KdKit] RemoveVipTab: hid titleVip
[KdKit] VipPromo: hid MineMembershipCardsView
[KdKit] VipPromo: hid on setText "会员专享3900万视频资源 搜一题会一题"
[KdKit] VipPromo: blocked winVIPBottom
[KdKit] VipPromo: hid on setText "新用户特惠 ¥1.9开通会员"
```

`hook failed` 0 行、`SKIPPED` 0 行；`uiautomator dump` 的「我的」页文本无任何会员推广项
（只有「我的资料 / 传教辅 / … / 更多功能」），截图见 `work/noroot_test/7140_mine_final.png`。

### 6.24.13 / 1925

```
[KdKit] module loaded (api=102, framework=LSPatch 1.2)
[KdKit] HostMap fp side=BETA62413 ok=41 mismatch=0 missing=0
[KdKit] host com.kuaiduizuoye.scan 6.24.13 (1925) sdk=36
[KdKit] HookCore audit: ready 52/52 features, hooks 195 ok / 0 failed / 0 skipped
[KdKit] blocked ad slot read: di.a.d(501)
[KdKit] RemoveSplashAd: blocked InitActivity.x (splash banner)
[KdKit] RemoveVipTab: hid titleVip
[KdKit] VipPromo: hid MineMembershipCardsView
[KdKit] VipPromo: hid on setText "会员专享3900万视频资源 搜一题会一题"
[KdKit] VipPromo: blocked winVIPBottom
[KdKit] VipPromo: hid on setText "新用户特惠 ¥1.9开通会员"
```

`hook failed` 0 行、`SKIPPED` 0 行；截图见 `work/noroot_test/62413_home_final.png` /
`62413_mine_final.png`。

原始 KdKit logcat 归档：`evidence/hostmap-7140/logcat-7.14.0-cold.txt.gz` 与
`evidence/hostmap-7140/logcat-6.24.13-cold.txt.gz`。

## 其他改动

- `HostVersion.kt`：`BASELINE_VERSION_NAME/CODE = "7.14.0" / 1920`；`COMPATIBLE_VERSIONS`
  新增 `7.13.2/1910`、`6.24.13/1925`。
- `module/scripts/verify.sh`：默认 `KD_APK_TREE=work/apktool_out_7140`。
- `PromoClean.kt`：`newerHost` 纳入 `SEVEN140` / `BETA62413`（这两个版本的
  `AiVipTabConfig` 存在，不再错误跳过）。
- `Xp.kt`：`HostMap.candidates` 返回空（未验证映射）时直接记录 skipped，不再继续拿空候选；
  `BookDownload.readString` 从 `getField` 回退 `getDeclaredField`（`H0` 是 private）。
- 测试：`HostMapFingerprintTest` 断言 1920/1925 全部目标与方法名；Python
  `test_hostmap_fingerprint` 要求六侧齐全（原来是四侧）。
