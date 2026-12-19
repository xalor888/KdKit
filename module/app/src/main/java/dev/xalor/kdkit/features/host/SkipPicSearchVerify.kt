package dev.xalor.kdkit.features.host

import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.Xp

/**
 * 拍题结果免家长验证（**客户端**，默认关闭，热开关）。
 *
 * ### 门在哪里（7.13.2 / 1910 静态核对）
 *
 * 拍题结果页 `PicManySearchPortraitResultV3Activity` 的底部弹层
 * `PicSearchBottomSheetViewV3` 里有个 `antiCheatingContainer: FrameLayout`。
 * 它先问 `bottomsheet.a$a.b()` 要 `validatedInfo`（服务端响应里的那个 JSON 串）：
 *
 * ```smali
 * PicSearchBottomSheetViewV3.smali:8327-8369
 *   invoke-virtual {v5}, Lcom/.../bottomsheet/a$a;->b()Ljava/lang/String;
 *   invoke-static {v7}, Lt50/b0;->m0(Ljava/lang/CharSequence;)Z   # isBlank
 *   if-eqz v7, :cond_17
 *       ; 空 ⇒ 清掉容器里的验证页（m() + removeAllViews）
 *   :cond_17
 *       SearchAntiCheatingHelper.n(activity, container, validatedInfo)   ; 非空 ⇒ 加载验证 WebView
 * ```
 *
 * 也就是说：**`validatedInfo` 非空就开验证页**（`question-vue/page/anti-grabbing-verification`，
 * 页面上就是「家长/老师身份验证」的实名表单）。把它当成空白串回答，走的就是宿主自己的
 * 「没有待验证信息」那条分支——清掉容器，不加载页面。
 *
 * ### 它不做什么
 *
 * 只改**客户端这一层的前置判断**。服务端 `validatedInfo` 原样还在响应里；服务端若还有别的
 * 校验会照常生效。钩完能否真的看到结果、视频讲解条是否出现，要看实际跑出来的画面。
 */
object SkipPicSearchVerify : SwitchFeature(
    id = "skip_picsearch_verify",
    title = "拍题结果免家长验证",
    summary = "让拍题结果页把 validatedInfo 当空白，不加载家长/老师身份验证页",
    category = Category.HOST,
    defaultOn = false,
    hot = true,
) {
    private const val SHEET_STATE = "com.kuaiduizuoye.scan.picturesearch.components.bottomsheet.a\$a"

    override fun install() {
        var n = 0
        if (Xp.hook(SHEET_STATE, "b", gate = id, onAfter = { p ->
                val s = p.result as? String
                if (s != null && s.isNotBlank()) {
                    p.result = ""
                    KdLog.d("SkipPicSearchVerify: validatedInfo blanked (${s.length} chars)")
                }
            })
        ) n++
        KdLog.i("SkipPicSearchVerify installed (hooks=$n)")
    }
}
