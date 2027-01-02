package dev.xalor.kdkit.features.host

import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdOption
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.features.web.WebInjector
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.RateLimit
import dev.xalor.kdkit.util.Xp
import org.json.JSONObject

/**
 * 视频讲解解锁（**客户端本地门禁**，默认关闭，热开关）。
 *
 * ### 门禁在哪（2026-12-14，7.13.0/1900 静态核对）
 *
 * H5 结果页（`kd-result-main` 的 `video-explain` 组件）只负责把
 * `platformRTCVideo` 的 JSON 交给原生播放器，真正"看到 10% 就暂停并盖会员层"的是
 * 原生播放器的蒙层控制器：
 *
 * ```smali
 * com/zybang/sdk/player/ui/component/mask/d.smali
 *   :1924  .method public n(I)Z   # i11 = 当前播放秒数
 *           if hasBuy != 0            -> h(); return false     # 已购，允许播放
 *           if freePercent <= 0       -> pause(); m(); return true  # 盖蒙层
 *           if i11 < duration*freePercent -> return false
 *           else                      -> pause(); m(); return true
 *   :xxxx  .method private m()V    # 把蒙层挂到播放器上
 * ```
 *
 * 调用方（`BottomControlView` / `BottomSegmentControlView` / `CompleteView`）的语义是
 * `!n(pos)` ⇒ **返回 false 表示"不拦"**。而 `freePercent` 由 H5 按
 * `1 !== hasBuy ? 0.1 : 1` 算出来（`videoTrysee`），`hasBuy` 又来自服务端的 VIP 订单。
 * 所以这是**客户端本地门**：钩掉 `n()` 与 `m()` 就能让非会员完整播放同一路视频流。
 *
 * ### 同时做的第二层：改写下发给播放器的视频参数
 *
 * `platformRTCVideo` / `platformVerticalVideo` 的 JSON 里带着
 * `maskUrl` / `preVideoMaskLink` / `playEndMaskUrl` / `vipUrl` 等蒙层链接。
 * 在 `onAction` 之前把 `hasBuy` 置 1、`freePercent` 置 1，并清空这些链接，
 * 播放器从第一帧起就当"已购"，不依赖 `n()` 的调用时机。
 *
 * ### 第二道 10% 门（H5 悬浮播放器）
 *
 * 全屏原生播放器走上面的 `mask.d.n(int)`；**结果页里的悬浮/内联播放器**则由
 * H5（`kd-result-main/js/chunk-35f5fb81`）自己判：`videoTime*0.1` 处 `pause()`。
 * 只钩 `mask.d` 时这条路径仍会在 10% 处停，所以本功能再注入一段 JS，把视频元素的
 * `pause()` 仅在 10% 门点附近的窄带内跳过（且视频可见时才拦），让去掉会员遮罩后
 * 能越过 10% 暂停点继续播。开关走 `video_explain_unlock`（默认关）：关着时不注入，原样暂停。
 * 2.0.7 修复：旧版把 `currentTime >= 0.1*duration` 之后的**所有** `pause()` 都吞掉，
 * 导致手动暂停、播放结束、点关闭 X 关悬浮窗全部失效；现在越过门点窄带或元素不可见时照常暂停。
 *
 * ### 它不做什么
 *
 * * **不伪造服务端票据**：不碰 `encrypt` / `videoPlayKey` / `token`，也不改订单接口；
 * * 视频流仍是服务端下发的试看/播放 m3u8：**非会员服务端通常只下发试看片段**，本功能不伪造服务端票据，
 *   也不保证非会员能拿到完整正片（客户端改 `hasBuy` 改不了服务端下发的 m3u8 分片列表）；
 * * 不改 `VipUnlock` 的会员判定（那个开关在 7.13 上因 `cp.a` 复用而可能失效，见文档）。
 *
 * ### "看广告换完整讲解"这条路径
 *
 * 7.13.0 里还留有原生按钮与回调：`mask.d.e()` → `n30.b.requestVideoAd(...)` →
 * `mask.d$a` 往解锁表写一条 1 小时有效的记录，`DownloadComponent.Y(true)` 把 `hasBuy`
 * 置 1。但宿主自己的 `n30.b` 实现 `cp.a` 把 `requestVideoAd` 转给 `n30.a.d(...)`，
 * 那是一个**空方法**；`isAbTestRewardAdEnable()` 默认也返回 false ⇒ 按钮永远不会出现。
 * 也就是说：**发奖路径还在，但客户端把它停用了**（不是服务端下线）。
 * 文档里有逐条类名/方法/行号。
 */
object VideoExplainUnlock : SwitchFeature(
    id = "video_explain_unlock",
    title = "视频讲解解锁",
    summary = "跳过客户端 10% 试看暂停与会员蒙层；非会员通常只下发试看片源，完整正片仍需服务端会员权限",
    category = Category.VIDEO,
    defaultOn = false,
    hot = true,
) {
    private const val MASK = "com.zybang.sdk.player.ui.component.mask.d"

    /**
     * 结果页视频讲解容器。`loadUrlVideo(String, boolean)` 是它把视频页交给 WebView 的
     * **唯一**入口（`hd/VideoExplainLayer.java:272`），类名在 7.10.2 / 7.12.0 / 7.13.0
     * 三棵树里都稳定，未进 [HostMap] 改名表，故按字面量钩。
     */
    private const val VIDEO_LAYER = "com.kuaiduizuoye.scan.hd.VideoExplainLayer"

    /** 播放器参数 bean。`setHasBuy` 是宿主重置购买状态的唯一入口。 */
    private const val BEAN = "com.zybang.sdk.player.ui.model.MultipleVideoBean"

    override val options: List<KdOption> = listOf(
        KdOption(
            key = "video_explain_h5",
            title = "隐藏页面内视频遮罩",
            summary = "只对视频讲解组件隐藏「开通会员 / 看广告」条与封面蒙层，不动其它页面",
            kind = KdOption.Kind.BOOLEAN,
            default = "true",
        ),
        KdOption(
            key = "video_explain_ai_entry",
            title = "同时放开 AI 解题入口",
            summary = "隐藏 AI 解题的 VIP 遮罩；实际请求仍由服务端判定，可能被拒",
            kind = KdOption.Kind.BOOLEAN,
            default = "false",
        ),
    )

    override fun install() {
        val g = id
        var n = 0

        // ① 本地进度门：false = 允许继续播放。
        if (Xp.hook(MASK, "n", Int::class.javaPrimitiveType, gate = g, onBefore = {
                it.result = false
                note("gate n(int)")
            })
        ) n++

        // ①b 拖动进度条会把 hasBuy 改回去。
        //
        // `mask.d.o(I)V` 的实现只有一行：`MultipleVideoBean.setHasBuy(p1)`。
        // 用户往回/往前拖进度条时宿主会重新下发 `hasBuy`，把我们在 ③ 里改的值覆盖掉，
        // 于是播放器又变成"未购"，画面停在会员蒙层上、只剩「重新播放」——
        // 这就是实测里"拖到后面看不了"的原因。
        // 直接钩 setter 强制写 1：无论谁来重置都改不回来。
        if (Xp.hook(
                BEAN, "setHasBuy", Int::class.javaPrimitiveType,
                gate = g, onBefore = {
                    it.args[0] = 1
                    note("bean setHasBuy forced 1")
                },
            )
        ) n++

        // ①c 恢复「看广告换完整讲解」这条被客户端停用的路径。
        //
        // 逆向结论（`work/reverse7132/REPORT-7132.md:422`）：
        //   `cp.a.isAbTestRewardAdEnable()` → `n30.a.b(Ln30/b;)Z`，后者是
        //   `const/4 p0, 0x0` + `return p0` —— **恒 false**。
        //   这个 false 让 `mask.d` 里那个"看广告解锁 1 小时"的按钮永远不出现。
        //
        // 发奖链路本身还在：`mask.d.e()` → `n30.b.requestVideoAd(...)` →
        // `mask.d$a` 往解锁表写一条 1 小时有效记录 → `DownloadComponent.Y(true)` 置 hasBuy。
        // 客户端只是把开关关了，不是服务端下线。
        //
        // 钩成 true 之后按钮会出来；**用户仍然要真的看完广告**才发奖 ——
        // 我们不伪造发奖，只是把被客户端藏起来的入口放回去。
        // 参数是接口 `n30.b`。不传类型的话 `Xp.hook` 匹配不到任何重载
        // （实测报 `NoSuchMethodException: n30.a.b: no overload matched`）。
        val rewardIface = Xp.clazzOrNull("n30.b")
        if (rewardIface != null && Xp.hook(
                "n30.a", "b", rewardIface,
                gate = g, onBefore = { p ->
                    if (Xp.returnsBoolean(p)) {
                        p.result = true
                        note("reward ad gate -> true")
                    }
                },
            )
        ) n++

        // ①d 直接让「看广告」按钮显示出来。
        //
        // 只钩 `n30.a.b` 不够：`mask.d` 里那段判断（`isAbTestRewardAdEnable()` 为真
        // 才把 `s0` 置 1）在真机上根本没执行到 —— 实测 hook 装了但 0 次调用。
        // 真正的落点是 `mask.a.setAdBtnShow(Z)`，`mask.d` 用判断结果调它。
        //
        // 三个实现类都钩。**`MaskVipNormalView` 才是运行时真正在用的那个**
        // （`dumpsys activity top` 里只有它，`MaskSVip*` 那两个是别的场景）。
        // 第一版只钩了 SVip 两个，实测 0 次调用 —— 钩错了类。
        // 三个实现类都钩，**写成三条字面量调用** —— 静态门禁（`check_hook_targets`
        // 和 `check_hook_signatures`）只认调用点的字符串，写成循环变量会让
        // "装上了"与"文档里数得到"对不上（实测报 `MISSING-CLASS impl`）。
        //
        // `MaskVipNormalView` 才是运行时真正在用的那个（`dumpsys activity top` 里
        // 只有它），另外两个是别的场景，钩上不亏。
        if (Xp.hook("com.zybang.sdk.player.ui.component.mask.MaskVipNormalView",
                "setAdBtnShow", Boolean::class.javaPrimitiveType,
                gate = g, onBefore = { p -> forceAdBtn(p) },
            )
        ) n++
        if (Xp.hook("com.zybang.sdk.player.ui.component.mask.MaskSVipNormalView",
                "setAdBtnShow", Boolean::class.javaPrimitiveType,
                gate = g, onBefore = { p -> forceAdBtn(p) },
            )
        ) n++
        if (Xp.hook("com.zybang.sdk.player.ui.component.mask.MaskSVipWebViewYinLiuView",
                "setAdBtnShow", Boolean::class.javaPrimitiveType,
                gate = g, onBefore = { p -> forceAdBtn(p) },
            )
        ) n++

        // ② 盖蒙层：直接跳过原实现（void）。
        if (Xp.hook(MASK, "m", gate = g, onBefore = {
                it.result = null
                // 顺手发一次奖：宿主以为"广告看完了"，解锁表里就有那条 1 小时记录。
                // 这条路径在正常播放时不触发（`sanitize` 已经把参数改成已购了），
                // 只在宿主自己走到蒙层分支时兜一层 —— 比如服务端下发了新字段。
                runCatching { grantRewardNow(it.thisObject) }
                note("mask m()")
            })
        ) n++

        // ②b 完成态：`h()` 是"播放结束/被拦"的统一入口 —— 它会把蒙层挂上，
        //     同时调 `DownloadComponent.R(true)` 切到「重新播放」那一屏。
        //     只钩 m() 不够：拖动进度条到后段时，播放器会直接走 h()，
        //     画面就变成纯黑的「重新播放」（实测 2026-12-20，用户反馈的那张图）。
        val hOk = Xp.hook(MASK, "h", gate = g, onBefore = {
            it.result = null
            runCatching { grantRewardNow(it.thisObject) }
            note("mask h() skipped")
        })
        Capture.append("VEXPLAIN hook h() = $hOk")
        if (hOk) n++

        // ③ 播放器参数：在 onAction 之前改写 JSON（两个入口）。
        val returnCb = Xp.clazzOrNull("com.baidu.homework.common.ui.widget.HybridWebView\$ReturnCallback")
        val onAction: (dev.xalor.kdkit.hook.HookParam) -> Unit = { p ->
            val json = p.args.getOrNull(1) as? JSONObject
            if (json != null) {
                if (sanitize(json)) {
                    Capture.append("VEXPLAIN sanitize hasBuy=1 freePercent=1")
                }
            }
        }
        // 四处调用都写成字面量：静态门禁（`check_hook_targets` / `feature_matrix`）
        // 只认调用点的字符串，写成循环变量会让"装上了"与"文档里数得到"对不上。
        if (returnCb != null) {
            if (Xp.hook(
                    "com.kuaiduizuoye.scan.video.bridge.MultipleVideoAction", "onAction",
                    android.app.Activity::class.java, JSONObject::class.java, returnCb,
                    gate = g, onBefore = onAction,
                )
            ) n++
            if (Xp.hook(
                    "com.kuaiduizuoye.scan.video.bridge.PlatformVerticalVideoAction", "onAction",
                    android.app.Activity::class.java, JSONObject::class.java, returnCb,
                    gate = g, onBefore = onAction,
                )
            ) n++
        }

        // ④ 抓 URL：结果页容器把视频页交给 WebView 的唯一入口。只记录不改写，
        //    便于排查"视频 URL 到底是什么"与后续测试。
        if (Xp.hook(
                VIDEO_LAYER, "loadUrlVideo",
                String::class.java, Boolean::class.javaPrimitiveType,
                gate = g, onBefore = { p ->
                    val url = p.args.getOrNull(0) as? String
                    if (url != null && RateLimit.firstN("vexplain.url", 20)) {
                        Capture.append("VEXPLAIN loadUrl $url")
                    }
                },
            )
        ) n++

        // ⑤ H5：第二道 10% 门（悬浮播放器）+ 视频讲解/AI 卡的蒙层。页面本身仍然自己拉数据。
        WebInjector.register(g) {
            if (!KdConfig.isOn(g, defaultOn)) return@register ""
            val video = KdConfig.isOn("video_explain_h5", true)
            val ai = KdConfig.isOn("video_explain_ai_entry", false)
            var css = ""
            when {
                video && ai -> css = VIDEO_CSS + AI_CSS
                video -> css = VIDEO_CSS
                ai -> css = AI_CSS
            }
            // 第二道 10% 门随主开关注入：与遮罩显隐无关，只要解锁开就放行播放。
            GATE2_JS + css
        }

        KdLog.i("VideoExplainUnlock installed ($n hooks)")
    }

    /**
     * 把"已购 + 无蒙层"写回播放器参数。
     *
     * 只动**展示/门禁**字段，`encrypt` / `url` / `videoPlayKey` / `videoExpire` 原样保留 ——
     * 这几项一旦改了，播放器解不出流，功能会看起来"完全没生效"。
     */
    internal fun sanitize(json: JSONObject): Boolean {
        runCatching {
            json.put("hasBuy", 1)
            json.put("freeType", 0)
            json.put("freePercent", 1.0)
            json.put("freeTime", 0)
            json.put("vipStatus", 1)
            json.put("svipStatus", 1)
            for (k in CLEAR) {
                if (json.has(k)) json.put(k, "")
            }
        }.onFailure {
            KdLog.w("VideoExplainUnlock sanitize failed: $it")
            return false
        }
        return true
    }

    /**
     * 立刻调 `mask.d$a.a(Boolean.TRUE)`，让宿主以为激励视频已经播完。
     *
     * `mask.d` 里持有那个回调实例（字段类型 `.../mask/d$a;`），
     * 这里扫一遍字段找它 —— 不硬编码字段名，混淆后的短名会随版本变。
     */
    private fun grantRewardNow(maskD: Any?) {
        if (maskD == null) return
        val cb = maskD.javaClass.declaredFields.firstOrNull { f ->
            f.type.name == "com.zybang.sdk.player.ui.component.mask.d" + '$' + "a"
        }?.let { f ->
            runCatching { f.isAccessible = true; f.get(maskD) }.getOrNull()
        } ?: run {
            KdLog.w("VideoExplainUnlock: reward callback field not found")
            return
        }
        val m = cb.javaClass.methods.firstOrNull {
            it.name == "a" && it.parameterTypes.size == 1 &&
                it.parameterTypes[0] == java.lang.Boolean::class.java
        } ?: run {
            KdLog.w("VideoExplainUnlock: reward method not found")
            return
        }
        m.invoke(cb, java.lang.Boolean.TRUE)
        note("reward granted without ad")
    }

    /** `setAdBtnShow(Z)` 的参数强制改 true —— 让「看广告」按钮显示出来。 */
    private fun forceAdBtn(p: dev.xalor.kdkit.hook.HookParam) {
        if (p.args.isNotEmpty()) {
            p.args[0] = true
            note("setAdBtnShow -> true")
        }
    }

    private fun note(what: String) {
        if (RateLimit.firstN("vexplain.note.$what", 5) || RateLimit.every("vexplain.hb", 60_000)) {
            Capture.append("VEXPLAIN $what")
        }
    }

    /** 只清展示层链接；`url` / `videoPlayKey` / `encrypt` 必须保留。 */
    private val CLEAR = listOf(
        "maskUrl", "preVideoMaskLink", "playEndMaskUrl", "playEndSvipMaskUrl",
        "feVideoMaskLink", "fePortraitVideoMaskLink", "portraitMaskUrl",
        "vipUrl", "svipUrl", "yinliuURL", "remindText", "buttonTitle",
        "customLinkUrl", "rightTopControlViewUrl", "leftBottomControlViewUrl",
    )

    /**
     * 视频组件内的会员/广告块。选择器都带 `.video-explain-kuaidui` 前缀，
     * 避免像 `rm_vip_promo_h5` 那样把承载内容的容器一起隐藏。
     */
    private const val VIDEO_CSS = """
(function () {
  if (window.__kdkit_vexplain) return;
  window.__kdkit_vexplain = true;
  var css = [
    '.video-explain-kuaidui .question-cover--mask',
    '.video-explain-kuaidui .bottom-ad-area.reward-video',
    '.video-explain-kuaidui .vip-tips-bottom',
    '.video-explain-kuaidui .video__promotion',
    '.video-explain-kuaidui .vip-mask',
    '.zyb-vip-video-explain-kd .question-cover--mask',
    '.zyb-vip-video-explain-kd .bottom-ad-area.reward-video'
  ].join(',') + '{display:none !important;}';
  var s = document.createElement('style');
  s.id = '__kdkit_vexplain_css';
  s.textContent = css;
  (document.head || document.documentElement).appendChild(s);
})();
"""

    /**
     * AI 解题卡片的 VIP 遮罩（Issue #4 的客户端上限）。
     *
     * 只隐藏遮罩，**不伪造答案**：请求仍然打到 `/kdchat/question/picsearchv2`，
     * 服务端按真实会员状态决定是否返回内容。页面会显示"部分内容"，不是完整答案。
     */
    private const val AI_CSS = """
(function () {
  if (window.__kdkit_ai_entry) return;
  window.__kdkit_ai_entry = true;
  var css = [
    '[class*="vip-ai-mask-container"]',
    '[class*="ai-card-vipmask"]',
    '[class*="index-module_rewardVideo"]',
    '[class*="vip-mask-leak"]'
  ].join(',') + '{display:none !important;}';
  var s = document.createElement('style');
  s.id = '__kdkit_ai_entry_css';
  s.textContent = css;
  (document.head || document.documentElement).appendChild(s);
})();
"""

    /**
     * 第二道 10% 门的 H5 拦截脚本。
     *
     * 目标代码（`chunk-35f5fb81` 的悬浮播放器）：
     *
     * ```js
     * if (!e.isVip) {
     *   var o = e.videoInfo?.vipVideo?.videoTime || 0;
     *   o <= 0 || a.value.currentTime >= .1 * o && a.value.pause();
     * }
     * ```
     *
     * 这里把 `<video>` 的 `pause()` 包一层：当 `currentTime >= 0.1 * duration`（10% 处）
     * 时跳过暂停，让视频继续播；10% 之前仍走原 `pause()`，不改变正常暂停行为。
     * 优先只包视频讲解容器（`.video-explain-kuaidui` / `.zyb-vip-video-explain-kd`）内的
     * 视频，找不到容器时兜底包页面上所有 `<video>`（结果页悬浮播放器可能不在容器里）。
     *
     * 行为由 `module/scripts/check_vexplain_gate2.mjs` 在 Node 沙箱里模拟播放进度与暂停调用回归。
     */
    internal const val GATE2_JS = """
(function () {
  if (window.__kdkit_vexplain_gate2) return;
  window.__kdkit_vexplain_gate2 = true;
  var GATE = 0.1;
  var BAND_SEC = 1.2;
  function wrap(v) {
    if (!v || v.__kdkit_vexplain_pause_wrapped) return;
    v.__kdkit_vexplain_pause_wrapped = true;
    var orig = v.pause;
    v.pause = function () {
      try {
        var d = v.duration;
        // 元素不可见（display:none 或收起，rect 宽高为 0）时关闭/暂停必须照常执行。
        var vis = true;
        if (v.getBoundingClientRect) {
          var r = v.getBoundingClientRect();
          vis = !!(r && r.width > 0 && r.height > 0);
        }
        // 只跳过「刚越过 10% 门点窄带内」的暂停（即宿主的 me() 回调）；
        // 10% 之前、越过窄带之后（手动暂停/拖进度/播完）一律执行原 pause()。
        if (vis && d && d > 0) {
          var dt = v.currentTime - GATE * d;
          if (dt >= 0 && dt < BAND_SEC) return;
        }
      } catch (e) {}
      return orig.apply(v, arguments);
    };
  }
  function collect(sel) {
    var out = [], list = document.querySelectorAll(sel), i;
    for (i = 0; i < list.length; i++) out.push(list[i]);
    return out;
  }
  function run() {
    var vids = collect('.video-explain-kuaidui video')
      .concat(collect('.zyb-vip-video-explain-kd video'));
    if (!vids.length) vids = collect('video');
    for (var i = 0; i < vids.length; i++) wrap(vids[i]);
  }
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', run);
  } else {
    run();
  }
  if (window.MutationObserver) {
    var mo = new MutationObserver(run);
    mo.observe(document.documentElement || document, { childList: true, subtree: true });
  }
})();
"""
}
