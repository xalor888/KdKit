package dev.xalor.kdkit.features.host

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdConfigBridge
import dev.xalor.kdkit.features.FeatureRegistry
import dev.xalor.kdkit.ui.Group
import dev.xalor.kdkit.ui.SettingsCopy
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.KdLog

/**
 * **内置设置页**：没有独立设置应用时，直接在宿主里弹一个原生设置界面。
 *
 * ## 为什么用原生 View 而不是 Compose
 *
 * 试过 Compose，两条路都不行：
 *  * `Dialog` + `ComposeView` —— 弹出来了但全黑。手工挂 Lifecycle / SavedState /
 *    ViewModel 三个 owner 也没用。
 *  * 往宿主 `decorView` 盖一层 `ComposeView` —— `IllegalStateException:
 *    ViewTreeLifecycleOwner not found from DecorView`。宿主的 Activity 是普通
 *    `Activity`（不是 `ComponentActivity`），Compose 的 owner 链天然不完整。
 *
 * 所以改用**纯原生 View**：`AlertDialog` + 一列 `CheckBox`。零依赖、零生命周期
 * 要求，在任何 Activity 上都能弹。
 *
 * ## 能力
 *
 * * 列出全部 54 个功能，按 5 个分组折叠展示
 * * 点一下即时生效（大部分是热开关）
 * * 底部「恢复推荐配置」一键重置
 *
 * ## 限制
 *
 * 界面比独立设置应用朴素（没有图标、没有详情页、没有引擎切换）。
 * 装了独立 APK 的用户走的还是那条路，这里是**没有第二个包时的兜底**。
 */
object InAppSettings {

    private const val TAG = "KdKitSettings"

    @Volatile
    private var showing = false

    /** 在宿主里弹出设置界面。返回是否成功。 */
    fun show(ctx: Context): Boolean {
        if (showing) {
            KdLog.i("$TAG: 已经开着")
            return true
        }
        val act = findActivity(ctx) ?: run {
            KdLog.w("$TAG: 找不到 Activity")
            return false
        }
        return runCatching {
            showing = true
            // **必须给 Dialog 一个不透明背景**。
            // 实测：默认主题在宿主 WebView 页面上会透出下层内容，
            // 文字和网页混在一起看不清。这里强制白底。
            val dialog = AlertDialog.Builder(act, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("KdKit ${moduleVersion(act)}")
                .setView(buildContent(act))
                .setNegativeButton("关闭") { _, _ -> }
                .setNeutralButton("恢复推荐配置") { _, _ -> applyRecommended(act) }
                .setOnDismissListener {
                    showing = false
                    KdLog.i("$TAG: 关闭")
                }
                .create()
            dialog.show()
            // 窗口和内容都强制不透明
            dialog.window?.setBackgroundDrawable(
                android.graphics.drawable.ColorDrawable(0xFFFFFFFF.toInt()),
            )
            (dialog.window?.decorView as? ViewGroup)?.setBackgroundColor(0xFFFFFFFF.toInt())
            KdLog.i("$TAG: 内置设置页已弹出（原生 View）")
            Capture.mark("SETTINGS in-app dialog shown (native)")
            true
        }.onFailure {
            showing = false
            KdLog.w("$TAG: 弹出失败 ${it.javaClass.simpleName}: ${it.message}")
            Capture.append("SETTINGS in-app failed: ${it.message}")
        }.getOrDefault(false)
    }

    // ---------------------------------------------------------------------
    // 界面
    // ---------------------------------------------------------------------
    private fun buildContent(ctx: Context): View {
        val dp = { v: Int -> TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt() }

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }

        // 顶部说明
        root.addView(TextView(ctx).apply {
            text = "改动即时生效。部分功能需要重开快对。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFF666666.toInt())
            setPadding(0, 0, 0, dp(8))
        })

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        // 按分组渲染
        val byGroup = FeatureRegistry.all.groupBy { SettingsCopy.groupOf(it.id) }
        for (group in Group.entries) {
            val features = byGroup[group] ?: continue
            if (features.isEmpty()) continue

            list.addView(TextView(ctx).apply {
                text = "${group.label}（${features.size}）"
                setTypeface(null, Typeface.BOLD)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(0xFF4A90D9.toInt())
                setPadding(0, dp(12), 0, dp(4))
            })

            for (f in features) {
                val copy = SettingsCopy.of(f.id)
                val cb = CheckBox(ctx).apply {
                    text = copy?.label ?: f.title
                    isChecked = KdConfig.isOn(f.id, f.defaultOn)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setPadding(dp(4), dp(2), 0, dp(2))
                    setOnCheckedChangeListener(object : CompoundButton.OnCheckedChangeListener {
                        override fun onCheckedChanged(cb: CompoundButton, v: Boolean) {
                            val ok = runCatching { setFeature(ctx, f.id, v) }.getOrDefault(false)
                            if (ok) {
                                Capture.append("SETTINGS toggle ${f.id}=$v")
                                KdLog.i("$TAG: ${f.id} -> $v")
                            } else {
                                KdLog.w("$TAG: 写 ${f.id} 失败，回滚勾选状态")
                                cb.setOnCheckedChangeListener(null)
                                cb.isChecked = !v
                                cb.setOnCheckedChangeListener(this)
                            }
                        }
                    })
                }
                list.addView(cb)
                // 副标题：说明这个功能干什么
                copy?.blurb?.takeIf { it.isNotBlank() }?.let { b ->
                    list.addView(TextView(ctx).apply {
                        text = b
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setTextColor(0xFF777777.toInt())
                        setPadding(dp(36), 0, 0, dp(6))
                    })
                }
            }
        }

        scroll.addView(list)
        root.addView(scroll)
        return root
    }

    /**
     * 写一个开关到当前宿主真正读取的配置源：内置模式写当前实例自己的 `kdkit_host`，
     * 框架模式写 remote prefs。失败返回 false，由调用方回滚勾选状态。
     */
    private fun setFeature(ctx: Context, id: String, on: Boolean): Boolean =
        KdConfigBridge.writeValues(ctx, mapOf(id to on))

    /** 一键恢复推荐配置（与独立设置页的「推荐配置」同一集合：非诊断组全开）。 */
    private fun applyRecommended(ctx: Context) {
        runCatching {
            val values = FeatureRegistry.all.associate { f ->
                f.id to (f.id in SettingsCopy.recommendedOn)
            }
            if (KdConfigBridge.writeValues(ctx, values)) {
                Capture.append("SETTINGS applied recommended config")
                KdLog.i("$TAG: 已恢复推荐配置")
            } else {
                KdLog.w("$TAG: 恢复推荐配置写入失败")
            }
        }.onFailure { KdLog.w("$TAG: 恢复失败 ${it.message}") }
    }

    // ---------------------------------------------------------------------
    // 工具
    // ---------------------------------------------------------------------
    fun showFrom(ctx: Context?): Boolean {
        if (ctx == null) return false
        return show(ctx)
    }

    private fun findActivity(ctx: Context?): android.app.Activity? {
        var c = ctx
        var guard = 0
        while (c != null && guard++ < 8) {
            if (c is android.app.Activity) return c
            c = (c as? android.content.ContextWrapper)?.baseContext
        }
        return null
    }

    /**
     * 模块版本 —— 用编译期的 [dev.xalor.kdkit.BuildConfig.VERSION_NAME]。
     *
     * 不能 `getPackageInfo("io.github.xalor888.kdkit")`：单包模式下那个包**不存在**
     * （模块是被 LSPatch 内嵌的），会 NameNotFound 然后走 fallback，显示陈旧版本号。
     * 也不能 `getPackageInfo(ctx.packageName)` —— 那是快对的包名，给的是 7.13.2。
     */
    private fun moduleVersion(ctx: Context): String = dev.xalor.kdkit.BuildConfig.VERSION_NAME
}
