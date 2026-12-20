package dev.xalor.kdkit.features.host

import dev.xalor.kdkit.hook.HookParam
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdOption
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.ads.CleanupList
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.features.web.WebInjector
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.Xp

/**
 * 会员推广清理 —— 关掉"劝你开会员"的那一类界面，**不碰会员状态本身**。
 *
 * 与 [VipUnlock] 的分界：`vip_unlock` 改的是"我是不是会员"，本功能改的是"弹不弹推销"。
 *
 * 拦在四个地方（都在真机上验证过）：
 *  1. `MainBottomPayDialog.Q/P` —— 底部会员支付弹窗的两个 public 打开入口；
 *  2. `DialogFragment.show` —— 兜底：任何路径走到 show() 且 this 是它，就不提交事务；
 *  3. `hh.y.F()` —— 服务端弹窗总闸门的 `winVIPBottom` 分支；
 *  4. `MineMembershipCardsView.bindView` —— 「我的」页那张原生 VIP 卡（**原生视图，JS 碰不到**）。
 *
 * 页面内（H5）的"立即开通"入口是**可选**（`rm_vip_promo_h5`，默认关）：它是内容级过滤，
 * 一旦范围算错就会把承载内容的容器一起隐藏 —— 2026-11-14 在拍题答疑页真的出现过整页空白。
 * 现在只允许隐藏"≤14 字、面积 ≤ 视口 20% 的直接可点击元素"，宁可少隐藏也不让页面变空。
 */
object VipPromo : SwitchFeature(
    id = "rm_vip_promo",
    title = "会员推广清理",
    summary = "关掉底部会员支付弹窗、服务端 winVIPBottom 弹窗、「我的」页会员卡与页面内开通入口；不改会员判定",
    category = Category.HOST,
    defaultOn = true,
    hot = true,
) {
    private const val DIALOG = "com.kuaiduizuoye.scan.activity.main.util.MainBottomPayDialog"
    private const val MALL_BANNER_VH =
        "com.kuaiduizuoye.scan.activity.mine.adapter.MineAdapter\$MallBannerViewHolder"
    private const val MINE_AI_FRAGMENT =
        "com.kuaiduizuoye.scan.activity.mine.fragment.MineAiFragment"
    private const val TEMPLATE_ITEMS = "com.kuaiduizuoye.scan.common.net.model.v1.ConfMyCard\$TemplateItems"

    override val options: List<KdOption> = listOf(
        KdOption(
            key = "rm_vip_promo_h5",
            title = "同时隐藏页面内的开通入口",
            summary = "只隐藏文本 ≤14 字、面积 ≤ 视口 20% 的「立即开通 / 限时特惠」按钮；默认关，怕误伤就别开",
            kind = KdOption.Kind.BOOLEAN,
            default = "false",
        ),
    )

    override fun install() {
        val g = id
        var n = 0
        // 每个推广位都先问清单：不在 `promo_clean_list` 里的条目**连钩子都不装**，
        // 这样"清哪些"只有一处定义（`CleanupList`），功能自己的开关只管"这一组是否生效"。
        fun on(key: String): Boolean {
            val allowed = CleanupList.allows(key)
            if (!allowed) KdLog.i("VipPromo: $key not in promo_clean_list, skipped")
            return allowed
        }

        // 1) 底部会员支付弹窗：两个 public 入口直接短路。
        //    形参类型走运行时解析：模块不依赖 androidx.fragment（少一个与宿主版本打架的点）。
        if (on("vip.payDialog")) {
            val fragActivity = Xp.clazzOrNull("androidx.fragment.app.FragmentActivity")
            if (fragActivity != null && Xp.hook(DIALOG, "Q", fragActivity, gate = g, onBefore = {
                    if (Xp.returnsVoid(it)) it.result = null
                })) n++

            Xp.clazzOrNull("fh.a")?.let { arg ->
                if (Xp.hook(DIALOG, "P", arg, gate = g, onBefore = {
                        if (Xp.returnsVoid(it)) it.result = null
                    })) n++
            }
        }

        // 2) 兜底：任何路径走到 DialogFragment.show() 时，只要 this 是它，就不 show。
        val showBlocked: (HookParam) -> Unit = { p ->
            val name = p.thisObject?.javaClass?.name ?: ""
            if (name == DIALOG) {
                p.result = 0          // show() 返回 int（transaction id），0 = 没提交
                KdLog.i("VipPromo: blocked MainBottomPayDialog.show")
                Capture.mark("PROMO blocked dialog show")
            }
        }
        val fragManager = Xp.clazzOrNull("androidx.fragment.app.FragmentManager")
        val fragTxn = Xp.clazzOrNull("androidx.fragment.app.FragmentTransaction")
        if (fragManager != null && Xp.hook("androidx.fragment.app.DialogFragment", "show",
                fragManager, String::class.java, gate = g, onBefore = showBlocked)) n++
        if (fragTxn != null && Xp.hook("androidx.fragment.app.DialogFragment", "show",
                fragTxn, String::class.java, gate = g, onBefore = showBlocked)) n++

        // 3) 服务端弹窗的 winVIPBottom 分支。
        if (Xp.hook("hh.y", "F", gate = g, onBefore = {
                if (Xp.returnsVoid(it)) {
                    it.result = null
                    KdLog.i("VipPromo: blocked winVIPBottom")
                    Capture.mark("PROMO blocked winVIPBottom")
                }
            })) n++

        // 4) 「我的」页的会员推广卡（原生 FrameLayout 视图）。
        val cardModel = Xp.clazzOrNull("com.kuaiduizuoye.scan.common.net.model.v1.ConfMyCard")
        if (cardModel != null && on("vip.membershipCard") && Xp.hook(
                "com.kuaiduizuoye.scan.activity.mine.widget.MineMembershipCardsView",
                "bindView", cardModel, Boolean::class.javaPrimitiveType,
                gate = g, onAfter = { p ->
                    (p.thisObject as? android.view.View)?.let { v ->
                        v.visibility = android.view.View.GONE
                        KdLog.i("VipPromo: hid MineMembershipCardsView")
                        Capture.mark("PROMO hid membership card view")
                    }
                },
            )
        ) n++

        // 5) 页面内的开通入口（H5）。
        //
        // 拆成两段，开关粒度不同：
        //  * [HIDE_PROMO_CONTAINER_JS] 跟着主开关 `rm_vip_promo`（默认开）——
        //    它只认「推广容器」：带 spark/guide/banner/vip/promo 类名、文案命中
        //    解锁/换装/开通会员…、且面积 ≤ 视口 30% 的块。2026-12-06 真机（7.12.0/1890）
        //    首页那张「快来解锁小火花换装玩法吧～ 去解锁」是 H5 自己插进来的
        //    `div.ng-container--spark`（CDP 实测），原先只扫 `<button>/<a>` 的规则碰不到它。
        //  * [HIDE_PROMO_JS] 仍是可选（`rm_vip_promo_h5`，默认关）—— 那是按按钮文案
        //    隐藏，范围一算错就会把承载内容的容器一起藏掉（2026-11-14 拍题答疑页整页空白）。
        // 视频页左下角那条「开通VIP畅享千万视频」跟随**主开关**（`rm_vip_promo`）。
        // 它挂在播放器自己的 WebView 里，和结果页是两个页面，所以要单独注册一条；
        // 但开关跟主开关同进同退，不要求用户再额外打开 `rm_vip_promo_h5`。
        WebInjector.register("rm_vip_promo") {
            if (KdConfig.isOn("rm_vip_promo", defaultOn)) HIDE_PROMO_CONTAINER_JS else ""
        }
        WebInjector.register("rm_vip_promo_h5") {
            val main = KdConfig.isOn("rm_vip_promo", defaultOn)
            when {
                !main -> ""
                KdConfig.isOn("rm_vip_promo_h5", false) -> HIDE_PROMO_CONTAINER_JS + "\n;\n" + HIDE_PROMO_JS
                else -> HIDE_PROMO_CONTAINER_JS
            }
        }

        // 6) 「我的」页顶部那条商城横幅（暑假作业封面 + 「去解锁」）。
        //
        // 它不是 H5，也不是 `MineMembershipCardsView`，而是 `AdConfig.mineMallBanners`
        // 下发的原生 BannerPagerView（渲染器 `MallBannerAdapter`，7.12.0 搬到
        // `mine.pages.mine.adapter`）。钩它的 ViewHolder 构造器把整行 GONE 掉 ——
        // 比钩 adapter 更靠上游：数据照样下发，但一个 View 都不挂到 RecyclerView 上。
        //
        // 2026-12-06 真机（7.12.0/1890）截图：`work/7120_evidence/mine5.png` 里那排
        // 五张暑假作业封面 + 金色「去解锁」就是它；钩上后同一页不再出现（见 REPORT.md）。
        // 类名三侧：1860/7112 `activity.mine.adapter` → 1890 `mine.pages.mine.adapter`
        // （`HostMap` id `mine.mallBannerVh`）。
        // 调用点写基线字面量，类名翻译交给 `Xp`（`HostMap` id `mine.mallBannerVh`）。
        val viewCls = Xp.clazzOrNull("android.view.View")
        if (viewCls != null && on("vip.mallBanner") && Xp.hookCtor(
                MALL_BANNER_VH, viewCls, gate = g, onAfter = { p ->
                    val vh = p.thisObject ?: return@hookCtor
                    runCatching {
                        val itemView = vh.javaClass.getField("itemView").get(vh) as android.view.View
                        itemView.visibility = android.view.View.GONE
                        itemView.layoutParams = itemView.layoutParams.also { it.height = 0 }
                        KdLog.i("VipPromo: hid MineAdapter.MallBannerViewHolder")
                        Capture.mark("PROMO hid mine mall banner")
                    }
                },
            )
        ) n++

        // 7) 「我的」页顶部会员卡（`ConfMyCard`）的 Lottie 卡面动画。
        //
        // 2026-12-06 真机（7.12.0/1890）复查：主人指的"VIP 推广还在"里，其中一条是
        // 「我的」页最近书籍卡片与「我的资料」卡片之间露出的那条**彩色横条**。
        // 用 `dumpsys activity top` 定位后确认它不是 H5、也不是 `MineFloatingItem`：
        // 它是布局 `0x7f0c01e6` 里 `0x7f0909f8` 那个 `SecureLottieAnimationView`，
        // 由 `MineAiFragment` 按服务端 `ConfMyCard.vipCardTemplate`（templateType=G04）
        // 下载 Lottie 并循环播放 —— 也就是会员卡的动态卡面背景。
        //
        // 钩 `b1`（基线 `Z0`）的 before：直接把两个 View 都 GONE、不下载/不播放动画。
        // 注意签名里 `p1`/`p2` 是同一布局里的两个容器，宿主在 `b1` 开头就会
        // `p1.setVisibility(8); p2.setVisibility(0)` —— 这里反过来做，卡面整体不显示。
        val lottie = Xp.clazzOrNull("com.airbnb.lottie.LottieAnimationView")
        val templateItems = Xp.clazzOrNull(TEMPLATE_ITEMS)
        val lottieComposition = Xp.clazzOrNull("com.airbnb.lottie.i")
        if (lottie != null && templateItems != null && lottieComposition != null &&
            on("vip.mineCardLottie") && Xp.hook(
                MINE_AI_FRAGMENT, "Z0", viewCls, viewCls, templateItems, String::class.java,
                cardModel, lottie, lottieComposition,
                gate = g, onBefore = { p ->
                    (p.args.getOrNull(0) as? android.view.View)?.visibility = android.view.View.GONE
                    (p.args.getOrNull(1) as? android.view.View)?.visibility = android.view.View.GONE
                    (p.args.getOrNull(5) as? android.view.View)?.visibility = android.view.View.GONE
                    if (Xp.returnsVoid(p)) p.result = null
                    KdLog.i("VipPromo: skipped mine vip card lottie")
                    Capture.mark("PROMO skipped mine vip card lottie")
                },
            )
        ) n++

        // 8) 视频播放页的「开通VIP，百万视频免费看」特权弹窗（`VipPrivilege`）。
        //
        // 2026-12-07 真机（7.12.0/1890，`VideoPlayerActivity`）截图
        // `work/7120_evidence/dark/08_video_promo.png` 里，视频下方那条
        // 「立即开通」就是它：布局 `0x7f0c00c9`（`VipPrivilege.initDialog` 里 inflate），
        // 入口是 H5 bridge action `VipQuestionPrivilegeAction.onAction`。
        // 钩 `initDialog(Activity,String×5)` 直接不建 Dialog —— 比隐藏视图更干净，
        // 也不会留下一个能点的透明遮罩。
        val activityCls = Xp.clazzOrNull("android.app.Activity")
        if (activityCls != null && on("vip.videoPrivilege") && Xp.hook(
                "com.kuaiduizuoye.scan.activity.vip.vipquestion.VipPrivilege", "initDialog",
                activityCls, String::class.java, String::class.java, String::class.java,
                String::class.java, String::class.java,
                gate = g, onBefore = { p ->
                    if (Xp.returnsVoid(p)) {
                        p.result = null
                        KdLog.i("VipPromo: blocked VipPrivilege.initDialog")
                        Capture.mark("PROMO blocked video vip privilege dialog")
                    }
                },
            )
        ) n++

        // 9) 播放器蒙层里的 VIP 遮罩（`MaskVipNormalView`，布局 `0x7f0c03fd`）。
        // 它由播放器 SDK 自己 attach 到 controller 上，`hideMask()` 是 SDK 的收起入口；
        // 这里在 `showUpdateUIData()` 之后强制 `hideMask()` + GONE，把整块蒙层拿掉。
        if (on("vip.playerMask") && Xp.hook(
                "com.zybang.sdk.player.ui.component.mask.MaskVipNormalView", "showUpdateUIData",
                gate = g, onAfter = { p ->
                    val v = p.thisObject as? android.view.View ?: return@hook
                    runCatching {
                        v.javaClass.getMethod("hideMask").invoke(v)
                    }.onFailure { runCatching { v.visibility = android.view.View.GONE } }
                    v.visibility = android.view.View.GONE
                    KdLog.i("VipPromo: hid MaskVipNormalView")
                    Capture.mark("PROMO hid player vip mask")
                },
            )
        ) n++

        // 10) 播放器里那条「开通VIP畅享千万视频」（左下角常驻小条）。
        //
        // 它不是布局里写死的：`res/layout` 里只有「开通VIP百万视频免费看」，
        // 而真机截图上显示的是「千万视频」—— 文案由服务端下发后动态 setText 上去。
        // 无障碍树里也拿不到它（`uiautomator dump` 里搜不到），所以只能按**视图树**找：
        // 在播放器 attach 之后遍历一遍，命中文案前缀就 GONE。
        //
        // 挂在 `MaskVipNormalView.showUpdateUIData` 之后做 —— 那个时机蒙层刚建好，
        // 整棵播放器视图树已经在 WindowManager 里了。
        if (Xp.hook(
                "com.zybang.sdk.player.ui.component.mask.MaskVipNormalView", "showUpdateUIData",
                gate = g, onAfter = { p ->
                    val root = (p.thisObject as? android.view.View)?.rootView ?: return@hook
                    runCatching { hideVipTextNodes(root) }
                },
            )
        ) n++

        // 11) 拍题结果页底部的 VIP 卡片（「解析没看懂？VIP答主深度解答」+
        //     「新用户专享特惠，￥1.9开通会员」）。
        //
        // 这两条是服务端下发的原生卡片，类名全混淆、容器是普通 `View`，
        // 唯一稳定的判据是文案。结果页是 `PicManySearchPortraitResultV3Activity`，
        // 内容异步加载，所以在 onCreate 之后隔几档扫 —— 一次扫不到很正常。
        // 结果页的卡片是**懒加载**的：`onCreate` 之后 10 秒再扫也扫不到，
        // 因为那些 `TextView` 要等用户滚到那个位置才创建（实测 10 次 sweep
        // 全部 root=true 但一次都没见到文案）。
        //
        // 所以不靠"定时扫"，改成**在文案写进 TextView 的那一刻**判 —— 钩
        // `TextView.setText(CharSequence)`，命中就直接 GONE。
        // 这是整个 App 最热的方法之一，所以判据要短：先看长度、再看关键词。
        if (Xp.hook(
                "android.widget.TextView", "setText", CharSequence::class.java,
                gate = g, onAfter = { p ->
                    val v = p.thisObject as? android.widget.TextView ?: return@hook
                    val raw = (p.args.getOrNull(0) as? CharSequence)?.toString() ?: return@hook
                    if (raw.length !in 6..60) return@hook
                    val strong = STRONG_PROMO.any { raw.contains(it) }
                    val weak = !strong && WEAK_PROMO.any { raw.contains(it) }
                    if (!strong && !weak) return@hook
                    v.visibility = android.view.View.GONE
                    if (strong) {
                        val parent = v.parent as? android.view.ViewGroup
                        if (parent != null && parent.childCount <= 2) {
                            parent.visibility = android.view.View.GONE
                        }
                    }
                    KdLog.i("VipPromo: hid on setText \"${raw.take(24)}\"")
                    Capture.mark("PROMO hid \"${raw.take(24)}\"")
                },
            )
        ) n++

        // `setText(int)` 与 `setText(CharSequence, BufferType)` 两条重载也要钩 ——
        // 有些卡片走的是资源 ID（`setText(R.string.xxx)`），只钩 CharSequence 会漏。
        if (Xp.hook(
                "android.widget.TextView", "setText", Int::class.javaPrimitiveType,
                gate = g, onAfter = { p ->
                    val v = p.thisObject as? android.widget.TextView ?: return@hook
                    val id = p.args.getOrNull(0) as? Int ?: return@hook
                    val raw = runCatching { v.context.getString(id) }.getOrNull() ?: return@hook
                    hideIfPromo(v, raw)
                },
            )
        ) n++
        if (Xp.hook(
                "android.widget.TextView", "setText",
                CharSequence::class.java, android.widget.TextView.BufferType::class.java,
                gate = g, onAfter = { p ->
                    val v = p.thisObject as? android.widget.TextView ?: return@hook
                    val raw = (p.args.getOrNull(0) as? CharSequence)?.toString() ?: return@hook
                    hideIfPromo(v, raw)
                },
            )
        ) n++

        // 上面三条 `setText` 钩住了"写文案的那一刻"，但真机上卡片**还是会显示** ——
        // 宿主在写完之后又把 `visibility` 设回 VISIBLE（列表复用时很常见）。
        // 所以再钩一层 `setVisibility`：只要这个 View 的文案命中推广判据，
        // 就不允许它变成可见。
        if (Xp.hook(
                "android.view.View", "setVisibility", Int::class.javaPrimitiveType,
                gate = g, onBefore = { p ->
                    val v = p.thisObject as? android.widget.TextView ?: return@hook
                    val want = p.args.getOrNull(0) as? Int ?: return@hook
                    if (want != android.view.View.VISIBLE) return@hook
                    val raw = v.text?.toString()?.replace("\u00a0", " ")?.trim() ?: return@hook
                    if (raw.length !in 6..60) return@hook
                    if (STRONG_PROMO.any { raw.contains(it) } || WEAK_PROMO.any { raw.contains(it) }) {
                        p.args[0] = android.view.View.GONE
                        KdLog.i("VipPromo: blocked setVisibility(VISIBLE) on \"${raw.take(20)}\"")
                    }
                },
            )
        ) n++

        // 兜底：**遍历视图树**。
        //
        // 前面三条 `setText` + 一条 `setVisibility` 都拦不到那两条卡片 ——
        // 它们是 XML inflate 时直接带 `android:text` 的（`res/layout` 里搜不到，
        // 说明布局是服务端下发的模板），既不调 `setText` 也不重新设可见性。
        //
        // 唯一可靠的办法是遍历。之前失败是因为"懒加载"：`onCreate` 后 10 秒
        // 那两条 `TextView` 还没创建。所以改挂**滚动**—— 用户滚到哪就扫到哪。
        //
        // 2026-12-20（免 root 实测，Android 16 / API 36）修正目标：
        // 原来钩 `android.widget.ScrollView.onScrollChanged` 在 API 36 上**必失败** ——
        // 这个方法已从 `ScrollView` 移除（`javap` API 36 的 `android.jar` 里只剩
        // `onOverScrolled`），hook 台账因此常驻一条
        // `failed: rm_vip_promo:android.widget.ScrollView.onScrollChanged`。
        // 而宿主的滚动容器本来就不是 `ScrollView`：7.13.2 带的是
        // `androidx.core.widget.NestedScrollView`（它自己 override 了 `onScrollChanged`，
        // 见 `smali/androidx/core/widget/NestedScrollView.smali:7290`），
        // `RecyclerView` 则不 override 它。
        //
        // 改钩 `android.view.View.onScrollChanged`：这是所有 API 级别都存在的声明处，
        // 且**只被真正 override 它的子类回调**（NestedScrollView / HorizontalScrollView 等），
        // 所以一次覆盖全部滚动容器，不再逐个赌类名。
        // 遍历整棵树有代价（每次滚动最多 2000 个节点），加 120ms 去抖。
        if (Xp.hook(
                "android.view.View", "onScrollChanged",
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                gate = g, onAfter = { p ->
                    val v = p.thisObject as? android.view.View ?: return@hook
                    if (!dev.xalor.kdkit.util.RateLimit.every("vip_promo.scroll", 120)) return@hook
                    runCatching { hideVipTextNodes(v.rootView) }
                },
            )
        ) n++
        // RecyclerView 的滚动走 `onScrolled`（它不继承 ScrollView）。
        if (Xp.hook(
                "androidx.recyclerview.widget.RecyclerView", "onScrolled",
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                gate = g, onAfter = { p ->
                    val v = p.thisObject as? android.view.View ?: return@hook
                    runCatching { hideVipTextNodes(v.rootView) }
                },
            )
        ) n++

        // 兜底：WebView 加载完成时扫一遍整棵树。
        //
        // 「新用户专享特惠，￥1.9开通会员」这条是**原生 TextView**（在 WebView 外面），
        // 但既不走 `setText` 也不重设可见性 —— XML inflate 时带的字面量。
        // 它和结果页的 WebView 同时出现，所以挂在 `onPageFinished` 上时机最准。
        if (Xp.hook(
                "android.webkit.WebViewClient", "onPageFinished",
                android.webkit.WebView::class.java, String::class.java,
                gate = g, onAfter = { p ->
                    val wv = p.args.getOrNull(0) as? android.view.View ?: return@hook
                    val h = android.os.Handler(android.os.Looper.getMainLooper())
                    for (d in longArrayOf(0L, 400L, 1_200L, 3_000L)) {
                        h.postDelayed({
                            runCatching { hideVipTextNodes(wv.rootView) }
                        }, d)
                    }
                },
            )
        ) n++

        KdLog.i("VipPromo installed ($n hooks + h5 provider)")
    }

    /**
     * 隐藏 H5 里的**推广容器**（跟着主开关走，默认开）。
     *
     * 判据刻意写得"窄而准"，因为这一段默认生效：
     *  1. 类名必须带 `spark|guide|banner|vip|promo|advert|unlock` 之一
     *     （宿主自己的引导卡是 `ng-guideBox` / `ng-container--spark`）；
     *  2. 文案必须命中推广词（解锁 / 换装 / 开通会员 / 限时特惠 …）；
     *  3. 高度 ≤ 视口 30%、面积 ≤ 视口 25% —— 整页/半屏的容器一律不动；
     *  4. 命中的是**最外层**那个容器，隐藏它一次即可，不再往上找祖先。
     *
     * 2026-12-06 真机验证：注入前首页有 `.ng-guideBox`（「快来解锁小火花换装玩法吧～」+
     * 「去解锁」），注入后 `getComputedStyle(.ng-guideBox).display == "none"`，截图无该卡片。
     */
    private const val HIDE_PROMO_CONTAINER_JS = """
(function(){
  if (window.__kdkit_vip_container) return; window.__kdkit_vip_container = 1;
  // 强类名：宿主自己的推广/解锁容器（`ng-container--spark`、`*promo*`、`*vip*` …）。
  // 这类元素在首屏常常**还没布局**（getBoundingClientRect().height == 0），
  // 所以强类名**不看高度**——它本来就不可见，提前 display:none 没有副作用，
  // 反而能挡住它布局完成后的那一次闪现。
  var STRONG = /(spark|promo|advert|unlock|vipcard|vipbanner)/i;
  // 弱类名：`guide` / `banner` 这类太通用，必须量到真实尺寸并卡面积。
  var WEAK = /(guide|banner|vip)/i;
  // 2026-12-20 补：视频播放页左下角那条「开通VIP畅享千万视频」。
  // 它是 H5 画的（uiautomator 里在 WebView 下），文案走的是"畅享 N 万视频"这套说法，
  // 老正则只认"开通会员/立即开通"，所以一直没被扫到。
  // 2026-12-20 补：拍题结果页底部那两条
  //   「解析没看懂？VIP答主深度解答」/「新用户专享特惠，￥1.9开通会员」
  // 它们也是 H5 画的（`uiautomator` 里整个结果页是一个 WebView，
  // 所以原生 `setText`/`setVisibility`/视图树遍历全抓不到）。
  var RE = /(解锁|换装|开通会员|会员专享|限时特惠|限时优惠|首月|续费|升级会员|立即开通|畅享.*视频|千万视频|万视频免费看|开通VIP|答主|深度解答|新用户专享)/;
  function sweep(){
    var vh = window.innerHeight, vw = window.innerWidth, hits = 0;
    var nodes = document.querySelectorAll('[class]');
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (el.__kdkit_promo_container) continue;
      var cls = el.className;
      if (typeof cls !== 'string' || cls.length === 0) continue;
      var strong = STRONG.test(cls);
      if (!strong && !WEAK.test(cls)) continue;
      var t = (el.innerText || '').trim();
      if (t.length === 0 || t.length > 40 || !RE.test(t)) continue;
      var r = el.getBoundingClientRect();
      if (strong) {
        // 强类名只排除"整页/半屏"这种明显是内容容器的情况。
        if (r.height > vh * 0.6) continue;
      } else {
        if (r.height <= 0) continue;
        if (r.height > vh * 0.30 || r.width * r.height > vw * vh * 0.25) continue;
      }
      el.style.setProperty('display', 'none', 'important');
      el.__kdkit_promo_container = 1;
      hits++;
    }
    return hits;
  }
  sweep();
  // 首屏：Vue 常常先挂空容器再填内容，高度从 0 变成 200+ 不伴随 childList 变更，
  // 只靠 MutationObserver 会漏。这里在前 12 秒里每 400ms 扫一次。
  var n = 0;
  var timer = setInterval(function(){
    sweep();
    if (++n >= 30) clearInterval(timer);
  }, 400);
  try {
    new MutationObserver(function(){
      clearTimeout(window.__kdkit_vipc_t);
      window.__kdkit_vipc_t = setTimeout(sweep, 300);
    }).observe(document.documentElement, {childList: true, subtree: true});
  } catch (e) {}
})();
"""

    /**
     * 短文案 + 推广词 ⇒ 隐藏**直接可点击**的那一个元素（可选，`rm_vip_promo_h5`）。
     *
     * 2026-11-14 修：旧实现向上找 3 层"可点击祖先"，在拍题答疑页把承载内容的整块容器
     * 一起隐藏 —— 用户看到整页空白。现在只允许隐藏：
     *  * 文本 ≤ 14 字的 BUTTON / A / role=button；
     *  * 面积不超过视口 20%；
     *  * 不是 body / #app / 固定的整条底栏。
     */
    private const val HIDE_PROMO_JS = """
(function(){
  if (window.__kdkit_vip_promo) return; window.__kdkit_vip_promo = 1;
  var RE = /(立即开通|开通会员|会员专享|限时特惠|限时优惠|首月|续费|升级会员)/;
  function sweep(){
    var vh = window.innerHeight, vArea = window.innerWidth * vh;
    var nodes = document.querySelectorAll('button,a,[role="button"]');
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (el.__kdkit_promo_hidden) continue;
      var t = (el.innerText || '').trim();
      if (t.length === 0 || t.length > 14) continue;
      if (!RE.test(t)) continue;
      var r = el.getBoundingClientRect();
      if (r.width * r.height > vArea * 0.20) continue;
      if (el.id === 'app' || el.tagName === 'BODY') continue;
      var cs = getComputedStyle(el);
      if (cs.position === 'fixed' && r.height > vh * 0.4) continue;
      el.style.setProperty('display', 'none', 'important');
      el.__kdkit_promo_hidden = 1;
    }
  }
  sweep();
  try {
    new MutationObserver(function(){
      clearTimeout(window.__kdkit_vip_t);
      window.__kdkit_vip_t = setTimeout(sweep, 500);
    }).observe(document.documentElement, {childList: true, subtree: true});
  } catch (e) {}
})();
"""

    /**
     * 把视图树里「开通VIP…视频」这类文案所在的 TextView 及其可直接隐藏的容器 GONE 掉。
     *
     * 判据：
     *  * 文本以 `开通VIP` 开头，且含 `视频`（避开书籍页的「无限畅享百万图书」）；
     *  * 只 GONE 文本本身和它的**直接父容器**（如果父容器只有这一个子节点），
     *    避免把整个播放器蒙层一起藏了。
     */
    /**
     * 按**文案**隐藏 VIP 推广节点。
     *
     * 为什么按文案而不是按类名：这些卡片是服务端下发的，宿主用普通 `View` +
     * `TextView` 拼出来，类名全是混淆后的短名或干脆没有（`uiautomator dump` 里
     * 只能看到 `View` / `TextView`）。文案反而是稳定的。
     *
     * 判据分两类：
     *  * **强匹配**：整条文案就是一句推广（「解析没看懂？VIP答主深度解答」）——
     *    命中就把自己和父容器一起 GONE。
     *  * **弱匹配**：文案里含推广话术但不全是（「新用户专享特惠，￥1.9开通会员」）——
     *    只 GONE 自己，避免误伤整块内容。
     */
    /** 文案命中推广判据就 GONE（`setText` 三条重载共用）。 */
    private fun hideIfPromo(v: android.widget.TextView, raw0: String) {
        val raw = raw0.replace("\u00a0", " ").trim()
        if (raw.length !in 6..60) return
        val strong = STRONG_PROMO.any { raw.contains(it) }
        val weak = !strong && WEAK_PROMO.any { raw.contains(it) }
        if (!strong && !weak) return
        v.visibility = android.view.View.GONE
        if (strong) {
            val parent = v.parent as? android.view.ViewGroup
            if (parent != null && parent.childCount <= 2) {
                parent.visibility = android.view.View.GONE
            }
        }
        KdLog.i("VipPromo: hid on setText \"${raw.take(24)}\"")
        Capture.mark("PROMO hid \"${raw.take(24)}\"")
    }

    private fun hideVipTextNodes(root: android.view.View) {
        val stack = ArrayDeque<android.view.View>()
        stack.add(root)
        var guard = 0
        while (stack.isNotEmpty() && guard++ < 2000) {
            val v = stack.removeLast()
            if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) stack.add(v.getChildAt(i))
            }
            if (v !is android.widget.TextView) continue
            if (v.visibility != android.view.View.VISIBLE) continue
            val raw = v.text?.toString()?.replace("\u00a0", " ")?.trim() ?: continue
            if (raw.isEmpty() || raw.length > 60) continue

            val strong = STRONG_PROMO.any { raw.contains(it) }
            val weak = !strong && WEAK_PROMO.any { raw.contains(it) }
            if (raw.contains("答主") || raw.contains("新用户专享")) {
                KdLog.i("VipPromo: seen \"${raw.take(24)}\" strong=$strong weak=$weak")
            }
            if (!strong && !weak) continue

            v.visibility = android.view.View.GONE
            // 强匹配：如果父容器只有这一个可见子节点，说明整块就是这张卡片，一起收掉。
            if (strong) {
                val parent = v.parent as? android.view.ViewGroup
                if (parent != null && parent.childCount <= 2) {
                    parent.visibility = android.view.View.GONE
                }
            }
            KdLog.i("VipPromo: hid promo \"${raw.take(24)}\"")
            Capture.mark("PROMO hid \"${raw.take(24)}\"")
        }
    }

    /**
     * 强匹配：整条就是推广语。命中连同父容器一起收。
     *
     * 2026-12-20 主人截图指出这两条：
     *  * 「解析没看懂？VIP答主深度解答」—— 拍题结果页底部卡片
     *  * 「开通VIP畅享千万视频」—— 播放器左下角（更早一轮加的）
     */
    private val STRONG_PROMO = listOf(
        "解析没看懂",
        "VIP答主",
        "答主深度解答",
        "开通VIP畅享",
        "畅享千万视频",
        "万视频免费看",
        "百万视频免费看",
        "无限畅享百万图书",
    )

    /** 弱匹配：推广话术混在句子里。只 GONE 文本自己。 */
    private val WEAK_PROMO = listOf(
        "新用户专享",
        "开通会员",
        "会员专享",
        "限时特惠",
        "限时优惠",
        "首月",
        "续费",
        "升级会员",
        "立即开通",
        "免费看解题视频",
    )
}
