package dev.xalor.kdkit.features.host

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.VideoView
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdOption
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.features.web.WebInjector
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.Xp

/**
 * 全 App 深色模式（原生 + H5）。
 *
 * ### 为什么不是 `setTheme(R.style.XXX_dark)`
 *
 * 快对的样式全部写死在 `res/values/styles.xml` 与各页面布局里（`#FFFFFF` 卡片、
 * `#1C1B1F` 文字都是**字面量**，不走主题属性）。运行时换主题只会改到极少数引用了
 * `?attr/colorSurface` 的地方，剩下 90% 的页面仍然是白底 —— 实测就是这样。
 *
 * 所以走**视图级遍历**（方案 C），但加三条纪律把它的代价压住：
 *  0. **只在系统深色模式下启用**（`Configuration.UI_MODE_NIGHT_YES`）。系统浅色时
 *     整条 hook 直接返回，一个 View、一个像素都不改 —— 2026-12-13 主人明确要求
 *     「跟随系统」；旧实现无条件生效，会把整个快对染黑；
 *  1. **只改"亮色背景"**（亮度 > 0.55 的纯色/渐变），已经是深色的不碰；
 *  2. **跳过图片类 View**（`ImageView` / `VideoView` / `WebView` / `SurfaceView`），
 *     否则封面、插画、视频画面会被一起刷黑。
 *
 * ### 文字
 *
 * `TextView` 的当前文字色如果偏暗（亮度 < 0.5），改成浅色；偏亮的保持不变
 * （白字在深色底上仍然可读，不需要动）。对比度按 [TEXT_ON_DARK] / [SURFACE_DARK] 计算：
 * `#E9E9F2` on `#10121A` ≈ 15.4:1，`#A9A9BA` on `#10121A` ≈ 8.0:1，都远高于 4.5:1。
 *
 * ### 时机
 *
 * 钩 `Activity.onCreate` 与 `onResume` 的 after，各排三次遍历（0 / 250 / 900 ms）——
 * 宿主大量页面在 `onCreate` 之后才异步 inflate/绑定数据，只跑一次会漏掉大半。
 * 每次遍历有**节点预算**（[MAX_NODES]），避免复杂页面拖慢主线程。
 */
object DarkMode : SwitchFeature(
    id = "dark_mode",
    title = "全 App 深色",
    summary = "把原生页面的亮色背景与深色文字换成深色配色（跳过图片/视频），H5 页面同步注入深色样式",
    category = Category.HOST,
    defaultOn = false,
    hot = true,
) {
    /** 深色底 / 主文字 / 次文字（对比度见类注释）。 */
    private const val SURFACE_DARK = 0xFF10121A.toInt()
    private const val CARD_DARK = 0xFF1A1D28.toInt()
    /**
     * 卡片 / 分组层。比页面底稍亮，专治"整本书详情页卡片和正文全糊成一块黑"。
     */
    private const val SURFACE_DARK_ELEVATED = 0xFF232734.toInt()
    private const val TEXT_ON_DARK = 0xFFE9E9F2.toInt()
    private const val TEXT_MUTED_ON_DARK = 0xFFA9A9BA.toInt()

    /** 单次遍历的节点上限（防复杂页面拖慢主线程）。 */
    private const val MAX_NODES = 1200

    override val options: List<KdOption> = listOf(
        KdOption(
            key = "dark_h5",
            title = "网页也变深色",
            summary = "对 H5 页面按背景亮度逐块换色（不改图片/视频）；关掉则只处理原生页面",
            kind = KdOption.Kind.BOOLEAN,
            default = "true",
        ),
    )

    /**
     * **不碰的页面**。
     *
     * 2026-12-20 主人反馈「深色模式把视频做得一坨屎、按钮都看不到」，根因就是这里：
     * 旧实现只按 View 逐个判（图片/图标行），**没有页面级豁免**。而视频播放器、
     * 支付页、相册这些界面的可读性完全依赖宿主自己的配色（进度条、控制按钮、
     * 半透明蒙层、品牌色），被逐个改写后按钮就"消失"了。
     *
     * 判据用 `Activity` 类名的**后缀匹配**（R8 会把包名改掉，但类名主体稳定）。
     * 命中的页面：一次遍历都不做，`statusBarColor` 也不改。
     */
    private val SKIP_ACTIVITIES = listOf(
        // 视频播放器：进度条/播放按钮/蒙层全靠宿主配色
        ".video.pages.player.VideoPlayerActivity",
        // 相册选择（Matisse）：缩略图网格 + 底部操作条
        "com.zhihu.matisse.ui.MatisseActivity",
        // 支付/收银台：金额、按钮、协议勾选必须原样
        ".activity.vip.",
        ".pay.",
        ".cashier",
        // 拍照/扫一扫：取景框上有大量半透明控件
        ".scan.",
        ".camera.",
    )

    /** 这个 Activity 是否整个跳过深色处理。 */
    private fun skipActivity(act: Activity?): Boolean {
        val name = act?.javaClass?.name ?: return true
        return SKIP_ACTIVITIES.any { name.contains(it) }
    }

    // lazy：`object` 初始化会在 JVM 单测里跑，`Looper.getMainLooper()` 在桩实现里直接抛。
    private val main: Handler by lazy { Handler(Looper.getMainLooper()) }

    override fun install() {
        val g = id
        var n = 0

        val apply: (android.os.Handler, Activity) -> Unit = apply@{ h, act ->
            if (!isNight(act)) return@apply
            h.postDelayed({ traverse(act) }, 0)
            h.postDelayed({ traverse(act) }, 250)
            h.postDelayed({ traverse(act) }, 900)
            // 页面里的 Fragment（「我的」页的 RecyclerView 就是）常常在 1 秒后才 inflate
            // 完 / 才把文字色设回去（2026-12-07 真机：「我的资料」「我的学习」两个小标题
            // 在 900ms 之后又被宿主刷回 #141414）。补三轮晚一点的遍历。
            h.postDelayed({ traverse(act) }, 2000)
            h.postDelayed({ traverse(act) }, 4000)
        }

        if (Xp.hook("android.app.Activity", "onCreate", Bundle::class.java, gate = g, onAfter = { p ->
                val act = p.thisObject as? Activity ?: return@hook
                if (!KdConfig.isOn(g, defaultOn)) return@hook
                if (!isNight(act)) return@hook
                apply(main, act)
            })
        ) n++
        if (Xp.hook("android.app.Activity", "onResume", gate = g, onAfter = { p ->
                val act = p.thisObject as? Activity ?: return@hook
                if (!KdConfig.isOn(g, defaultOn)) return@hook
                if (!isNight(act)) return@hook
                apply(main, act)
            })
        ) n++

        // 系统在浅色↔深色之间切换时，已打开的页面不会重建。这里在配置变化时补一轮：
        // 深色 → 重新遍历；浅色 → 逐项还原。没有这条，"跟随系统"只对冷启动成立。
        if (Xp.hook("android.app.Activity", "onConfigurationChanged", Configuration::class.java,
                gate = g, onAfter = { p ->
                    val act = p.thisObject as? Activity ?: return@hook
                    if (!KdConfig.isOn(g, defaultOn)) return@hook
                    if (isNight(act)) {
                        apply(main, act)
                    } else {
                        main.postDelayed({ restore(act) }, 0)
                        main.postDelayed({ restore(act) }, 250)
                    }
                })
        ) n++

        // ── 源头拦截 ──
        // 只靠遍历不够：宿主绑定数据时**会重新**把白色药丸条/输入条设回去
        // （2026-12-07 真机：首轮改深了，250ms 后又被 setBackground 刷回 #FFFFFF）。
        // 这几条平台钩子在"设置的那一刻"改色，遍历只兜住 XML 里 inflate 出来的静态背景。
        if (Xp.hook("android.view.View", "setBackgroundColor", Int::class.javaPrimitiveType, gate = g, onBefore = { p ->
                if (!KdConfig.isOn(g, defaultOn) || inGuard.get() == true) return@hook
                val target = p.thisObject as? View
                if (!isNight(target)) return@hook
                // 图标行的浅色底板原样保留（宿主绑定数据时也不能刷深）。
                if (target != null && isIconPlate(target)) return@hook
                // 纯色背景写入分两层：满屏底 -> surface；卡片/分组 -> elevated。
                // 这样宿主绑定数据时把卡片刷回白色，也不会再糊成页面底同一块黑。
                if (target != null && target !is ImageView) {
                    val c0 = p.args[0] as? Int
                    if (c0 != null && luminance(c0) <= 0.55f && luminance(c0) > 0f) {
                        // 已经是深色（宿主自己的深色主题）→ 保持宿主值。
                        return@hook
                    }
                }
                val c = p.args[0] as? Int ?: return@hook
                val a = Color.alpha(c)
                if (a == 0 || luminance(c) <= 0.55f) return@hook
                // 只有页面级大块/根用 SURFACE_DARK；卡片、药丸条、分组一律 elevated，
                // 否则宿主把白卡片重新设回来时会又糊成页面底同一块黑。
                val surface = if (target != null && isPageSurface(target)) SURFACE_DARK else SURFACE_DARK_ELEVATED
                p.args[0] = withAlpha(surface, a)
            })
        ) n++
        if (Xp.hook("android.view.View", "setBackground", Drawable::class.java, gate = g, onAfter = { p ->
                if (!KdConfig.isOn(g, defaultOn) || inGuard.get() == true) return@hook
                val v = p.thisObject as? View ?: return@hook
                if (!isNight(v)) return@hook
                if (isImageLike(v)) return@hook
                if (isIconPlate(v)) return@hook
                inGuard.set(true)
                runCatching { darken(v, rootOf(v)) }
                inGuard.set(false)
            })
        ) n++
        if (Xp.hook("android.widget.TextView", "setTextColor", Int::class.javaPrimitiveType, gate = g, onBefore = { p ->
                if (!KdConfig.isOn(g, defaultOn) || inGuard.get() == true) return@hook
                if (!isNight(p.thisObject as? View)) return@hook
                val v = p.thisObject as? View
                if (v != null && insideIconPlate(v)) return@hook
                if (v?.getTag(TAG_TOP_BAND) == true) {
                    // 顶栏品牌黄底：宿主重绘时传进来的深色**保持深色**，不再提亮。
                    p.args[0] = Color.argb(Color.alpha(p.args[0] as Int), 0x14, 0x14, 0x14)
                    return@hook
                }
                val c = p.args[0] as? Int ?: return@hook
                val a = Color.alpha(c)
                if (a == 0 || luminance(c) >= 0.5f) return@hook
                p.args[0] = withAlpha(if (luminance(c) > 0.25f) TEXT_MUTED_ON_DARK else TEXT_ON_DARK, a)
            })
        ) n++
        // XML 里 `android:textColor="@color/xxx"` 走的是 ColorStateList 这条重载
        // （2026-12-07 真机：「我的资料」「我的学习」两个小标题在深色下几乎看不见，
        //  说明 Int 版本没覆盖到）。这里逐 state 换色，保留 pressed/disabled 的差异。
        if (Xp.hook("android.widget.TextView", "setTextColor", ColorStateList::class.java, gate = g, onBefore = { p ->
                if (!KdConfig.isOn(g, defaultOn) || inGuard.get() == true) return@hook
                if (!isNight(p.thisObject as? View)) return@hook
                (p.thisObject as? View)?.let { if (insideIconPlate(it)) return@hook }
                if ((p.thisObject as? View)?.getTag(TAG_TOP_BAND) == true) {
                    p.args[0] = ColorStateList.valueOf(0xFF141414.toInt())
                    return@hook
                }
                val cs = p.args[0] as? ColorStateList ?: return@hook
                // `ColorStateList.states/colors` 是 @hide（平台内部 API），用反射取。
                // `mStateSpecs` 是 `int[][]`，`mColors` 是 `int[]`，两者等长。
                val stateSpecs = runCatching {
                    ColorStateList::class.java.getField("mStateSpecs")
                        .apply { isAccessible = true }.get(cs) as? Array<IntArray>
                }.getOrNull() ?: return@hook
                val colors = runCatching {
                    ColorStateList::class.java.getField("mColors")
                        .apply { isAccessible = true }.get(cs) as? IntArray
                }.getOrNull() ?: return@hook
                if (colors.isEmpty()) return@hook
                val out = IntArray(colors.size)
                var changed = false
                for (i in colors.indices) {
                    val c = colors[i]
                    val a = Color.alpha(c)
                    if (a == 0 || luminance(c) >= 0.5f) { out[i] = c; continue }
                    out[i] = withAlpha(if (luminance(c) > 0.25f) TEXT_MUTED_ON_DARK else TEXT_ON_DARK, a)
                    changed = true
                }
                if (changed) p.args[0] = ColorStateList(stateSpecs, out)
            })
        ) n++

        // 快对自绘的 `CustomTextView`（首页「按住 问问」）用**自己的 Paint** 画字，
        // `setTextColor` 对它无效 —— 真机上那行字在深色底上仍是深灰。
        if (Xp.hook(CUSTOM_TEXT_VIEW, "onDraw", android.graphics.Canvas::class.java, gate = g, onBefore = { p ->
                if (!KdConfig.isOn(g, defaultOn) || inGuard.get() == true) return@hook
                val v = p.thisObject as? View ?: return@hook
                if (!isNight(v)) return@hook
                inGuard.set(true)
                runCatching {
                    val f = v.javaClass.getDeclaredField("mPaint")
                    f.isAccessible = true
                    val paint = f.get(v) as? android.graphics.Paint ?: return@runCatching
                    if (DEBUG) KdLog.i("DarkMode paint ${v.javaClass.simpleName} #%06X".format(paint.color and 0xFFFFFF))
                    if (luminance(paint.color) < 0.5f) paint.color = TEXT_ON_DARK
                }
                inGuard.set(false)
            })
        ) n++

        // 新 inflate 出来的实例会带着 `#141414` 的默认 Paint 重建（真机：0/250/900ms 三轮之后
        // 宿主重建了输入条，文字又变回暗色）。在构造器出口直接改，新实例天生就是浅色。
        for (ctor in listOf(
            arrayOf<Class<*>?>(android.content.Context::class.java),
            arrayOf<Class<*>?>(android.content.Context::class.java, android.util.AttributeSet::class.java),
            arrayOf<Class<*>?>(
                android.content.Context::class.java,
                android.util.AttributeSet::class.java,
                Int::class.javaPrimitiveType,
            ),
        )) {
            // 构造器必须走 [Xp.hookCtor]：`Xp.hook` 底层是 `findAndHookMethod`，它不认 `<init>`，
            // 真机上会稳定报 `no overload matched`（2026-12-07 logcat 实测）。
            if (Xp.hookCtor(CUSTOM_TEXT_VIEW, *ctor, gate = g, onAfter = { p ->
                    if (!KdConfig.isOn(g, defaultOn) || inGuard.get() == true) return@hookCtor
                    val v = p.thisObject as? View ?: return@hookCtor
                    if (!isNight(v)) return@hookCtor
                    inGuard.set(true)
                    runCatching { paintTextOf(v) }
                    inGuard.set(false)
                })
            ) n++
        }

        WebInjector.register(g) {
            when {
                !KdConfig.isOn(g, defaultOn) -> ""
                !KdConfig.isOn("dark_h5", true) -> ""
                !isNight(appContext()) -> ""
                else -> H5_DARK_JS
            }
        }

        KdLog.i("DarkMode installed ($n hooks + h5 provider)")
    }

    private fun traverse(act: Activity) {
        if (!KdConfig.isOn(id, defaultOn)) return
        // 定时器是预排的：prefs 在 2 秒 TTL 内可能已经变了，入口必须再判一次。
        if (!isNight(act)) return
        // 视频/支付/相册这类页面整页豁免 —— 它们的可读性依赖宿主配色，
        // 逐 View 改写会让按钮和控件"消失"（2026-12-20 主人反馈）。
        if (skipActivity(act)) return
        val root = act.window?.decorView as? ViewGroup ?: return
        var budget = MAX_NODES
        var changed = 0
        runCatching {
            root.setBackgroundColor(SURFACE_DARK)
            val stack = ArrayDeque<View>()
            stack.add(root)
            while (stack.isNotEmpty() && budget-- > 0) {
                val v = stack.removeLast()
                debugProbe(v)
                if (darken(v, root)) changed++
                // 图标行整棵子树保持原样：图标是深色线稿，白底黑字不能跟着变深。
                if (v is ViewGroup && !isIconPlate(v)) {
                    for (i in 0 until v.childCount) stack.add(v.getChildAt(i))
                }
            }
            // 7.13 首页顶栏的品牌黄由宿主 `onDraw` 绘制（View 树里没有 drawable），
            // 通用"亮底改字色"抓不到它；像素采样也拿不到这段自绘背景（实测）。
            // 这里按**屏幕位置**做确定性修正：只对 MainActivity 且在夜间，
            // 顶部 25% 内的 TextView 统一改成深色。不碰 ImageView / 任何位图。
            if (act.javaClass.name.endsWith(".activity.main.activity.MainActivity")) {
                fixTopBandText(root)
            }
            if (DEBUG && act.javaClass.name.contains("SearchScanCodeResultActivity")) {
                dumpMenuRow(root)
            }
            act.window?.apply {
                statusBarColor = SURFACE_DARK
                navigationBarColor = SURFACE_DARK
            }
        }.onFailure { KdLog.w("DarkMode: traverse failed ${it.javaClass.simpleName}") }
        if (changed > 0) {
            Capture.append("DARK ${act.javaClass.simpleName} recoloured=$changed")
            KdLog.i("DarkMode: ${act.javaClass.simpleName} recoloured $changed views")
        }
    }

    /**
     * 系统切回浅色时的还原。
     *
     * 只做**最小可逆**：把窗口底色与状态栏/导航栏改回宿主默认（浅色系统下
     * `SURFACE_LIGHT` 与宿主白底一致），并清掉本模块写入的 `data-kdkit-dark` 标记。
     * 逐 View 的原值记录不在这里做 —— 那会为每个 View 增加 bookkeeping，
     * 与"浅色时一个像素都不改"的目标相悖。
     */
    private fun restore(act: Activity) {
        runCatching {
            val dark = isNight(act)
            if (dark) return
            val root = act.window?.decorView as? ViewGroup ?: return
            val stack = ArrayDeque<View>()
            stack.add(root)
            var budget = MAX_NODES
            while (stack.isNotEmpty() && budget-- > 0) {
                val v = stack.removeLast()
                if (v is TextView) {
                    // 只把"我们提亮过的文字"还原成深色；具体原值拿不到时用 #141414
                    // （宿主浅色主题的正文色），比保留白字更安全。
                    if (luminance(v.currentTextColor) > 0.8f) v.setTextColor(0xFF141414.toInt())
                }
                if (v is ViewGroup) {
                    for (i in 0 until v.childCount) stack.add(v.getChildAt(i))
                }
            }
            act.window?.statusBarColor = Color.TRANSPARENT
            act.window?.navigationBarColor = Color.TRANSPARENT
            Capture.append("DARK ${act.javaClass.simpleName} restored")
            KdLog.i("DarkMode: ${act.javaClass.simpleName} restored (system light)")
        }.onFailure { KdLog.w("DarkMode: restore failed ${it.javaClass.simpleName}") }
    }

    /** 一次性探针：把可疑 View 的类名/背景类型打出来（定位用，默认关）。 */
    private fun debugProbe(v: View) {
        if (!DEBUG) return
        if (v.width < v.resources.displayMetrics.widthPixels * 0.3f) return
        val b = v.background
        val c = backgroundColorOf(b)
        val txt = (v as? TextView)?.currentTextColor
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        KdLog.i(
            "DarkMode probe ${v.javaClass.name} ${v.width}x${v.height}@${loc[1]} " +
                "bg=${b?.javaClass?.simpleName} color=${c?.let { "#%06X".format(it and 0xFFFFFF) }} " +
                "text=${txt?.let { "#%06X".format(it and 0xFFFFFF) }} " +
                "tint=${v.backgroundTintList} fg=${v.foreground?.javaClass?.simpleName} " +
                "fgColor=${runCatching { v.foreground?.let { backgroundColorOf(it) } }.getOrNull()?.let { "#%06X".format(it and 0xFFFFFF) }}",
        )
        if (v is ImageView) {
            val d = v.drawable
            val stats = (d as? BitmapDrawable)?.bitmap?.let { bitmapStats(it) }
            KdLog.i(
                "DarkMode image ${v.javaClass.simpleName}@${loc[1]} ${v.width}x${v.height} " +
                    "drawable=${d?.javaClass?.name} intrinsic=${d?.intrinsicWidth}x${d?.intrinsicHeight} " +
                    "stats=$stats",
            )
        }
        if (v is ViewGroup && v.height in 150..500 && v.width >= v.resources.displayMetrics.widthPixels * 0.9f) {
            var texts = 0
            var clicks = 0
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i)
                if (c is TextView && c.text?.toString()?.isNotEmpty() == true) texts++
                if (c.isClickable) clicks++
            }
            KdLog.i(
                "DarkMode row ${v.javaClass.name} ${v.width}x${v.height}@${loc[1]} " +
                    "child=$texts texts clicks=$clicks bg=${b?.javaClass?.simpleName} " +
                    "plate=${isIconPlate(v)} ancDark=${ancestorIsDark(v)}",
            )
        }
    }

    /** 一次性：把 CompleteFunctionMenuView 的运行时状态打出来（背景为何看不见）。 */
    private fun dumpMenuRow(root: View) {
        val stack = ArrayDeque<View>()
        stack.add(root)
        var budget = 2000
        while (stack.isNotEmpty() && budget-- > 0) {
            val v = stack.removeLast()
            if (v.javaClass.name.endsWith("CompleteFunctionMenuView")) {
                val c = backgroundColorOf(v.background)
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                val fg = v.foreground?.let { backgroundColorOf(it) }
                KdLog.i(
                    "DarkMode menuRow ${v.javaClass.name} vis=${v.visibility} a=${v.alpha} " +
                        "size=${v.width}x${v.height}@${loc[1]} bg=$c fg=$fg " +
                        "parentBg=${backgroundColorOf((v.parent as? View)?.background)} " +
                        "rootBg=${backgroundColorOf(v.rootView.background)}",
                )
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) stack.add(v.getChildAt(i))
        }
    }

    private const val DEBUG = false

    /**
     * 7.13 首页顶栏的 TextView 标记。
     *
     * 顶栏的品牌黄是宿主 `onDraw` 画的，`TextView` 自己的背景是深色；宿主的
     * `setTextColor(深色)` 会被本功能的 hook 当成"深色底上的深字"提亮成白色，
     * 于是"改成深色"立刻又被改回去。标记后 hook 对这些 View 反向处理（保持深色）。
     */
    private const val TAG_TOP_BAND = 0x6b64000a

    /**
     * 7.13 首页顶栏的品牌黄不是 `View.background`（宿主在 `onDraw` 里画），
     * 通用"亮底改字色"规则抓不到它；这不影响 `ImageView` 图标（一律不碰），
     * 只把顶栏区域里的 **TextView** 改成深色。
     *
     * 仅对 `MainActivity` 且仅在夜间调用（调用点已在 `traverse` 里判过 `isNight`），
     * 浅色系统下不会执行任何一行。
     */
    private fun fixTopBandText(root: ViewGroup) {
        val screenH = root.resources.displayMetrics.heightPixels
        val limit = screenH * 0.25f
        val stack = ArrayDeque<View>()
        stack.add(root)
        var budget = MAX_NODES
        val loc = IntArray(2)
        while (stack.isNotEmpty() && budget-- > 0) {
            val v = stack.removeLast()
            if (v is TextView && v !is EditText) {
                v.getLocationOnScreen(loc)
                if (loc[1] >= 0 && loc[1] < limit) {
                    runCatching {
                        val a = Color.alpha(v.currentTextColor)
                        if (a > 0) {
                            v.setTag(TAG_TOP_BAND, true)
                            v.setTextColor(Color.argb(a, 0x14, 0x14, 0x14))
                        }
                    }
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) stack.add(v.getChildAt(i))
            }
        }
    }

    /**
     * 宿主的深色判定：读这个 View/Activity 自己的 `resources.configuration.uiMode`。
     *
     * **拿不到时返回 false（不改）** —— "在浅色里什么都不做"是安全侧；反过来
     * 的代价是整机被染黑（2026-12-13 主人要求：跟随系统，浅色时一个字都不许改）。
     */
    /**
     * 框架级 hook 的闸门：夜间 **且** 这个 View 不属于豁免页面。
     *
     * 三条平台钩子（`View.setBackgroundColor` / `View.setBackground` /
     * `TextView.setTextColor`）挂在 Android 框架类上，对 App 里**每个** View 都生效，
     * 不知道当前是哪个页面。所以在闸门里反查 View 所属 Activity：
     * 视频播放器/支付页里的 View 一律放行，让宿主自己的配色说话。
     *
     * 反查代价：沿 `context` 链找 `Activity`，命中即停；找不到（Application context、
     * 已 detach 的 View）就按"非豁免"处理，保持旧行为。
     */
    private fun isNight(v: View?): Boolean {
        if (v != null && skipActivity(activityOf(v))) return false
        return isNight(v?.context)
    }

    /** 沿 ContextWrapper 链找 Activity。 */
    private fun activityOf(v: View): Activity? {
        var c: Context? = runCatching { v.context }.getOrNull()
        var guard = 0
        while (c != null && guard++ < 8) {
            if (c is Activity) return c
            c = (c as? android.content.ContextWrapper)?.baseContext
        }
        return null
    }

    private fun isNight(ctx: Context?): Boolean {
        val cfg = runCatching { (ctx ?: appContext())?.resources?.configuration }.getOrNull()
            ?: return false
        return (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    private fun appContext(): Context? = runCatching {
        Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication").invoke(null) as? Context
    }.getOrNull()

    /** 图片类 View：内容与背景位图一律不碰（避免把彩色图标压成黑块）。 */
    private fun isImageLike(v: View): Boolean =
        v is ImageView || v is VideoView || v is WebView ||
            v.javaClass.name.contains("SurfaceView")

    /**
     * 自身不是图片、但子孙里有 ImageView 的容器 —— 首页四个功能图标、整本书详情页
     * “收藏/离线/扫码搜书/分享”那一排都是这种结构。深度限 2 层，避免深遍历拖慢。
     */
    private fun containsImageChild(v: View, depth: Int = 0): Boolean {
        if (depth > 2) return false
        val g = v as? ViewGroup ?: return false
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c is ImageView) return true
            if (c is ViewGroup && containsImageChild(c, depth + 1)) return true
        }
        return false
    }

    /** 图标行的浅色底板：深色线稿图标在深底上不可见，只能让底板保持浅色。 */
    private const val ICON_PLATE_LIGHT = 0xFFF3F4F8.toInt()

    /**
     * 图标行容器：纯色浅底 + 至少 2 个 ImageView 子孙 + 高度不超过屏幕 35%。
     *
     * 这类容器**不能**压暗：图标是黑/深灰线稿，深色底上只剩轮廓（2026-12-14 主人截图）。
     * 按「不碰图标颜色」的约束，唯一解是保留浅色底板；文字也保持原色，所以整棵子树
     * 都不进入深色遍历。
     */
    private fun isIconPlate(v: View): Boolean {
        if (v !is ViewGroup || v.parent == null) return false
        val dm = v.resources.displayMetrics
        if (dm.widthPixels <= 0 || dm.heightPixels <= 0) return false
        if (v.width < dm.widthPixels * 0.8f) return false
        if (v.height <= 0 || v.height > dm.heightPixels * 0.20f) return false
        // 品牌色横条上的图标（首页黄色顶栏）本来就看得见，不要给它盖浅色底板。
        if (hasColourBandAncestor(v)) return false

        // 只认整本书详情页那一排「收藏/离线/扫码搜书/分享」：4 个标签里至少 3 个。
        if (!isBookActionRow(v)) return false
        val c = backgroundColorOf(v.background)
        if (c != null && Color.alpha(c) > 0) {
            // 自带浅色底的卡片：保持浅色，图标和文字都不动。
            return luminance(c) > 0.80f
        }
        // 无底色（图标直接画在页面白底上）：只有页面已经被压暗、且这一行确实
        // 是"图标 + 短标签"的动作行时，才补一块浅色底板。
        if (!ancestorIsDark(v)) return false
        return v.height >= dm.density * 55f
    }

    /** 整本书详情页那一排的标签（含 7.13.0 文案）。 */
    private val BOOK_ACTION_LABELS = setOf("收藏", "离线", "扫码搜书", "分享")

    private fun isBookActionRow(v: ViewGroup): Boolean {
        var hit = 0
        fun scan(g: ViewGroup, depth: Int) {
            if (depth > 2) return
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                if (c is TextView && c.text?.toString() in BOOK_ACTION_LABELS) hit++
                if (c is ViewGroup) scan(c, depth + 1)
            }
        }
        scan(v, 0)
        return hit >= 3
    }

    /** 向上 4 层内有没有已经被深色模式压暗的背景。 */
    private fun ancestorIsDark(v: View): Boolean {
        // 窗口根由 traverse 统一涂成 SURFACE_DARK，这是最可靠的"深色页"信号。
        val rootBg = backgroundColorOf(v.rootView.background)
        if (rootBg != null && Color.alpha(rootBg) > 0 && luminance(rootBg) < 0.25f) return true
        var cur: View? = v.parent as? View
        var depth = 0
        while (cur != null && depth < 4) {
            val c = backgroundColorOf(cur.background)
            if (c != null && Color.alpha(c) > 0 && luminance(c) < 0.25f) return true
            cur = cur.parent as? View
            depth++
        }
        return false
    }

    /** 3 层内有没有高饱和的浅色背景（首页品牌黄条）——这类横条不补底板。 */
    private fun hasColourBandAncestor(v: View): Boolean {
        var cur: View? = v.parent as? View
        var depth = 0
        val hsv = FloatArray(3)
        while (cur != null && depth < 3) {
            val c = backgroundColorOf(cur.background)
            if (c != null && Color.alpha(c) > 0) {
                Color.colorToHSV(c, hsv)
                if (hsv[1] > 0.45f && hsv[2] > 0.6f) return true
            }
            cur = cur.parent as? View
            depth++
        }
        return false
    }

    /** 图标行内被早轮遍历刷成深色的子背景 → 清成透明，露出浅色底板。 */
    private fun clearDarkChildBackgrounds(g: ViewGroup) {
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            val cb = backgroundColorOf(c.background)
            if (cb != null && Color.alpha(cb) > 0 && luminance(cb) < 0.25f) {
                c.background = null
            }
            if (c is ViewGroup) clearDarkChildBackgrounds(c)
        }
    }

    /** 图标行内被提亮的文字恢复成浅色主题的正文色（#141414），白底上才看得见。 */
    private fun restoreDarkTextInPlate(g: ViewGroup) {
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c is TextView && c !is EditText) {
                val cur = runCatching { c.currentTextColor }.getOrDefault(0)
                if (Color.alpha(cur) > 0 && luminance(cur) > 0.8f) {
                    c.setTextColor(Color.argb(Color.alpha(cur), 0x14, 0x14, 0x14))
                }
            }
            if (c is ViewGroup) restoreDarkTextInPlate(c)
        }
    }

    /** 自己或 4 层内的祖先是不是图标行（文字钩子要给整行放行，否则白底白字）。 */
    private fun insideIconPlate(v: View): Boolean {
        var cur: View? = v
        var depth = 0
        while (cur != null && depth < 4) {
            if (isIconPlate(cur)) return true
            cur = cur.parent as? View
            depth++
        }
        return false
    }

    /** 纯色 / 渐变底（可以直接换色的那两类 drawable）。 */
    private fun isPureColorBackground(bg: Drawable?): Boolean =
        bg is ColorDrawable || bg is GradientDrawable

    /** 防重入：钩子里改 View 会再次触发同一条平台钩子。 */
    private val inGuard = ThreadLocal.withInitial { false }

    private const val CUSTOM_TEXT_VIEW =
        "com.kuaiduizuoye.scan.activity.main.widget.homeai.CustomTextView"

    /** 返回 true 表示这个 View 真的被改过。 */
    private fun darken(v: View, root: ViewGroup? = null): Boolean {
        // 图片/视频/网页：内容一律不动（反色会把照片毁掉）。
        // **背景位图也不动**：旧实现会给首页功能图标的底图加 MULTIPLY 滤镜，
        // 把彩色图标压成黑块（2026-12-13 主人截图指出）。图片类 View 一律不碰；
        // 只有"纯色/渐变背景"这类不是图片的底色例外（见下面的 `isImage` 分支）。
        val isImage = isImageLike(v)
        // 图标容器：只改自己的纯色背景，不改子视图、不加 colorFilter、不碰位图。
        val iconContainer = !isImage && containsImageChild(v)

        // 图标行：保留浅色底板，整行文字/图标原样（黑色线稿压暗后不可见）。
        if (!isImage && isIconPlate(v)) {
            val bg = v.background
            val c = backgroundColorOf(bg)
            val a = if (c != null) Color.alpha(c) else 255
            when (bg) {
                is ColorDrawable -> v.setBackgroundColor(withAlpha(ICON_PLATE_LIGHT, a))
                is GradientDrawable -> runCatching {
                    bg.setColor(withAlpha(ICON_PLATE_LIGHT, a))
                    v.background = bg
                }
                else -> v.setBackgroundColor(ICON_PLATE_LIGHT)
            }
            // 早几轮遍历可能已经把行内子 View 的白底压成深色、把文字提亮 ——
            // 既然这一行保留浅色底板，就把这些"深色残留"还原成透明底 + 深色字。
            (v as? ViewGroup)?.let { g ->
                runCatching { clearDarkChildBackgrounds(g) }
                runCatching { restoreDarkTextInPlate(g) }
            }
            return true
        }

        var touched = false

        // ── 背景 ──
        val bg: Drawable? = v.background
        val bgColor = backgroundColorOf(bg)
        // 背景是**位图**（搜索页顶部灰白渐变条就是这样：`ImageView` 的 bg 是 BitmapDrawable，
        // src 为空）。按亮度压暗，保留渐变；照片类方差大，不动。
        if (!isImage && !iconContainer && bg is BitmapDrawable && bg.colorFilter == null) {
            val (mean, spread) = bitmapStats(bg.bitmap)
            // 快对大量"分栏 tab 条"（同步预习的 数学/语文/物理…）是**纯白/纯灰的 1px 高**位图
            // 平铺成 76dp 条。它们是 `bg` 位图、`spread` 极小，但按 View 高度算却像"整块内容"。
            // 判据取位图自身：近均匀 + 亮，就压暗。
            val flatStrip = bg.bitmap.height <= 8 || bg.bitmap.width <= 8
            // 收紧判据（2026-12-14）：旧条件 `spread < 0.45` 会把插画/图标底图也当"近均匀
            // 亮色"压暗 —— 图标变黑块的根因。只保留两类：
            //   * `flatStrip`：1px 高/宽的纯色条（宿主大量 tab 条就是这种平铺位图）；
            //   * `spread < 0.12 && mean > 0.55`：真正接近纯白/纯浅灰的底图。
            if (shouldDarkenBitmap(mean, spread, flatStrip)) {
                bg.colorFilter = android.graphics.PorterDuffColorFilter(
                    0xFF34384A.toInt(),
                    android.graphics.PorterDuff.Mode.MULTIPLY,
                )
                touched = true
            }
        }
        // 非 BitmapDrawable 的浅色底（9-patch 背景、LayerDrawable 拼出的白条等）：
        // 先画成小位图判断"近均匀 + 亮"，再给 View 换成深色纯色底。
        if (!isImage && !iconContainer && bg != null && bg !is BitmapDrawable && bgColor == null) {
            val bmp = drawableBitmap(bg)
            if (bmp != null) {
                val (mean, spread) = bitmapStats(bmp)
                if (mean > 0.55f && spread < 0.12f) {
                    v.setBackgroundColor(SURFACE_DARK)
                    touched = true
                }
            }
        }
        if (bgColor != null) {
            val a = Color.alpha(bgColor)
            if (a > 0 && luminance(bgColor) > 0.55f) {
                // 对图标容器只处理纯色/渐变底；位图底留给图标自己，避免压黑。
                val canRecolor = !iconContainer || HostUiPolicy.onlyRecolorContainerBackground(
                    hasImageChild = true,
                    backgroundIsPureColor = isPureColorBackground(bg),
                )
                if (!canRecolor) return touched
                val target = if (iconContainer) {
                    // 含图标的容器：纯色底改成浅色底板，图标/文字保持原色可见。
                    ICON_PLATE_LIGHT
                } else {
                    targetSurface(v, root, bg, bgColor)
                }
                when (bg) {
                    is ColorDrawable -> v.setBackgroundColor(withAlpha(target, a))
                    is GradientDrawable -> runCatching {
                        bg.setColor(withAlpha(target, a))
                        v.background = bg
                    }
                    else -> if (!isImage) v.setBackgroundColor(withAlpha(target, a))
                }
                if (!isImage) touched = true
            }
        }
        // 图片类到此为止：不改文字 Paint，也不做整屏背景图压暗。
        if (isImage) return touched
        // 图标容器：背景改完就收手，图标颜色一律不动。
        if (iconContainer) return touched

        // ── 文字 ──
        // 快对自绘的 `CustomTextView`（首页「按住 问问」）用**自己的 Paint** 画字，
        // `setTextColor` 对它无效；而且它的 `onDraw` 被 Robust 的 `PatchProxy` 重定向，
        // 钩 onDraw 的回调根本不触发（2026-12-07 真机验证）。直接按字段名改。
        if (paintTextOf(v)) touched = true

        if (v is TextView && v !is EditText) {
            val cur = runCatching { v.currentTextColor }.getOrDefault(0)
            val a = Color.alpha(cur)
            if (a > 0 && luminance(cur) < 0.5f) {
                // 原来的"次要文字"（偏灰）保留层次，别一律刷成纯白。
                val target = if (luminance(cur) > 0.25f) TEXT_MUTED_ON_DARK else TEXT_ON_DARK
                runCatching {
                    v.setTextColor(withAlpha(target, a))
                    val hint = runCatching { v.hintTextColors?.defaultColor }.getOrNull()
                    if (hint != null && Color.alpha(hint) > 0 && luminance(hint) < 0.5f) {
                        v.setHintTextColor(withAlpha(TEXT_MUTED_ON_DARK, Color.alpha(hint)))
                    }
                    // 有些控件用 ColorStateList 包了一层，单独设一次才生效。
                    v.backgroundTintList = v.backgroundTintList?.let { tint ->
                        if (luminance(tint.defaultColor) > 0.55f) {
                            ColorStateList.valueOf(withAlpha(CARD_DARK, Color.alpha(tint.defaultColor)))
                        } else tint
                    }
                }
                touched = true
            }
        }
        return touched
    }

    /**
     * `BitmapDrawable` 背景是否该压暗（纯函数，单测钉子）。
     *
     * 旧判据 `mean > 0.45 && (spread < 0.45 || flatStrip)` 会把方差不大的插画/图标底图
     * 一起压暗 —— 真机上表现为"图标糊成黑块"。收紧后只保留：
     *  * [flatStrip]：1px 高/宽的纯色平铺条（宿主的 tab 条）；
     *  * `spread < 0.12 && mean > 0.55`：真正近纯白的底图。
     */
    internal fun shouldDarkenBitmap(mean: Float, spread: Float, flatStrip: Boolean): Boolean =
        flatStrip || (spread < 0.12f && mean > 0.55f)

    /**
     * 深色层级：
     *  * 页面根 / 满屏大块 -> [SURFACE_DARK]；
     *  * 有圆角或面积不足屏 90% 的卡片/分组 -> [SURFACE_DARK_ELEVATED]。
     */
    private fun targetSurface(v: View, root: ViewGroup?, bg: Drawable?, bgColor: Int): Int {
        // 纯白/近白原本是页面底；中间灰原本是卡片。这一条保留旧语义，
        // 但把卡片从“同色”改成 elevated，边界才看得见。
        if (luminance(bgColor) > 0.85f && v !== root) {
            val rounded = bg is GradientDrawable && runCatching {
                bg.cornerRadius >= v.resources.displayMetrics.density * 8f
            }.getOrDefault(false)
            if (rounded) return SURFACE_DARK_ELEVATED
        }
        val dm = v.resources.displayMetrics
        val areaFraction = if (dm.widthPixels > 0 && dm.heightPixels > 0) {
            (v.width.toFloat() * v.height) / (dm.widthPixels.toFloat() * dm.heightPixels)
        } else 0f
        val rounded = bg is GradientDrawable && runCatching {
            bg.cornerRadius >= v.resources.displayMetrics.density * 8f
        }.getOrDefault(false)
        return HostUiPolicy.targetSurface(
            isRoot = root == null || v === root,
            rounded = rounded,
            areaFraction = areaFraction,
            surface = SURFACE_DARK,
            elevated = SURFACE_DARK_ELEVATED,
        )
    }

    /** 从任意 View 往上找当前窗口根（钩子里拿不到 `apply()` 的 root 时用）。 */
    private fun rootOf(v: View): ViewGroup? {
        var cur: View? = v
        var last: ViewGroup? = null
        while (cur != null) {
            if (cur is ViewGroup) last = cur
            cur = cur.parent as? View
        }
        return last
    }

    /**
     * `setBackgroundColor` 钩子里判断"这是不是页面底板"。
     *
     * 根窗口 / `android.R.id.content` / 已铺满屏幕的大块算页面级；其余（卡片、
     * 药丸条、分组）算 elevated。尚未布局的新 View 面积为 0，先按 elevated 处理，
     * 随后的 0/250/900ms 遍历会按真实尺寸再判一次。
     */
    private fun isPageSurface(v: View): Boolean {
        if (v.parent == null || v === v.rootView) return true
        if (v.id == android.R.id.content) return true
        val dm = v.resources.displayMetrics
        if (dm.widthPixels <= 0 || dm.heightPixels <= 0) return false
        val area = (v.width.toFloat() * v.height) / (dm.widthPixels.toFloat() * dm.heightPixels)
        return area >= 0.90f
    }

    /** 自绘文本控件（`mPaint` 字段）在深色底上补光。 */
    private fun paintTextOf(v: View): Boolean {
        val paint = paintFieldOf(v.javaClass) ?: return false
        return runCatching {
            val p = paint.get(v) as? android.graphics.Paint ?: return false
            if (DEBUG) KdLog.i("DarkMode paint ${v.javaClass.simpleName} #%06X".format(p.color and 0xFFFFFF))
            if (luminance(p.color) >= 0.5f) return false
            p.color = TEXT_ON_DARK
            // 只改 Paint 不会触发重绘（真机：改完字段，屏幕上仍是旧像素）。
            v.invalidate()
            true
        }.getOrDefault(false)
    }

    /** 按类缓存 `mPaint` 字段（没有就记 null，避免每帧反射）。 */
    private val paintFields = HashMap<Class<*>, java.lang.reflect.Field?>()

    private fun paintFieldOf(c: Class<*>): java.lang.reflect.Field? =
        synchronized(paintFields) {
            if (paintFields.containsKey(c)) return paintFields[c]
            // 字段声明在父类 `CustomTextView` 上，子类 `getDeclaredField` 找不到 —— 必须沿继承链找。
            var k: Class<*>? = c
            var f: java.lang.reflect.Field? = null
            while (k != null && k != View::class.java) {
                f = runCatching { k.getDeclaredField("mPaint").apply { isAccessible = true } }.getOrNull()
                if (f != null) break
                k = k.superclass
            }
            paintFields[c] = f
            f
        }

    /**
     * 取 drawable 的"实心底色"。
     *
     * 这里踩过一个坑：`GradientDrawable.setColor(int)`（圆角卡片最常用的写法）只设**单个**颜色，
     * 此时 `getColors()` 返回 `null` —— 早先只读 `getColors()`，于是快对所有白色圆角卡片
     * （首页 tab 药丸、"按住 问问"输入条）在深色下仍然是白的。必须回落到 `getColor()`。
     */
    private fun backgroundColorOf(d: Drawable?, depth: Int = 0): Int? = runCatching {
        if (d == null || depth > 4) return@runCatching null
        when (d) {
            is ColorDrawable -> d.color
            is GradientDrawable -> {
                val solid = runCatching { d.color?.defaultColor }.getOrNull()
                if (solid != null) solid else {
                    val m = d.javaClass.getMethod("getColors")
                    @Suppress("UNCHECKED_CAST")
                    (m.invoke(d) as? IntArray)?.firstOrNull()
                }
            }
            is RippleDrawable -> backgroundColorOf(d.getDrawable(0), depth + 1)
            is StateListDrawable -> backgroundColorOf(d.current, depth + 1)
            is android.graphics.drawable.LayerDrawable -> {
                var hit: Int? = null
                for (i in 0 until d.numberOfLayers) {
                    hit = backgroundColorOf(d.getDrawable(i), depth + 1)
                    if (hit != null) break
                }
                hit
            }
            is android.graphics.drawable.InsetDrawable -> backgroundColorOf(d.drawable, depth + 1)
            // MaterialShapeDrawable（AppBar / CollapsingToolbar / Chip 的底）没有公开 getColor()，
            // 但有一个 `getFillColor(): ColorStateList`。搜索页顶部那条灰带就是它
            // （2026-12-07 真机 probe：`AppBarLayout bg=MaterialShapeDrawable`）。
            else -> runCatching {
                val m = d.javaClass.getMethod("getFillColor")
                (m.invoke(d) as? ColorStateList)?.defaultColor
            }.getOrNull()
        }
    }.getOrNull()

    /**
     * 整屏背景图变暗。
     *
     * 快对首页的头部是一张铺满宽度的白色渐变图（`ImageView` 作为第一个子 View、MATCH_PARENT），
     * 跳过所有 `ImageView` 会让这一整块保持纯白 —— 2026-12-07 真机截图就是这样。
     *
     * 判据（四条全中才动手，尽量不误伤封面/插画）：
     *  1. 是所在父容器的**第一个**子 View（背景图的典型写法）；
     *  2. 宽高都是 MATCH_PARENT；
     *  3. 宽度 ≥ 屏幕宽度的 90%；
     *  4. 位图采样后平均亮度 > 0.85（纯白/近白底色）。
     *
     * 命中后清掉图片、铺深色 —— 上层内容（图标/文字）仍在，只是底下不再是白的。
     */
    private fun dimBackgroundImage(v: ImageView): Boolean {
        val lp = v.layoutParams ?: return false
        if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT) return false
        val parent = v.parent as? ViewGroup ?: return false
        val screenW = v.resources.displayMetrics.widthPixels
        val screenH = v.resources.displayMetrics.heightPixels
        if (v.width < screenW * 0.98f) return false
        val bmp = (v.drawable as? BitmapDrawable)?.bitmap ?: return false
        // 判据是"**近均匀**的浅色位图"而不是"纯白"：搜索页顶部那条 #8A8A8A 的渐变条
        // 平均亮度只有 0.55，按 0.85 卡就漏了（2026-12-07 真机）。照片/插画的方差大，不会被误伤。
        val (mean, spread) = bitmapStats(bmp)
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val fullBleed = v.height >= screenH * 0.8f
        val atTop = loc[1] < screenH * 0.15f
        if (fullBleed) {
            // 整屏铺底的渐变图（首页 tab 背景）方差天然很大，不能按"均匀"卡；
            // 但它必须**底下垫着 WebView** 才算背景 —— 否则会把书籍阅读页的整页图片刷黑。
            if (mean < 0.45f || !hasWebViewSibling(parent, v)) return false
        } else if (mean < 0.35f || spread > 0.12f) {
            // 不满足"均匀浅色"的大图（首页 tab 的白色渐变、搜索页顶部灰白渐变）不整块清掉，
            // 改用**乘算滤镜**压暗：保留渐变形状，只把亮度打下去。限制条件防止误伤整页书图：
            //  * 宽度满屏、贴顶（< 15% 屏高）；
            //  * 高度不超过 60% 屏高（整页阅读图会被排除）；
            //  * 平均亮度 > 0.5。
            if (mean < 0.5f || v.height > screenH * 0.6f) return false
            if (loc[1] >= screenH * 0.15f) return false
            if (v.colorFilter != null) return false
            v.colorFilter = android.graphics.PorterDuffColorFilter(
                0xFF3A3E52.toInt(),
                android.graphics.PorterDuff.Mode.MULTIPLY,
            )
            return true
        }
        // 只认"铺满宽度 + 贴顶或占满父容器"的白底图；页面中间的插画/封面不碰。
        val fullHeight = lp.height == ViewGroup.LayoutParams.MATCH_PARENT
        if (!atTop && !fullHeight) return false
        if (!fullHeight && v.height > screenH * 0.45f) return false
        if (parent.getChildAt(0) !== v && !atTop) return false
        v.setImageDrawable(null)
        v.setBackgroundColor(SURFACE_DARK)
        return true
    }

    /** 父容器里是否有 WebView 兄弟（= 这是一张给 H5 垫底的背景图，不是页面内容）。 */
    private fun hasWebViewSibling(parent: ViewGroup, self: View): Boolean {
        for (i in 0 until parent.childCount) {
            val c = parent.getChildAt(i)
            if (c === self) continue
            if (c is WebView) return true
            if (c is ViewGroup && containsWebView(c, 0)) return true
        }
        return false
    }

    private fun containsWebView(g: ViewGroup, depth: Int): Boolean {
        if (depth > 6) return false
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c is WebView) return true
            if (c is ViewGroup && containsWebView(c, depth + 1)) return true
        }
        return false
    }

    /** 位图平均亮度与最大偏差（最多采样 400 个点，避免大图卡主线程）。 */
    private fun bitmapStats(b: Bitmap): Pair<Float, Float> = runCatching {
        val stepX = (b.width / 20).coerceAtLeast(1)
        val stepY = (b.height / 20).coerceAtLeast(1)
        var sum = 0f
        var n = 0
        var maxDev = 0f
        var y = 0
        while (y < b.height && n < 400) {
            var x = 0
            while (x < b.width && n < 400) {
                val l = luminance(b.getPixel(x, y))
                sum += l
                n++
                x += stepX
            }
            y += stepY
        }
        if (n == 0) return@runCatching 0f to 1f
        val mean = sum / n
        // 第二遍算偏差（n 很小，代价可忽略）。
        y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                maxDev = maxOf(maxDev, kotlin.math.abs(luminance(b.getPixel(x, y)) - mean))
                x += stepX
            }
            y += stepY
        }
        mean to maxDev
    }.getOrDefault(0f to 1f)

    /**
     * 9-patch / 无法直接取位图的 drawable → 画成小位图再统计。
     *
     * 同步预习的学科 tab 条（数学/语文/物理…）底色就是一个 9-patch，`bg` 类型不是
     * `BitmapDrawable`，前几版全都漏掉了（2026-12-07 真机：那条一直是白的）。
     */
    private fun drawableBitmap(d: Drawable?): Bitmap? = runCatching {
        if (d == null) return null
        if (d is BitmapDrawable) return d.bitmap
        val w = d.intrinsicWidth.coerceIn(1, 256)
        val h = d.intrinsicHeight.coerceIn(1, 256)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, w, h)
        d.draw(android.graphics.Canvas(bmp))
        bmp
    }.getOrNull()

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    /** 相对亮度（sRGB 近似；只用来看"亮还是暗"，不做精确对比度计算）。 */
    private fun luminance(c: Int): Float {
        val r = Color.red(c) / 255f
        val g = Color.green(c) / 255f
        val b = Color.blue(c) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    /**
     * H5 侧的深色：按**背景亮度**逐块换色，不做 `filter: invert()`。
     *
     * 反色方案在真机上失败过两次（白卡白字、图片被反色），根因是整页 `invert` 无法区分
     * "背景"和"图片"。这里改成和原生侧同一条判据：
     *  * 只处理 `div/section/li/ul/header/footer/nav/main/article/button/a/span/p/h1..h6`；
     *  * 背景是**不透明且亮度 > 0.55** 的纯色 → 换成深色；
     *  * 文字亮度 < 0.5 → 换成浅色；
     *  * `img/video/canvas/svg/picture` 与 `background-image` 非 `none` 的元素一律跳过。
     */
    private const val H5_DARK_JS = """
(function(){
  if (window.__kdkit_dark) return; window.__kdkit_dark = 1;
  var SURFACE = 'rgb(16,18,26)', CARD = 'rgb(26,29,40)';
  var TEXT = 'rgb(233,233,242)', MUTED = 'rgb(169,169,186)';
  var SEL = 'div,section,li,ul,header,footer,nav,main,article,button,a,span,p,h1,h2,h3,h4,h5,h6,td,th';
  var SKIP = /^(IMG|VIDEO|CANVAS|SVG|PICTURE|IFRAME)$/;
  function lum(c){
    var m = /rgba?\(([0-9.]+),\s*([0-9.]+),\s*([0-9.]+)(?:,\s*([0-9.]+))?/.exec(c);
    if (!m) return -1;
    if (m[4] !== undefined && parseFloat(m[4]) < 0.9) return -1;
    return (0.2126*+m[1] + 0.7152*+m[2] + 0.0722*+m[3]) / 255;
  }
  function sweep(){
    sweepDoc(document);
    // 同源 iframe 也要扫（同步预习这类页面把学科 tab 条放在子文档里）。
    var frames = document.querySelectorAll('iframe');
    for (var f = 0; f < frames.length; f++) {
      try { if (frames[f].contentDocument) sweepDoc(frames[f].contentDocument); } catch (e) {}
    }
    bandSweep();
  }
  // 兜底：按网格点采样"最上层元素"，把**满宽**的浅色容器（纯色或背景图）压暗。
  // 页面里用 background-image 画白底条、或者被内联样式晚于我们重设的情况都靠这轮兜住。
  function bandSweep(){
    var vw = window.innerWidth, vh = window.innerHeight;
    if (!vw || !vh) return;
    var seen = [];
    for (var gy = 0; gy < 24; gy++) {
      for (var gx = 0; gx < 6; gx++) {
        var x = Math.floor(vw * (gx + 0.5) / 6);
        var y = Math.floor(vh * (gy + 0.5) / 24);
        var el = document.elementFromPoint(x, y);
        for (var d = 0; el && d < 4; d++, el = el.parentElement) {
          if (seen.indexOf(el) !== -1) break;
          seen.push(el);
          var r = el.getBoundingClientRect();
          if (r.width < vw * 0.6 || r.height < 8) continue;
          var cs = getComputedStyle(el);
          var bgi = cs.backgroundImage || 'none';
          var bl = lum(cs.backgroundColor);
          var hasImg = bgi !== 'none';
          if (!hasImg && !(bl > 0.55)) continue;
          if (el.classList.contains('kdkit-band-dark')) break;
          el.classList.add('kdkit-band-dark');
          break;
        }
      }
    }
  }
  function sweepDoc(doc){
    var els = doc.querySelectorAll(SEL);
    var cap = Math.min(els.length, 1500);
    for (var i = 0; i < cap; i++) {
      var el = els[i];
      if (el.__kdkit_dark_done) continue;
      if (SKIP.test(el.tagName)) continue;
      var cs = getComputedStyle(el);
      // 渐变底（同步预习的学科 tab 条、很多卡片头）不能整块跳过，否则深色页面上留着一条白带。
      // 只把 **gradient** 换成深色渐变；`url(...)` 是真图片，一律不碰。
      var bgi = cs.backgroundImage || 'none';
      if (bgi !== 'none') {
        if (bgi.indexOf('gradient') === -1) continue;
        var gl = lum(cs.backgroundColor);
        if (gl >= 0 && gl < 0.55) { /* 已经是深色渐变 */ }
        else {
          el.style.setProperty('background-image',
            'linear-gradient(180deg, rgb(26,29,40), rgb(16,18,26))', 'important');
          el.__kdkit_dark_done = 1;
        }
        continue;
      }
      var bl = lum(cs.backgroundColor);
      var tl = lum(cs.color);
      var changed = false;
      if (bl > 0.55) {
        el.style.setProperty('background-color', bl > 0.85 ? SURFACE : CARD, 'important');
        changed = true;
      }
      if (tl >= 0 && tl < 0.5) {
        el.style.setProperty('color', tl > 0.25 ? MUTED : TEXT, 'important');
        changed = true;
      }
      if (changed) el.__kdkit_dark_done = 1;
    }
    // 伪元素（tab 条常用 ::before/::after 画白底）。伪元素没法直接改，
    // 只能给宿主加一个类，再用注入的样式表压掉。
    var all = doc.querySelectorAll('div,span,li,a,button,header,nav');
    var cap2 = Math.min(all.length, 1200);
    for (var j = 0; j < cap2; j++) {
      var e2 = all[j];
      if (e2.__kdkit_pseudo_done) continue;
      var hit = false;
      var pseudos = ['::before', '::after'];
      for (var p = 0; p < pseudos.length; p++) {
        var ps = getComputedStyle(e2, pseudos[p]);
        if (!ps || ps.content === 'none' || ps.content === 'normal') continue;
        if (lum(ps.backgroundColor) > 0.55) hit = true;
      }
      if (hit) {
        e2.classList.add('kdkit-pseudo-dark');
        e2.__kdkit_pseudo_done = 1;
      }
    }
  }
  sweep();
  var n = 0;
  var timer = setInterval(function(){ sweep(); if (++n >= 20) clearInterval(timer); }, 500);
  try {
    var st = document.createElement('style');
    st.id = '__kdkit_dark_style';
    st.textContent =
      '.kdkit-pseudo-dark::before,.kdkit-pseudo-dark::after{background-color:' + CARD + ' !important;' +
      'background-image:none !important;}' +
      '.kdkit-band-dark{background-color:' + CARD + ' !important;' +
      'background-image:linear-gradient(' + CARD + ',' + SURFACE + ') !important;}' +
      'html,body{background-color:' + SURFACE + ' !important;}';
    (document.head || document.documentElement).appendChild(st);
  } catch (e) {}
  try {
    new MutationObserver(function(){
      clearTimeout(window.__kdkit_dark_t);
      window.__kdkit_dark_t = setTimeout(sweep, 300);
    }).observe(document.documentElement, {childList: true, subtree: true});
  } catch (e) {}
})();
"""
}
