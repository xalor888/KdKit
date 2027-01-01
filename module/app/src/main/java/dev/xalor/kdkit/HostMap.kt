package dev.xalor.kdkit

import dev.xalor.kdkit.hook.Helpers
import dev.xalor.kdkit.util.Xp

/**
 * 宿主**混淆名映射** —— 一份模块源码，同时钩住两个混淆映射完全不同的快对。
 *
 * ### 为什么需要它（而不是把类名改成新的）
 *
 * 整套钩子建立在 **7.10.2 / 1860** 的混淆名上。内测包 **6.21.11 / 1865** 的 R8 映射是
 * 另一套：同一个原始类拿到的短名不同（`di.a` 在 1865 里变成了**另一个类**）。
 * 所以"把旧名直接替换成新名"会立刻打断 7.10.2 —— 那才是主基线。
 *
 * 正确做法是**保留基线字面量**（调用点仍写基线名 `"di.a"` + 方法名 `"d"`，静态门禁与文档
 * 都按基线名对齐），由本表在**运行时**把逻辑目标翻译成当前宿主的那一侧；钩子安装处则由
 * [Xp] 依次尝试候选名（见 `Xp.candidates`），所以"名字变了"退化成"换一个候选"，
 * 而不是"静默失效"。
 *
 * ### 表怎么读
 *
 * 四个名字：**逻辑 id**（稳定、与混淆无关，日志/文档用它）、**基线名**、**新侧名**
 * （1865/1870/1880 共用同一套 R8 映射）、**7.12.0 名**；7.13.0/1900 是第四套映射，
 * 单独一列 `v7130`（2026-12-14 实测：19 条宿主角全部换名，方法名不变）。
 * 每一条都是实测出来的**等价类**，不是猜的（`work/compat1865/ADS.md` 有逐条证据）：
 *
 * | id | 7.10.2 / 1860 | 6.21.11 / 1865 | 判定依据 |
 * |---|---|---|---|
 * | `ads.splash` | `dj.a` | `bj.a` | 12 个方法**逐条描述符相同**、字段相同（`a/b/c/d` + `changeQuickRedirect`）、`j(Activity)`/`k()Z`/`g()Z` 同形；全 APK 调用数逐方法相同（1/1/1） |
 * | `ads.slot` | `di.a` | `bi.a` | 12 个方法逐条描述符相同（`d(I)`/`f(I)`/`h(I)` 返回 `InitAdConfig$ListItem$AdlistItem`，`j()Z`/`k()Z`）；调用数相同（`d` 12 / `j` 22 / `l` 18 / `f` 4 / `h` 4） |
 * | `ads.popup.showArg` | `fh.a` | `dh.a` | 3 个抽象方法完全相同（`a(String)`/`b(String)`/`c()Z`），`PopupAdvertisementDialog.g` 的第二个形参就是它 |
 * | `crypto` | `vm.g` | `tm.g` | 28 个方法逐条描述符相同（`h(String)`/`i(String)`/`k(Object)`/`t(Object,Z)`/`o`/`p`/`u`/`z()`）、字段相同（`d` 单例 / `a` 队列 / `b` 密钥 / `c`）；16 条 `RC4Helper` 字符串相同（`updateKey()  key : `、`RC4_DECRYPT_ERROR`） |
 *
 * 宿主角（`features/host/` 下的功能，逐条证据与两棵树的门禁输出在 `work/compat1865/HOST.md`）：
 *
 * | id | 7.10.2 / 1860 | 6.21.11 / 1865 | 判定依据 |
 * |---|---|---|---|
 * | `host.popwin` | `hh.y` | `fh.y` | 39 个方法逐条同名；10 个 `win*` 串同一行（`winVIPBottom` `:1520`）；`F()` 的销售页 URL `:898`；整文件 diff 只有 `.field h` 与内部类自引用 |
 * | `host.updateModel` | `um.z2` | `sm.z2` | 24 个方法逐条同名（唯一差异 `t()` 的 `fh/a→dh/a`）；`k(CheckAppUpdate)` `:248` 同号 |
 * | `host.parentmode` | `ul.b` | `sl.b` | 17 个方法逐条同名（唯一差异是 synthetic bridge 的首参）；`KdcoreUserSetParentMode` 唯一引用者 `$b` 同一行号组 |
 * | `host.pagehelper` | `ps.f` | `ns.f` | 19 个方法逐条同名；`a(...)` `:30` 同号；3 处调用点同文件同行（`EncryptDataRequestAction:190` / `CoreHttpRequestAction:905,960`） |
 * | `host.pagehelper.cb` | `ps.f$e` | `ns.f$e` | 同上（`a`/`b` 的首参接口） |
 * | `host.bodyClass` | `kl.a` | `il.a` | `:1524` 同一条指令 `HWRequest.getBody()[B`；19 个方法逐条同名；`.super Lcom/android/volley/d;` 同 |
 * | `host.antidetect` | `dj.f` | `bj.f` | 4 个方法逐条同名；`TracerPid` `:413` 同号；diff 只有 4 个 `const/16` 平移 |
 * | `host.vipGate` | `aj.a` | `yi.a` | 17 个方法逐条同名；`p()` `:2139` / `n()` `:1800` 同号；外部锚点 `VipCurrentStatusWebAction:290` 同一调用 |
 * | `host.scanPage` | `ov.l` | `mv.l` | 102 个方法；14 形参构造器 `:286` 同号同签名；字段 `q`/`r` `:70`/`:72`；差异只有 `g30/f→e30/f` |
 * | `fastad.initArg` | `yc.a` | `wc.a` | 两个抽象方法同名同签名（`fail(ILjava/lang/String;)V` + `success()V`）；4 个 `init*` `:242` 同号、只差形参 |
 *
 * **方法名在这十四对里一个都没变**（`descriptor-diff = EMPTY`，除 `ov.l` 的协程 `Continuation`
 * 包整体平移、`hh.y`/`um.z2` 的 `fh/a→dh/a`），变的只有类名，所以本表
 * 只映射类。哪天某个方法名也挪了，就在 [Rename] 里加方法名一侧，别在调用点写两套。
 *
 * **顺序不能反**：1865 里 `yc.a`/`aj.a`/`ul.b`/`kl.a`/`ov.l`/`fh.a` 这些基线短名**仍然存在**，
 * 只是指向了别的类（R8 名字回收）。所以 [candidates] 永远是"当前宿主那一侧排第一"，
 * 且 [is1865] 的三档判定不允许把"未知"当成"基线"。
 *
 * ### 谁来读这张表
 *
 * * 运行时：本对象（[Xp] 与功能代码都经过它）；
 * * 静态门禁：`kit/scripts/hook_vocab.py` 用 `Rename("id", "基线名", "1865 名")` 这一行的
 *   **字面格式**解析它，`check_hook_targets.py` / `check_hook_signatures.py` 因此能在
 *   **任意一棵树**上把基线字面量解析到该树里真实存在的那一侧。
 *   ⇒ **改这张表不用改门禁**，但改动格式会让门禁失去映射（`hook_vocab.HOSTMAP_RE`）。
 *
 * ### 版本怎么判（三档，不允许猜错）
 *
 * 1. `HostVersion.versionCode` 是已知的新侧版本（1865 / 1870 / 1880）⇒ 新侧；
 * 2. 读过版本行且不在上述集合 ⇒ 基线侧（未来版本也按基线走：与旧行为一致，只警告不崩）；
 * 3. **版本行还没读到**（`HostVersion.read` 在 `handleLoadPackage` 早期常常拿不到 Context，
 *    会退化成后台重试，此时 `versionCode == -1`）⇒ 用**类名指纹**判：`tm.g` 只存在于 1865、
 *    `vm.g` 只存在于基线。指纹判完缓存，不等那次重试。
 */
object HostMap {

    /**
     * 新侧版本：1865 = 内测包 6.21.11；1870 = 正式 7.11.0；1880 = 正式 7.11.2。
     * 三者用同一套 R8 映射（14 个宿主角逐类核过，见 `module/MIGRATION-7112.md`）。
     */
    const val VERSION_CODE_1865 = 1865L
    const val VERSION_CODE_7110 = 1870L
    const val VERSION_CODE_7112 = 1880L
    /** 7.12.0 / 1890 —— 第三套 R8 映射（2026-12-06 实测：14 条宿主角里 13 条整体重排）。 */
    const val VERSION_CODE_7120 = 1890L
    /**
     * 7.13.0 / 1900 —— **第四套** R8 映射（2026-12-14 实测）。
     *
     * 这一轮 R8 把短名整体平移了一格：`qj→wj`、`no→to`、`tl→zl`、`qu→yu`、`hk→nk`、
     * `gg→mg`、`cp→ip`、`oo→uo`、`ox→wx`、`kf→qf`、`zg→fh`、`ff→mf`。方法名、字段、
     * 绝大多数方法体**逐行不变**（见 `module/MIGRATION-7130.md` 的锚点表）。
     * 所以这一侧只映射类名，[MEMBERS] 不需要加条目。
     */
    const val VERSION_CODE_7130 = 1900L
    /**
     * 7.13.2 / 1910 —— 与 7.13.0/1900 **同一份代码**（2026-12-19 逐字节 diff：60,413 个 smali
     * 文件、97 个 assets、5,176 个 res、34 个 .so 全等，只有 versionName / versionCode /
     * 签名块变了，见 `work/reverse7132/REPORT-7132.md`）。
     *
     * 所以它复用 [HostSide.SEVEN130] 那张表，**没有新列**；这里只登记版本号，免得 1910
     * 落进 `code > 0` 的"未知侧"分支去试 7.10.2 的基线短名（那 14 条全错）。
     */
    const val VERSION_CODE_7132 = 1910L
    /** 7.14.0 / 1920 —— 正式版，第五套 R8 映射（41 条逻辑目标全部适配，见 `module/MIGRATION-7140.md`）。 */
    const val VERSION_CODE_7140 = 1920L
    /** 6.24.13 / 1925 —— 内测版，第六套 R8 映射（41 条逻辑目标全部适配，同上）。 */
    const val VERSION_CODE_BETA_62413 = 1925L
    /**
     * 7.14.2 / 1930 —— 正式版。60,632 个 smali 与 6.24.13/1925 **逐字节相同**
     * （整棵解包树只差 versionName/versionCode、渠道文件和签名），复用
     * [HostSide.BETA62413] 的第六套映射，不新增映射列。见 `module/MIGRATION-7142.md`。
     */
    const val VERSION_CODE_7142 = 1930L

    /**
     * 宿主处于**哪一套混淆映射**。各侧各自独立，不能把"未知"当成任何一侧。
     *
     * * [LEGACY]    —— 7.10.2/1860 及更早（表里的"基线字面量"侧）；
     * * [NEW]       —— 6.21.11/1865、7.11.0/1870、7.11.2/1880（共用一套映射）；
     * * [SEVEN120]  —— 7.12.0/1890（整体重排，见 `module/MIGRATION-7120.md`）；
     * * [SEVEN130]  —— 7.13.0/1900、7.13.2/1910（第四套映射，短名整体平移，见 `module/MIGRATION-7130.md`）；
     * * [SEVEN140]  —— 7.14.0/1920（第五套映射，41 条逻辑目标逐条适配，见 `module/MIGRATION-7140.md`）；
     * * [BETA62413] —— 6.24.13/1925、7.14.2/1930（第六套映射，两版 dex 逐字节相同，同上）。
     */
    enum class HostSide { LEGACY, NEW, SEVEN120, SEVEN130, SEVEN140, BETA62413 }

    /**
     * 一个"逻辑目标"在各宿主里的混淆名。
     *
     * 文本格式被 `kit/scripts/hook_vocab.py::HOSTMAP_RE` 解析 —— 加条目照抄这一行的形状。
     * [v7120] / [v7130] / [v7140] / [v62413] 为 null 表示该列沿用上一侧（或未适配，见 [hasVerifiedMapping]）。
     */
    data class Rename(
        val id: String,
        val baseline: String,
        val v1865: String,
        val v7120: String? = null,
        val v7130: String? = null,
        val v7140: String? = null,
        val v62413: String? = null,
    )

    /**
     * 一个"逻辑目标"的**方法名**在各宿主里的写法（类名不变、方法名重排时用）。
     *
     * 7.12.0 只有少数类动了方法名：`oo.f`（RC4）整类平移、`MainBottomPayDialog.P→Q`、
     * `CommonWebPictureBrowseActivity.o2→K1 / v2→R1`。证据逐条在 `MIGRATION-7120.md`。
     * 7.14.0 / 6.24.13 动了 `ads.slot`（`d/f/h/j/k→f/h/j/l/m`）、`host.popwin`（`F/H/L→J/L/P`）、
     * `host.updateModel`（`k/w→l/x`）、`host.parentmode`（`f/l→h/n`）、`mine.aiFragment`（`Z0→e1`）。
     * 文本格式同样被 `hook_vocab.MEMBER_RE` 解析 —— 照抄这一行的形状。
     */
    data class MemberRename(
        val id: String,
        val baseline: String,
        val v1865: String,
        val v7120: String? = null,
        val v7130: String? = null,
        val v7140: String? = null,
        val v62413: String? = null,
    )

    // 表本体。顺序无关；id 唯一。**每加一行都要能在两棵树上验证**（ADS.md 的流程）。
    private val RENAMES = listOf(
        Rename("ads.splash", "dj.a", "bj.a", "gg.a", "mg.a", "lg.a", "gg.a"),
        Rename("ads.slot", "di.a", "bi.a", "tf.c", "zf.c", "yf.f", "tf.f"),
        Rename("ads.popup.showArg", "fh.a", "dh.a", "qj.a", "wj.a", "ck.a", "xj.a"),
        Rename("crypto", "vm.g", "tm.g", "oo.f", "uo.f", "jp.f", "ep.f"),
        Rename("vexplain.rewardGate", "r10.a", "p10.a", "f30.a", "n30.a", "d40.a", "x30.a"),
        Rename("vexplain.rewardIface", "r10.b", "p10.b", "f30.b", "n30.b", "d40.b", "x30.b"),
        // ── 宿主角（features/host 下；证据逐条见 `work/compat1865/HOST.md`） ─────────────
        // 服务端弹窗总闸门：`PopwinGate.H`（10 个 win* 分支）/ `SkipForceUpdate.L` / `VipPromo.F`。
        Rename("host.popwin", "hh.y", "fh.y", "qj.b", "wj.b", "ck.f", "xj.f"),
        // 强制更新的判定输入：`SkipForceUpdate.k(CheckAppUpdate)`（7.14.0/6.24.13 恢复语义名 `UpdateChecker`）。
        Rename("host.updateModel", "um.z2", "sm.z2", "no.p2", "to.p2", "com.kuaiduizuoye.scan.utils.UpdateChecker", "com.kuaiduizuoye.scan.utils.UpdateChecker"),
        // 家长模式门面：`ParentCtrlProbe.f()` 读侧 + `ParentModeWriteProbe.l(...)` 写侧。
        Rename("host.parentmode", "ul.b", "sl.b", "tl.b", "zl.b", "im.b", "dm.b"),
        // 页面请求的 7 参发出点：`PageRequestLog.a(回调,url,params,type,method,headers,extra)`。
        Rename("host.pagehelper", "ps.f", "ns.f", "qu.f", "yu.f", "ov.f", "iv.f"),
        // 上面那条的首参接口（`ps.f$e` 的匿名实现是发起方 action）。
        Rename("host.pagehelper.cb", "ps.f\$e", "ns.f\$e", "qu.f\$e", "yu.f\$e", "ov.f\$e", "iv.f\$e"),
        // Compose 侧另一个 `d` 子类：`HttpBodyProbe` 钩它的 `getBody()`。
        Rename("host.bodyClass", "kl.a", "il.a", "hk.a", "nk.a", "uk.a", "pk.a"),
        // 反调试判定三件套：`AntiDetect` 的 `d()`/`a()`/`c(Context)`。
        Rename("host.antidetect", "dj.f", "bj.f", "gg.g", "mg.g", "lg.g", "gg.g"),
        // 会员判定类：`VipUnlock.p()`（vip）/ `.n()`（tbxVip）。
        Rename("host.vipGate", "aj.a", "yi.a", "cp.a", "ip.a", "xp.a", "sp.a"),
        // 扫描/合成页的会话对象：`WatermarkOff` 钩其 14 形参构造器置 `r`/`q` 字段。
        Rename("host.scanPage", "ov.l", "mv.l", "ox.l", "wx.l", "ny.l", "hy.l"),
        // 三方广告 SDK 四个 `init*` 的公共形参接口（`getSdk` 回调）。
        Rename("fastad.initArg", "yc.a", "wc.a", "vc.a", "bd.a", "ad.a", "vc.a"),
        // ── 纯搬包（类名不变、包路径整体搬；7.12.0 侧见 MIGRATION-7120.md） ──────────
        Rename("ads.mainBanner", "com.kuaiduizuoye.scan.activity.main.widget.MainAdvertiseImageView",
            "com.kuaiduizuoye.scan.activity.main.widget.MainAdvertiseImageView",
            "com.kuaiduizuoye.scan.oldmain.components.MainAdvertiseImageView"),
        Rename("ads.feed.container", "com.kuaiduizuoye.scan.activity.advertisement.sell.widget.DetailSellAdxContainerAdView",
            "com.kuaiduizuoye.scan.activity.advertisement.sell.widget.DetailSellAdxContainerAdView",
            "com.kuaiduizuoye.scan.impad.components.sell.DetailSellAdxContainerAdView"),
        Rename("ads.feed.image", "com.kuaiduizuoye.scan.activity.advertisement.sell.widget.DetailSellAdxImageAdView",
            "com.kuaiduizuoye.scan.activity.advertisement.sell.widget.DetailSellAdxImageAdView",
            "com.kuaiduizuoye.scan.impad.components.sell.DetailSellAdxImageAdView"),
        Rename("ads.popup.dialog", "com.kuaiduizuoye.scan.activity.advertisement.popup.widget.PopupAdvertisementDialog",
            "com.kuaiduizuoye.scan.activity.advertisement.popup.widget.PopupAdvertisementDialog",
            "com.kuaiduizuoye.scan.impad.components.popup.PopupAdvertisementDialog"),
        Rename("vip.payDialog", "com.kuaiduizuoye.scan.activity.main.util.MainBottomPayDialog",
            "com.kuaiduizuoye.scan.activity.main.util.MainBottomPayDialog",
            "com.kuaiduizuoye.scan.maindialog.components.pay.MainBottomPayDialog"),
        Rename("vip.membershipCard", "com.kuaiduizuoye.scan.activity.mine.widget.MineMembershipCardsView",
            "com.kuaiduizuoye.scan.activity.mine.widget.MineMembershipCardsView",
            "com.kuaiduizuoye.scan.mine.pages.mine.membership.MineMembershipCardsView"),
        // 首页顶栏 VIP tab：7.12.0 起从 `activity.main.*` 搬到 `main.pages / viptab.api`。
        Rename("vip.tabConfig",
            "com.kuaiduizuoye.scan.activity.main.viptab.AiVipTabConfig",
            "com.kuaiduizuoye.scan.activity.main.viptab.AiVipTabConfig",
            "com.kuaiduizuoye.scan.viptab.api.AiVipTabConfig"),
        Rename("vip.titleTab",
            "com.kuaiduizuoye.scan.activity.main.widget.homeai.MainAiTitleTabView",
            "com.kuaiduizuoye.scan.activity.main.widget.homeai.MainAiTitleTabView",
            "com.kuaiduizuoye.scan.main.pages.MainAiTitleTabView"),
        Rename("vip.statusAction", "com.kuaiduizuoye.scan.web.actions.VipCurrentStatusWebAction",
            "com.kuaiduizuoye.scan.web.actions.VipCurrentStatusWebAction",
            "com.kuaiduizuoye.scan.vip.bridge.VipCurrentStatusWebAction", "com.kuaiduizuoye.scan.vip.bridge.VipCurrentStatusWebAction", "com.kuaiduizuoye.scan.vip.bridge.VipCurrentStatusWebAction"),
        Rename("pay.fetchInfos", "com.kuaiduizuoye.scan.web.actions.FetchPayInfosAction",
            "com.kuaiduizuoye.scan.web.actions.FetchPayInfosAction",
            "com.kuaiduizuoye.scan.pay.bridge.FetchPayInfosAction", "com.kuaiduizuoye.scan.pay.bridge.FetchPayInfosAction", "com.kuaiduizuoye.scan.pay.bridge.FetchPayInfosAction"),
        Rename("vip.limitModel", "com.kuaiduizuoye.scan.web.VipLimitViewModel",
            "com.kuaiduizuoye.scan.web.VipLimitViewModel",
            "com.kuaiduizuoye.scan.vip.components.limit.VipLimitViewModel", "com.kuaiduizuoye.scan.vip.components.limit.VipLimitViewModel", "com.kuaiduizuoye.scan.vip.components.limit.VipLimitViewModel"),
        // 整本书图片浏览页（B1 允许截屏的钩子目标）：7.12.0 搬进 `bookdetail.pages.picture`。
        Rename("host.bookPicturePage",
            "com.kuaiduizuoye.scan.activity.scan.activity.BookCompleteDetailsPictureBrowseActivity",
            "com.kuaiduizuoye.scan.activity.scan.activity.BookCompleteDetailsPictureBrowseActivity",
            "com.kuaiduizuoye.scan.bookdetail.pages.picture.BookCompleteDetailsPictureBrowseActivity"),
        // 「我的」页商城横幅（VIP/开通推广位）：`AdConfig.mineMallBanners` 的唯一渲染器。
        // 7.12.0 从 `activity.mine.adapter` 搬到 `mine.pages.mine.adapter`（类名不变）。
        Rename("mine.mallBanner",
            "com.kuaiduizuoye.scan.activity.mine.adapter.MallBannerAdapter",
            "com.kuaiduizuoye.scan.activity.mine.adapter.MallBannerAdapter",
            "com.kuaiduizuoye.scan.mine.pages.mine.adapter.MallBannerAdapter"),
        // 书籍 HD 特权判定（`o.c()` = 有 HD 特权；`o.f(String)` = 今天还弹不弹购买窗）。
        // 7.10.2/1860 = `qi.p0`，6.21.11~7.11.2 = `oi.p0`，7.12.0 = `zg.o`；
        // 三个文件逐行同构（唯一差异：1890 多一个 `h(SaleClarity)` 写入方），见 MIGRATION-7120.md。
        Rename("book.hdPrivilege", "qi.p0", "oi.p0", "zg.o", "fh.o", "fh.s", "ah.s"),
        // 书籍图片浏览的缩放上限常量：`b:F = 5.0f`（`<clinit>` 里 `const/high16 0x40a00000`）。
        // 7.10.2/1860 = `cn.c`，6.21.11~7.11.2 = `an.c`，7.12.0 = `to.c`（三份逐行一致）。
        Rename("book.zoomConst", "cn.c", "an.c", "to.c", "zo.c", "op.c", "jp.c"),
        // 隐私政策摘要里的链接点击处理（`ClickableSpan.onClick`）：
        // 7.10.2/1860 = `tg.f`，6.21.11~7.11.2 = `rg.f`，7.12.0 = `ff.f`
        // （`<init>(String,Activity)` / `onClick(View)` / `updateDrawState` 逐行一致）。
        Rename("policy.linkSpan", "tg.f", "rg.f", "ff.f", "mf.f", "lf.h", "ff.h"),
        // 隐私政策摘要页本身（`q()` 硬编码 HTML，`u(String,TextView)` 把 URLSpan 换成上面那个 span）。
        Rename("policy.summary", "tg.k", "rg.k", "ff.k", "mf.k", "lf.m", "ff.m"),
        // 宿主内置 WebView 页（隐私政策链接的落点）：
        // 7.10.2~7.11.2 = `activity.common`，7.12.0 = `hybrid.pages.web`。
        Rename("hybrid.cachePage",
            "com.kuaiduizuoye.scan.activity.common.CommonCacheHybridActivity",
            "com.kuaiduizuoye.scan.activity.common.CommonCacheHybridActivity",
            "com.kuaiduizuoye.scan.hybrid.pages.web.CommonCacheHybridActivity"),
        // 「我的」页 RecyclerView 的商城横幅 ViewHolder（`AdConfig.mineMallBanners` 的承载者）。
        Rename("mine.mallBannerVh",
            "com.kuaiduizuoye.scan.activity.mine.adapter.MineAdapter\$MallBannerViewHolder",
            "com.kuaiduizuoye.scan.activity.mine.adapter.MineAdapter\$MallBannerViewHolder",
            "com.kuaiduizuoye.scan.mine.pages.mine.adapter.MineAdapter\$MallBannerViewHolder"),
        // 书籍图片浏览的 `TouchImageView`（`zoomMax` 字段就在它上面）：
        // 7.10.2~7.11.2 = `activity.scan.widget`，7.12.0 = `bookdetail.pages.picture.zoom`。
        Rename("book.touchImage",
            "com.kuaiduizuoye.scan.activity.scan.widget.BookDetailCompleteTouchImageView",
            "com.kuaiduizuoye.scan.activity.scan.widget.BookDetailCompleteTouchImageView",
            "com.kuaiduizuoye.scan.bookdetail.pages.picture.zoom.BookDetailCompleteTouchImageView", "com.kuaiduizuoye.scan.bookdetail.pages.picture.zoom.BookDetailCompleteTouchImageView", "com.kuaiduizuoye.scan.bookdetail.pages.picture.zoom.BookDetailCompleteTouchImageView"),
        // 「运营浮窗」广告的数据源：`g()` = 首页 MAIN_FLOATING_DATA，`h()` = 「我的」页
        // MINE_FLOATING_DATA。两个方法在 1860/7112/7120 三棵树里**行号完全一致**
        // （`:2699` / `:2847`），方法名也没变，只有类名搬了：
        //   7.10.2/1860 `hh.x0` → 6.21.11~7.11.2 `fh.x0` → 7.12.0 `kf.i0`。
        // 「我的」页那条彩色横幅（最近书籍卡片下面）就是 `MineFragment.z0()` 读 `h()` 渲染的
        // —— 它是**原生** `AdConfig.MineFloatingItem`，不是 H5，也不是最近书籍本身。
        Rename("ads.floatWindow", "hh.x0", "fh.x0", "kf.i0", "qf.i0", "pf.u0", "kf.u0"),
        // 「我的」页顶部的会员卡（`ConfMyCard`）：`MineFragment` 的子类
        // 7.10.2/1860 `activity.mine.fragment.MineAiFragment` →
        // 6.21.11~7.11.2 同名 → 7.12.0 `mine.pages.mine.MineAiFragment`。
        // 它的 `vipCardTemplate`（G04 模板）会下载并播放一段 Lottie 动画当卡面背景，
        // 2026-12-06 真机（7.12.0/1890）看到的那条彩色带就是这段动画从
        // 「最近书籍」卡片与「我的资料」卡片之间的 32dp 间隙透出来的。
        Rename("mine.aiFragment",
            "com.kuaiduizuoye.scan.activity.mine.fragment.MineAiFragment",
            "com.kuaiduizuoye.scan.activity.mine.fragment.MineAiFragment",
            "com.kuaiduizuoye.scan.mine.pages.mine.MineAiFragment"),
        // 答案页的页图列表适配器：`f(List<String> urls, String bookId)` 是**唯一**把
        // 这一本的页图 URL 列表交给 UI 的地方（`BookDownload` 从这里取数）。
        // 7.10.2~7.11.2 = `com.kuaiduizuoye.scan.adapter.CheckHomeworkAdapter`，
        // 7.12.0 = `com.kuaiduizuoye.scan.bookdetail.pages.answer.CheckHomeworkAdapter`；
        // `f` 在 `:663` 三棵树同号同签名。
        Rename("book.answerAdapter",
            "com.kuaiduizuoye.scan.adapter.CheckHomeworkAdapter",
            "com.kuaiduizuoye.scan.adapter.CheckHomeworkAdapter",
            "com.kuaiduizuoye.scan.bookdetail.pages.answer.CheckHomeworkAdapter"),
        // 首页「按住 问问」的自绘文本控件。7.10.2~7.11.2 = `activity.main.widget.homeai`，
        // 7.12.0 = `home.pages.aihome.component`；`mPaint` 字段与方法体逐行一致。
        Rename("home.customTextView",
            "com.kuaiduizuoye.scan.activity.main.widget.homeai.CustomTextView",
            "com.kuaiduizuoye.scan.activity.main.widget.homeai.CustomTextView",
            "com.kuaiduizuoye.scan.home.pages.aihome.component.CustomTextView"),
        // 视频页「开通VIP，百万视频免费看」特权弹窗：7.10.2~7.11.2 = `activity.vip.vipquestion`，
        // 7.12.0 = `vip.components.question`；`initDialog(Activity,String×5)` 在 `:719` 三棵树同号。
        Rename("vip.questionPrivilege",
            "com.kuaiduizuoye.scan.activity.vip.vipquestion.VipPrivilege",
            "com.kuaiduizuoye.scan.activity.vip.vipquestion.VipPrivilege",
            "com.kuaiduizuoye.scan.vip.components.question.VipPrivilege"),
    )

    /** 基线名 / 1865 名 / 各版名 / id 都能查到同一条。 */
    private val BY_KEY: Map<String, Rename> = buildMap {
        for (r in RENAMES) {
            put(r.id, r)
            put(r.baseline, r)
            put(r.v1865, r)
            r.v7120?.let { put(it, r) }
            r.v7130?.let { put(it, r) }
            r.v7140?.let { put(it, r) }
            r.v62413?.let { put(it, r) }
        }
    }

    /** 只在 1865/1870/1880 侧存在的类名（基线里没有 `tm.g`，1890/1900 里也没有）。 */
    private const val FINGERPRINT_NEW = "tm.g"
    /** 只在 7.12.0/1890 侧存在的类名（`oo.f` 是 RC4 类的新名）。 */
    private const val FINGERPRINT_7120 = "oo.f"
    /** 只在 7.13.0/1900 侧存在的类名（RC4 类在 1900 叫 `uo.f`，1890 里没有）。 */
    private const val FINGERPRINT_7130 = "uo.f"
    /** 只在 7.14.0/1920 侧存在的类名（`ads.floatWindow` 在 1920 叫 `pf.u0`，其余 7 棵树均无）。 */
    private const val FINGERPRINT_7140 = "pf.u0"
    /** 只在 6.24.13/1925、7.14.2/1930 侧存在的类名（`ads.floatWindow` 叫 `kf.u0`，其余树均无）。 */
    private const val FINGERPRINT_62413 = "kf.u0"

    @Volatile
    private var cachedSide: HostSide? = null

    /** 当前宿主处于哪一侧（结果缓存；见类注释的三档判定）。 */
    fun side(): HostSide = cachedSide ?: detect().also { cachedSide = it }

    /** 兼容旧调用点：宿主是否属于"新侧"（1865/1870/1880），7.12.0+ 不算。 */
    fun is1865(): Boolean = side() == HostSide.NEW

    /** 仅供测试/诊断：丢掉缓存（宿主进程内不会用到）。 */
    fun forgetVersion() {
        cachedSide = null
    }

    private fun detect(): HostSide {
        val code = HostVersion.versionCode
        when (code) {
            VERSION_CODE_1865, VERSION_CODE_7110, VERSION_CODE_7112 -> return HostSide.NEW
            VERSION_CODE_7120 -> return HostSide.SEVEN120
            VERSION_CODE_7130, VERSION_CODE_7132 -> return HostSide.SEVEN130
            VERSION_CODE_7140 -> return HostSide.SEVEN140
            VERSION_CODE_BETA_62413, VERSION_CODE_7142 -> return HostSide.BETA62413
        }
        if (code > 0) return HostSide.LEGACY
        // 版本行还没读到：用类名指纹。从新到旧判，最后按基线。
        if (fingerprint(FINGERPRINT_62413)) return HostSide.BETA62413
        if (fingerprint(FINGERPRINT_7140)) return HostSide.SEVEN140
        if (fingerprint(FINGERPRINT_7130)) return HostSide.SEVEN130
        if (fingerprint(FINGERPRINT_7120)) return HostSide.SEVEN120
        if (fingerprint(FINGERPRINT_NEW)) return HostSide.NEW
        return HostSide.LEGACY
    }

    private fun fingerprint(name: String): Boolean {
        val cl = Xp.classLoader ?: return false
        return try {
            Helpers.findClass(name, cl) != null
        } catch (_: Throwable) {
            false
        }
    }

    /** 7.14.0 / 6.24.13 只放行已在对应版本验证过指纹的目标，其余不回退到旧短名。 */
    private fun hasVerifiedMapping(r: Rename, s: HostSide): Boolean = when (s) {
        HostSide.SEVEN140 -> r.v7140 != null || FINGERPRINTS[r.id]?.containsKey(HostSide.SEVEN140) == true
        HostSide.BETA62413 -> r.v62413 != null || FINGERPRINTS[r.id]?.containsKey(HostSide.BETA62413) == true
        else -> true
    }

    /** 某条映射在 [s] 侧的名字（新侧列未填 ⇒ 沿用上一套映射，最后才是基线）。 */
    private fun nameFor(r: Rename, s: HostSide): String = when (s) {
        HostSide.LEGACY -> r.baseline
        HostSide.NEW -> r.v1865
        HostSide.SEVEN120 -> r.v7120 ?: r.baseline
        HostSide.SEVEN130 -> r.v7130 ?: r.v7120 ?: r.baseline
        HostSide.SEVEN140 -> r.v7140 ?: r.v7130 ?: r.v7120 ?: r.baseline
        HostSide.BETA62413 -> r.v62413 ?: r.v7130 ?: r.v7120 ?: r.baseline
    }

    /**
     * 由 `kit/scripts/hostmap_fingerprint.py --emit-kotlin` 生成（1920/1925 行按已验证范围追加）。
     * 指纹 = 类内全部方法签名（去方法名）排序后的 sha256 前 16 位。
     */
    internal val FINGERPRINTS: Map<String, Map<HostSide, String>> = mapOf(
        "ads.splash" to mapOf(HostSide.LEGACY to "41497288e69c9a64", HostSide.NEW to "41497288e69c9a64", HostSide.SEVEN120 to "41497288e69c9a64", HostSide.SEVEN130 to "41497288e69c9a64", HostSide.SEVEN140 to "41497288e69c9a64", HostSide.BETA62413 to "41497288e69c9a64"),
        "ads.slot" to mapOf(HostSide.LEGACY to "53214c278396c444", HostSide.NEW to "53214c278396c444", HostSide.SEVEN120 to "53214c278396c444", HostSide.SEVEN130 to "53214c278396c444", HostSide.SEVEN140 to "684115ea64c644f7", HostSide.BETA62413 to "684115ea64c644f7"),
        "ads.popup.showArg" to mapOf(HostSide.LEGACY to "fd9e031b3c19684a", HostSide.NEW to "fd9e031b3c19684a", HostSide.SEVEN120 to "fd9e031b3c19684a", HostSide.SEVEN130 to "fd9e031b3c19684a", HostSide.SEVEN140 to "fd9e031b3c19684a", HostSide.BETA62413 to "fd9e031b3c19684a"),
        "vexplain.rewardGate" to mapOf(HostSide.LEGACY to "4240b6f9f6d657a7", HostSide.NEW to "ffc50f7a9638194c", HostSide.SEVEN120 to "6e7566bc2899a8b8", HostSide.SEVEN130 to "ce34e1c35e8e3c35", HostSide.SEVEN140 to "b2d58dcce0a5368a", HostSide.BETA62413 to "a90cd072973bf2a1"),
        "vexplain.rewardIface" to mapOf(HostSide.LEGACY to "67b187f0fd035a9b", HostSide.NEW to "67b187f0fd035a9b", HostSide.SEVEN120 to "67b187f0fd035a9b", HostSide.SEVEN130 to "67b187f0fd035a9b", HostSide.SEVEN140 to "67b187f0fd035a9b", HostSide.BETA62413 to "67b187f0fd035a9b"),
        "crypto" to mapOf(HostSide.LEGACY to "5e966efaa4f9b9e1", HostSide.NEW to "1fdd5e03f97f5e0d", HostSide.SEVEN120 to "dc2faed62695c217", HostSide.SEVEN130 to "f19455e9f344e359", HostSide.SEVEN140 to "82c9a8315c6d406f", HostSide.BETA62413 to "742b8a780b08d3a8"),
        "host.popwin" to mapOf(HostSide.LEGACY to "40601ea5cbe13def", HostSide.NEW to "40601ea5cbe13def", HostSide.SEVEN120 to "40601ea5cbe13def", HostSide.SEVEN130 to "40601ea5cbe13def", HostSide.SEVEN140 to "55771acfd68981c3", HostSide.BETA62413 to "55771acfd68981c3"),
        "host.updateModel" to mapOf(HostSide.LEGACY to "c752a07058a83113", HostSide.NEW to "785299169c92b449", HostSide.SEVEN120 to "d6171152a5b69cc4", HostSide.SEVEN130 to "8312f580ebf56e01", HostSide.SEVEN140 to "d1c7719de5d6b5a7", HostSide.BETA62413 to "fecb89e091ac754c"),
        "host.parentmode" to mapOf(HostSide.LEGACY to "58793a7f5f100a81", HostSide.NEW to "58793a7f5f100a81", HostSide.SEVEN120 to "58793a7f5f100a81", HostSide.SEVEN130 to "58793a7f5f100a81", HostSide.SEVEN140 to "7ca2efe316c17439", HostSide.BETA62413 to "7ca2efe316c17439"),
        "host.pagehelper" to mapOf(HostSide.LEGACY to "6d3e8a1bac36633d", HostSide.NEW to "bcab8a582d502647", HostSide.SEVEN120 to "50a12c6b959c0091", HostSide.SEVEN130 to "aa2b331aecec8ce8", HostSide.SEVEN140 to "73a0b886b1046b22", HostSide.BETA62413 to "8aeda20e42643500"),
        "host.pagehelper.cb" to mapOf(HostSide.LEGACY to "398934ab29ef5fa1", HostSide.NEW to "398934ab29ef5fa1", HostSide.SEVEN120 to "398934ab29ef5fa1", HostSide.SEVEN130 to "398934ab29ef5fa1", HostSide.SEVEN140 to "398934ab29ef5fa1", HostSide.BETA62413 to "398934ab29ef5fa1"),
        "host.bodyClass" to mapOf(HostSide.LEGACY to "8025fda9a01b4dee", HostSide.NEW to "8025fda9a01b4dee", HostSide.SEVEN120 to "8025fda9a01b4dee", HostSide.SEVEN130 to "8025fda9a01b4dee", HostSide.SEVEN140 to "8025fda9a01b4dee", HostSide.BETA62413 to "8025fda9a01b4dee"),
        "host.antidetect" to mapOf(HostSide.LEGACY to "46681d133523fc1a", HostSide.NEW to "46681d133523fc1a", HostSide.SEVEN120 to "46681d133523fc1a", HostSide.SEVEN130 to "46681d133523fc1a", HostSide.SEVEN140 to "46681d133523fc1a", HostSide.BETA62413 to "46681d133523fc1a"),
        "host.vipGate" to mapOf(HostSide.LEGACY to "5a14d02e2bd8f554", HostSide.NEW to "5a14d02e2bd8f554", HostSide.SEVEN120 to "5a14d02e2bd8f554", HostSide.SEVEN130 to "5a14d02e2bd8f554", HostSide.SEVEN140 to "5a14d02e2bd8f554", HostSide.BETA62413 to "5a14d02e2bd8f554"),
        "host.scanPage" to mapOf(HostSide.LEGACY to "3dcc01a2fbe40491", HostSide.NEW to "1803d7b24bb70c21", HostSide.SEVEN120 to "49e08f290e8d67a2", HostSide.SEVEN130 to "b6ae70cf98454291", HostSide.SEVEN140 to "c54d6b43baa3a96f", HostSide.BETA62413 to "6c9693d5056589c7"),
        "fastad.initArg" to mapOf(HostSide.LEGACY to "35fee387dd37408e", HostSide.NEW to "35fee387dd37408e", HostSide.SEVEN120 to "35fee387dd37408e", HostSide.SEVEN130 to "35fee387dd37408e", HostSide.SEVEN140 to "35fee387dd37408e", HostSide.BETA62413 to "35fee387dd37408e"),
        "ads.mainBanner" to mapOf(HostSide.LEGACY to "9bab122a8c3d64b2", HostSide.NEW to "9bab122a8c3d64b2", HostSide.SEVEN120 to "9bab122a8c3d64b2", HostSide.SEVEN130 to "9bab122a8c3d64b2", HostSide.SEVEN140 to "9bab122a8c3d64b2", HostSide.BETA62413 to "9bab122a8c3d64b2"),
        "ads.feed.container" to mapOf(HostSide.LEGACY to "cc3439bc8a1656c5", HostSide.NEW to "cc3439bc8a1656c5", HostSide.SEVEN120 to "cc3439bc8a1656c5", HostSide.SEVEN130 to "cc3439bc8a1656c5", HostSide.SEVEN140 to "cc3439bc8a1656c5", HostSide.BETA62413 to "cc3439bc8a1656c5"),
        "ads.feed.image" to mapOf(HostSide.LEGACY to "70c43a065712db67", HostSide.NEW to "70c43a065712db67", HostSide.SEVEN120 to "5430e56b38712707", HostSide.SEVEN130 to "5430e56b38712707", HostSide.SEVEN140 to "5430e56b38712707", HostSide.BETA62413 to "5430e56b38712707"),
        "ads.popup.dialog" to mapOf(HostSide.LEGACY to "891dacbd0a59c2ef", HostSide.NEW to "60d467edeecc1557", HostSide.SEVEN120 to "68b5e369c9702e8c", HostSide.SEVEN130 to "873e0e3987ec34f2", HostSide.SEVEN140 to "ac37ad652d7b401a", HostSide.BETA62413 to "2ac6bddb6463654a"),
        "vip.payDialog" to mapOf(HostSide.LEGACY to "5df4cc2ea7bbbdb5", HostSide.NEW to "20041aaf97d8518d", HostSide.SEVEN120 to "0b63d5adc3c68fc4", HostSide.SEVEN130 to "7efed910f5d28b83", HostSide.SEVEN140 to "5003492cdfff4992", HostSide.BETA62413 to "4f4a7c25e7c59dc7"),
        "vip.membershipCard" to mapOf(HostSide.LEGACY to "eb0f33f433f0fb60", HostSide.NEW to "7e412e469a42b4bb", HostSide.SEVEN120 to "443a84b54ae2f36d", HostSide.SEVEN130 to "1795b2d6ded0c2f6", HostSide.SEVEN140 to "771f920bd0d57099", HostSide.BETA62413 to "e7184c9ad6e62ebb"),
        "vip.tabConfig" to mapOf(HostSide.LEGACY to "5ad8eac9ab770289", HostSide.NEW to "5ad8eac9ab770289", HostSide.SEVEN120 to "5ad8eac9ab770289", HostSide.SEVEN130 to "5ad8eac9ab770289", HostSide.SEVEN140 to "5ad8eac9ab770289", HostSide.BETA62413 to "5ad8eac9ab770289"),
        "vip.titleTab" to mapOf(HostSide.LEGACY to "4d8c0a434562d8cb", HostSide.NEW to "ca9cad073bca223e", HostSide.SEVEN120 to "5b9c1d98987ac20c", HostSide.SEVEN130 to "c08a1166d5fbf140", HostSide.SEVEN140 to "89f59bcbb27a2738", HostSide.BETA62413 to "70e5fe5278b54915"),
        "vip.statusAction" to mapOf(HostSide.LEGACY to "f7e02789445779d6", HostSide.NEW to "f7e02789445779d6", HostSide.SEVEN120 to "f7e02789445779d6", HostSide.SEVEN130 to "f7e02789445779d6", HostSide.SEVEN140 to "f7e02789445779d6", HostSide.BETA62413 to "f7e02789445779d6"),
        "pay.fetchInfos" to mapOf(HostSide.LEGACY to "c98cff6ed2a38013", HostSide.NEW to "c98cff6ed2a38013", HostSide.SEVEN120 to "c98cff6ed2a38013", HostSide.SEVEN130 to "c98cff6ed2a38013", HostSide.SEVEN140 to "7fdff6ee2ea92988", HostSide.BETA62413 to "7fdff6ee2ea92988"),
        "vip.limitModel" to mapOf(HostSide.LEGACY to "e1798c126d81118c", HostSide.NEW to "e22377cec70d60bf", HostSide.SEVEN120 to "584968965828cff6", HostSide.SEVEN130 to "9afddf592cdb87a8", HostSide.SEVEN140 to "b11be7dd29f16b19", HostSide.BETA62413 to "86fc4e8afb7c0f40"),
        "host.bookPicturePage" to mapOf(HostSide.LEGACY to "ffc79fc212067509", HostSide.NEW to "23c6bc92515bd855", HostSide.SEVEN120 to "a69c7a5e899457ae", HostSide.SEVEN130 to "63e419586cb4d918", HostSide.SEVEN140 to "5bbb03508c0960b2", HostSide.BETA62413 to "e8a7ba98e826b962"),
        "mine.mallBanner" to mapOf(HostSide.LEGACY to "73a73a4068e1743f", HostSide.NEW to "73a73a4068e1743f", HostSide.SEVEN120 to "73a73a4068e1743f", HostSide.SEVEN130 to "73a73a4068e1743f", HostSide.SEVEN140 to "73a73a4068e1743f", HostSide.BETA62413 to "73a73a4068e1743f"),
        "book.hdPrivilege" to mapOf(HostSide.LEGACY to "c53b8ef827a01e6b", HostSide.NEW to "c53b8ef827a01e6b", HostSide.SEVEN120 to "c53b8ef827a01e6b", HostSide.SEVEN130 to "c53b8ef827a01e6b", HostSide.SEVEN140 to "c53b8ef827a01e6b", HostSide.BETA62413 to "c53b8ef827a01e6b"),
        "book.zoomConst" to mapOf(HostSide.LEGACY to "e3b0c44298fc1c14", HostSide.NEW to "e3b0c44298fc1c14", HostSide.SEVEN120 to "e3b0c44298fc1c14", HostSide.SEVEN130 to "e3b0c44298fc1c14", HostSide.SEVEN140 to "e3b0c44298fc1c14", HostSide.BETA62413 to "e3b0c44298fc1c14"),
        "policy.linkSpan" to mapOf(HostSide.LEGACY to "80a2d769f3d347d6", HostSide.NEW to "80a2d769f3d347d6", HostSide.SEVEN120 to "80a2d769f3d347d6", HostSide.SEVEN130 to "80a2d769f3d347d6", HostSide.SEVEN140 to "80a2d769f3d347d6", HostSide.BETA62413 to "80a2d769f3d347d6"),
        "policy.summary" to mapOf(HostSide.LEGACY to "53634e5bee0937af", HostSide.NEW to "c5e738202f619fc0", HostSide.SEVEN120 to "cbd12792330371bd", HostSide.SEVEN130 to "85e80879f871db01", HostSide.SEVEN140 to "60e04ab5a87ad3e9", HostSide.BETA62413 to "2841c4f2d3d94b46"),
        "hybrid.cachePage" to mapOf(HostSide.LEGACY to "923bef20550b47c8", HostSide.NEW to "048665ecb02378bc", HostSide.SEVEN120 to "f5c4b2576606ade6", HostSide.SEVEN130 to "b53af4621a0b6361", HostSide.SEVEN140 to "1211e3dd38fd8b64", HostSide.BETA62413 to "5a1ab0f915155c44"),
        "mine.mallBannerVh" to mapOf(HostSide.LEGACY to "f05b7fce6a7f7853", HostSide.NEW to "f05b7fce6a7f7853", HostSide.SEVEN120 to "f05b7fce6a7f7853", HostSide.SEVEN130 to "f05b7fce6a7f7853", HostSide.SEVEN140 to "f05b7fce6a7f7853", HostSide.BETA62413 to "f05b7fce6a7f7853"),
        "book.touchImage" to mapOf(HostSide.LEGACY to "5923ead5f1425c8d", HostSide.NEW to "5923ead5f1425c8d", HostSide.SEVEN120 to "e1726f6f2974bda9", HostSide.SEVEN130 to "e1726f6f2974bda9", HostSide.SEVEN140 to "e1726f6f2974bda9", HostSide.BETA62413 to "e1726f6f2974bda9"),
        "ads.floatWindow" to mapOf(HostSide.LEGACY to "c6ef3e906870d953", HostSide.NEW to "c6ef3e906870d953", HostSide.SEVEN120 to "c6ef3e906870d953", HostSide.SEVEN130 to "c6ef3e906870d953", HostSide.SEVEN140 to "c6ef3e906870d953", HostSide.BETA62413 to "c6ef3e906870d953"),
        "mine.aiFragment" to mapOf(HostSide.LEGACY to "0458083fb856ad1d", HostSide.NEW to "0458083fb856ad1d", HostSide.SEVEN120 to "0458083fb856ad1d", HostSide.SEVEN130 to "0458083fb856ad1d", HostSide.SEVEN140 to "0458083fb856ad1d", HostSide.BETA62413 to "0458083fb856ad1d"),
        "book.answerAdapter" to mapOf(HostSide.LEGACY to "c8fbf91e810ccd61", HostSide.NEW to "c8fbf91e810ccd61", HostSide.SEVEN120 to "cb52a48f085cf937", HostSide.SEVEN130 to "cb52a48f085cf937", HostSide.SEVEN140 to "cb52a48f085cf937", HostSide.BETA62413 to "cb52a48f085cf937"),
        "home.customTextView" to mapOf(HostSide.LEGACY to "2711b19fb9f6575d", HostSide.NEW to "2711b19fb9f6575d", HostSide.SEVEN120 to "2711b19fb9f6575d", HostSide.SEVEN130 to "2711b19fb9f6575d", HostSide.SEVEN140 to "2711b19fb9f6575d", HostSide.BETA62413 to "2711b19fb9f6575d"),
        "vip.questionPrivilege" to mapOf(HostSide.LEGACY to "b15eae30f2ec335b", HostSide.NEW to "b15eae30f2ec335b", HostSide.SEVEN120 to "663d406357d97ee5", HostSide.SEVEN130 to "663d406357d97ee5", HostSide.SEVEN140 to "663d406357d97ee5", HostSide.BETA62413 to "663d406357d97ee5"),
    )

    /**
     * 运行时核对 `cls` 是否真的是 [logicalId] 对应的那个类。
     *
     * 判据与生成器完全一致：`declaredMethods` 的 `(参数)返回` 去重排序后 sha256 前 16 位。
     * 用 JVM 二进制名（`a.b.C$D` → `La/b/C$D;`）而不是 smali 原样，因为反射没有
     * `L...;` 的现成入口；
     * 两者由同一条描述符规则拼装，格式对不上会**一直**判不匹配 —— 所以
     * `HostMapFingerprintTest` 钉住了数组/内部类/基本类型的拼法。
     *
     * 返回 null 表示**没有这条指纹**（表外目标），调用方按老行为继续。
     */
    internal fun verifyFingerprint(logicalId: String, cls: Class<*>): Boolean? {
        // 调用点写的是基线名（`dj.a`），`FINGERPRINTS` 的键是逻辑 id（`host.antidetect`）；
        // `BY_KEY` 三种写法都能查，所以先从任意写法归一到 id。
        val id = BY_KEY[logicalId]?.id ?: logicalId
        val want = FINGERPRINTS[id]?.get(side()) ?: return null
        val cached = fpCache[cls.name]
        if (cached != null) return cached == want
        val selfDesc = "L" + cls.name.replace('.', '/') + ";"
        val sigs = cls.declaredMethods
            .map { m ->
                ("(" + m.parameterTypes.joinToString("") { it.jvmDescriptor } + ")" + m.returnType.jvmDescriptor)
                    .replace(selfDesc, "LCLASS;")
            }
            .toSortedSet()
            .joinToString("\n")
        val got = java.security.MessageDigest.getInstance("SHA-256")
            .digest(sigs.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(16)
        fpCache[cls.name] = got
        return got == want
    }

    /** 单个进程内每个类的签名指纹只算一次（首次 audit 会把 37 个目标全算一遍）。 */
    private val fpCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    private val Class<*>.jvmDescriptor: String
        get() = when {
            this == Void.TYPE -> "V"
            this == Boolean::class.javaPrimitiveType -> "Z"
            this == Byte::class.javaPrimitiveType -> "B"
            this == Char::class.javaPrimitiveType -> "C"
            this == Short::class.javaPrimitiveType -> "S"
            this == Int::class.javaPrimitiveType -> "I"
            this == Long::class.javaPrimitiveType -> "J"
            this == Float::class.javaPrimitiveType -> "F"
            this == Double::class.javaPrimitiveType -> "D"
            isArray -> "[" + componentType.jvmDescriptor
            else -> "L" + name.replace('.', '/') + ";"
        }

    /**
     * 方法名平移表。键是 `类#基线方法名`（类名用**基线字面量**，与调用点一致）。
     *
     * 7.12.0 只有三类动了方法名，逐条依据见 `MIGRATION-7120.md`：
     *  * `oo.f`（RC4）整类方法平移（`h→g`、`i→h`、`k→j`、`t→q`、`o→m`、`p→n`、`u→r`、`z→v`）；
     *  * `MainBottomPayDialog.P(qj/a)` → `Q(qj/a)`（另一个入口 `Q(FragmentActivity)` 变 `R`）；
     *  * `CommonWebPictureBrowseActivity.o2→K1`、`v2→R1`。
     */
    private val MEMBERS = listOf(
        // `oo.f`（RC4）整类平移。判定方式不是"名字看着像"，而是三路对齐：
        //   ① 描述符逐条相同；② 方法体里的 `RC4Helper` 串与 `invoke-direct Loo/f;->x(` 调用边；
        //   ③ Robust 补丁号在 `.method` 表里的**升序名次**（`PatchProxy` 的 `const/16 v5`
        //      在两棵树里按同一顺序分配，只是起始值不同：7112 `0x526a..`，7120 `0x4c4f..`）。
        //   三条同时成立才写进表；`m(String)String` 在 7120 里**已不存在**（旧版它只是
        //   `p(String,false)` 的公开别名），所以表里没有它 —— 写一条假映射比 MISSING 更糟。
        MemberRename("vm.g#g", "g", "g", "f"),
        MemberRename("vm.g#h", "h", "h", "g"),
        MemberRename("vm.g#i", "i", "i", "h"),
        MemberRename("vm.g#j", "j", "j", "i"),
        MemberRename("vm.g#k", "k", "k", "j"),
        MemberRename("vm.g#l", "l", "l", "k"),
        MemberRename("vm.g#n", "n", "n", "l"),
        MemberRename("vm.g#o", "o", "o", "m"),
        MemberRename("vm.g#p", "p", "p", "n"),
        MemberRename("vm.g#q", "q", "q", "o"),
        MemberRename("vm.g#r", "r", "r", "p"),
        MemberRename("vm.g#t", "t", "t", "q"),
        MemberRename("vm.g#u", "u", "u", "r"),
        MemberRename("vm.g#y", "y", "y", "u"),
        MemberRename("vm.g#z", "z", "z", "v"),
        MemberRename("com.kuaiduizuoye.scan.activity.main.util.MainBottomPayDialog#P", "P", "P", "Q"),
        // 注意顺序：P 的 7120 名就是基线 Q，所以基线 Q 这一行必须排在它**后面**，
        // 让 `类#Q` 这个键最终指向 Q 自己的映射（Q→R）。
        MemberRename("com.kuaiduizuoye.scan.activity.main.util.MainBottomPayDialog#Q", "Q", "Q", "R"),
        MemberRename("com.kuaiduizuoye.scan.activity.common.CommonWebPictureBrowseActivity#o2", "o2", "o2", "K1"),
        MemberRename("com.kuaiduizuoye.scan.activity.common.CommonWebPictureBrowseActivity#v2", "v2", "v2", "R1"),
        MemberRename("com.kuaiduizuoye.scan.activity.common.CommonWebPictureBrowseActivity#q2", "q2", "q2", "M1"),
        // 整本书图片浏览页的 `FLAG_SECURE` 设置点：`i4()V`（1860/1865/1870/1880）→ `E3()V`（1890）。
        MemberRename("com.kuaiduizuoye.scan.activity.scan.activity.BookCompleteDetailsPictureBrowseActivity#i4", "i4", "i4", "E3"),
        // 会员卡 Lottie 的**应用点**：`(View,View,TemplateItems,String,ConfMyCard,LottieAnimationView,i)V`。
        // 1860/1865/1870/1880 叫 `Z0`，1890/1900/1910 叫 `b1`，1920/1925 叫 `e1`（`:516` 同号）。
        MemberRename("com.kuaiduizuoye.scan.activity.mine.fragment.MineAiFragment#Z0", "Z0", "Z0", "b1", null, "e1", "e1"),
        // 7.14.0 / 6.24.13 `ads.slot`（`yf.f` / `tf.f`）新增 2 个 synthetic lambda，方法整体 +2。
        // **顺序不能乱**：`d→f`、`f→h`、`h→j`、`j→l`、`k→m` 彼此重叠，按升序排让每个基线键最终指向自身。
        MemberRename("di.a#d", "d", "d", null, null, "f", "f"),
        MemberRename("di.a#f", "f", "f", null, null, "h", "h"),
        MemberRename("di.a#h", "h", "h", null, null, "j", "j"),
        MemberRename("di.a#j", "j", "j", null, null, "l", "l"),
        MemberRename("di.a#k", "k", "k", null, null, "m", "m"),
        // 7.14.0 / 6.24.13 `host.popwin`（`ck.f` / `xj.f`）：`F`→`J`、`H`→`L`、`L`→`P`（`H` 排在 `L` 前面）。
        MemberRename("hh.y#F", "F", "F", null, null, "J", "J"),
        MemberRename("hh.y#H", "H", "H", null, null, "L", "L"),
        MemberRename("hh.y#L", "L", "L", null, null, "P", "P"),
        // 7.14.0 / 6.24.13 `host.updateModel`（`UpdateChecker`）：`k`→`l`、`w`→`x`。
        MemberRename("um.z2#k", "k", "k", null, null, "l", "l"),
        MemberRename("um.z2#w", "w", "w", null, null, "x", "x"),
        // 7.14.0 / 6.24.13 `host.parentmode`（`im.b` / `dm.b`）：新增 2 个 synthetic lambda 在前，方法整体 +2。
        // 旧 `f()L...ParentCtrlData;` → `h()`；旧 `l(ParentCtrlData,int,Callback)` → `n(...)`（`n`/`r` 同签名，按方法体认）。
        MemberRename("ul.b#f", "f", "f", null, null, "h", "h"),
        MemberRename("ul.b#l", "l", "l", null, null, "n", "n"),
    )

    private val MEMBER_BY_KEY: Map<String, MemberRename> = buildMap {
        for (m in MEMBERS) {
            put(m.id, m)
            val cls = m.id.substringBefore('#')
            put("$cls#${m.baseline}", m)
            put("$cls#${m.v1865}", m)
            m.v7120?.let { put("$cls#$it", m) }
            m.v7130?.let { put("$cls#$it", m) }
            m.v7140?.let { put("$cls#$it", m) }
            m.v62413?.let { put("$cls#$it", m) }
        }
    }

    /**
     * 把调用点写的 `类#方法名` 翻译到当前宿主那一侧。
     *
     * 表外/无平移 ⇒ 原样返回。`cls` 必须是**基线字面量**（与 `candidates` 的入参同一套写法）。
     */
    fun member(cls: String, method: String): String {
        val r = MEMBER_BY_KEY["$cls#$method"] ?: return method
        return when (side()) {
            HostSide.LEGACY -> r.baseline
            HostSide.NEW -> r.v1865
            HostSide.SEVEN120 -> r.v7120 ?: r.baseline
            HostSide.SEVEN130 -> r.v7130 ?: r.v7120 ?: r.baseline
            HostSide.SEVEN140 -> r.v7140 ?: r.v7130 ?: r.v7120 ?: r.baseline
            HostSide.BETA62413 -> r.v62413 ?: r.v7130 ?: r.v7120 ?: r.baseline
        }
    }

    /**
     * 某个逻辑目标的**候选名**，当前宿主的那一侧排第一。
     *
     * 表里没有的名字原样返回一条 —— 于是调用点对**未映射**的类保持旧语义（零风险）。
     * 在 `SEVEN140` / `BETA62413` 上，未验证指纹的条目返回空列表，避免误钩被 R8 复用的短名。
     */
    fun candidates(logicalOrObfuscated: String): List<String> {
        val r = BY_KEY[logicalOrObfuscated] ?: return listOf(logicalOrObfuscated)
        val s = side()
        if (!hasVerifiedMapping(r, s)) return emptyList()
        return when (s) {
            // 基线侧：老行为（基线名 + 新侧兜底）。
            HostSide.LEGACY -> listOf(r.baseline, r.v1865).distinct()
            // 1865/1870/1880：新名 + 基线兜底（与加 1890 之前逐字节相同）。
            HostSide.NEW -> listOf(r.v1865, r.baseline).distinct()
            // 1890：**只用自己的名字**。1890 里 `di.a`/`fh.a`/`aj.a` 等基线短名仍存在，
            // 但指向的是别的类 —— 拿基线名兜底会"钩到错的方法"，比 MISSING 更难发现。
            HostSide.SEVEN120 -> listOf(r.v7120 ?: r.baseline)
            // 1900：同上，且**不拿 1890 名兜底** —— 1900 里 `gg.a`/`tf.c`/`cp.a` 这些 1890 名
            // 仍存在但已是别的类（只剩 2~5 个方法），兜底就是钩错。没填 7130 列的条目
            // （纯搬包那几条）说明 1890 的包路径在 1900 原样保留，可以直接用。
            HostSide.SEVEN130 -> listOf(r.v7130 ?: r.v7120 ?: r.baseline)
            HostSide.SEVEN140 -> listOf(r.v7140 ?: r.v7130 ?: r.v7120 ?: r.baseline)
            HostSide.BETA62413 -> listOf(r.v62413 ?: r.v7130 ?: r.v7120 ?: r.baseline)
        }
    }

    /** 当前宿主应该用的名字（表外的名字原样返回；新侧未验证映射时返回 null）。 */
    fun name(logicalOrObfuscated: String): String = candidates(logicalOrObfuscated).first()

    /**
     * 按候选顺序解析类，全部失败返回 null。
     *
     * 与 [Xp.clazzOrNull] 的区别：这里**不记账**（它可能被探测/诊断调用），
     * 记账只在钩子安装路径上做一次，否则"同一个缺失类"会被记成两条 skipped。
     */
    fun clazzOrNull(logicalOrObfuscated: String, cl: ClassLoader? = Xp.classLoader): Class<*>? {
        for (cand in candidates(logicalOrObfuscated)) {
            try {
                val cls = Helpers.findClass(cand, cl)
                if (verifyFingerprint(logicalOrObfuscated, cls) == false) continue
                return cls
            } catch (_: Throwable) {
                // 试下一个候选
            }
        }
        return null
    }

    /** 一行诊断：把"这一侧用的是哪个名字"写进启动日志，换版排障时不用再猜。 */
    fun describe(): String {
        val s = side()
        val mapped = RENAMES.joinToString(",") {
            val v = if (hasVerifiedMapping(it, s)) nameFor(it, s) else "<unmapped>"
            "${it.id}=$v"
        }
        return "HostMap side=$s table=${GeneratedHostMapHashes.TABLE_SHA256.take(12)} " +
            "host=${HostVersion.versionName}/${HostVersion.versionCode} $mapped"
    }

    /**
     * 进程内核对整张指纹表：`ok` / `mismatch` / `missing` 三档。
     *
     * 这是"指纹表是否真的描述这台设备"的**运行期证据**，也是换版后第一眼要看的一行：
     * 如果 `mismatch>0`，说明 `RENAMES` 的某一侧已经指向了别的类 —— 此时按名字装钩子
     * 会静默改错对象，应该先修表再发版。
     */
    fun auditFingerprints(): String {
        val s = side()
        var ok = 0
        val mismatch = mutableListOf<String>()
        val missing = mutableListOf<String>()
        for (r in RENAMES) {
            val fp = FINGERPRINTS[r.id]?.get(s) ?: continue
            val name = nameFor(r, s)
            val cls = try {
                Helpers.findClass(name, Xp.classLoader)
            } catch (_: Throwable) {
                null
            }
            if (cls == null) {
                missing += "${r.id}($name)"
                continue
            }
            if (verifyFingerprint(r.id, cls) == true) ok++ else mismatch += "${r.id}($name)"
        }
        val tail = buildString {
            if (mismatch.isNotEmpty()) append(" mismatch: ").append(mismatch.joinToString(","))
            if (missing.isNotEmpty()) append(" missing: ").append(missing.joinToString(","))
        }
        return "HostMap fp side=$s ok=$ok mismatch=${mismatch.size} missing=${missing.size}$tail"
    }
}
