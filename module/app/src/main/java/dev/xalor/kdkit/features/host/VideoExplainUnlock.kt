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
 * ### 它不做什么
 *
 * * **不伪造服务端票据**：不碰 `encrypt` / `videoPlayKey` / `token`，也不改订单接口；
 * * 视频仍从宿主原本的 `outterplay.m3u8` 拉流，服务端若对整段流鉴权，仍会失败（如实标注）；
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
    summary = "让原生播放器把非会员视频当作已购：跳过 10% 试看暂停与会员蒙层；不伪造服务端票据",
    category = Category.VIDEO,
    defaultOn = false,
    hot = true,
) {
    private const val MASK = "com.zybang.sdk.player.ui.component.mask.d"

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

        // ② 盖蒙层：直接跳过原实现（void）。
        if (Xp.hook(MASK, "m", gate = g, onBefore = {
                it.result = null
                note("mask m()")
            })
        ) n++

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

        // ④ H5：只针对视频讲解组件/AI 卡的蒙层。页面本身仍然自己拉数据。
        WebInjector.register(g) {
            if (!KdConfig.isOn(g, defaultOn)) return@register ""
            val video = KdConfig.isOn("video_explain_h5", true)
            val ai = KdConfig.isOn("video_explain_ai_entry", false)
            when {
                video && ai -> VIDEO_CSS + AI_CSS
                video -> VIDEO_CSS
                ai -> AI_CSS
                else -> ""
            }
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
}
