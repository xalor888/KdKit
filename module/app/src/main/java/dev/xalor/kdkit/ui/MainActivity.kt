package dev.xalor.kdkit.ui

import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdConfigBridge
import dev.xalor.kdkit.ui.theme.KdEngineTheme
import dev.xalor.kdkit.ui.theme.UiPrefs
import ui.feice.mochi.effect.overscroll.ProvideMochiOverscroll
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.utils.mochiEnableEdgeToEdge

/**
 * 唯一 Activity：路由（引导 / 设置 / 关于）+ 主题 + 系统栏适配。
 *
 * ### 状态栏 / 导航栏
 *
 * `mochiEnableEdgeToEdge()` 把内容铺到全屏（必须在 `super.onCreate` 之前），
 * 之后状态栏 / 导航栏图标明暗由最外层 `MochiTheme` 按 `colors.isDark` 自动写窗口 ——
 * 页面不再自己调 `WindowInsetsControllerCompat`，也不手写 `statusBarsPadding()`：
 * Mochi 的标题骨架和标签页骨架已经把安全区算进去了。
 *
 * ### 启动速度
 *
 * `onCreate` 里只做两件事：读主题偏好、装 Compose。发布器（要扫目录、读 XML、chmod）
 * 丢到后台线程，不挡首帧。
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        // 必须在 super.onCreate 之前：它要改 window 的 decorFitsSystemWindows
        mochiEnableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // KdConfig.attachApp 只读一个 SharedPreferences（快），留在 onCreate；
        // 发布器要扫目录 + 读写文件（慢），改成“首帧之后再起”，避免冷启动时和
        // Compose 首帧抢 CPU（2026-11-23 性能轮：原来只是另起线程，仍与首帧并行）。
        runCatching { KdConfig.attachApp(applicationContext) }
        // 从快对设置页「KdKit 模块设置」直接进来的用户要看的是开关，不是模块的新手引导。
        val fromHost = intent?.getBooleanExtra(dev.xalor.kdkit.features.host.SettingsEntry.EXTRA_FROM_HOST, false) == true
        if (fromHost) runCatching { UiPrefs.setOobeDone(applicationContext, true) }

        setContent {
            val ctx = LocalContext.current
            var mode by remember { mutableStateOf(UiPrefs.theme(ctx)) }
            var glass by remember { mutableStateOf(UiPrefs.glass(ctx)) }
            var engine by remember { mutableStateOf(UiPrefs.engine(ctx)) }
            var barStyle by remember { mutableStateOf(UiPrefs.barStyle(ctx)) }
            var oobeDone by remember { mutableStateOf(fromHost || UiPrefs.oobeDone(ctx)) }
            var about by remember { mutableStateOf(false) }
            // 三套引擎共用同一份开关状态：切引擎不丢当前值。
            var kdStates by remember {
                mutableStateOf(
                    dev.xalor.kdkit.features.FeatureRegistry.all.associate {
                        it.id to KdConfig.isOn(it.id, it.defaultOn)
                    },
                )
            }

            // 首帧完成后再上报 + 起发布器线程：logcat 里会出现
            //   Fully drawn dev.xalor.kdkit/.ui.MainActivity: +XXXms
            // 以及 [KdKit] first frame fully drawn in XXXms（进程启动到首帧全程）。
            val activity = this@MainActivity
            LaunchedEffect(Unit) {
                withFrameNanos { }
                activity.reportFullyDrawn()
                Log.i("KdKit", "first frame fully drawn in ${SystemClock.uptimeMillis() - Process.getStartUptimeMillis()}ms")
                Thread({
                    val t0 = SystemClock.elapsedRealtime()
                    runCatching { KdConfigBridge.startPublisher() }
                        .onFailure { Log.w("KdKit", "publisher failed", it) }
                    Log.i("KdKit", "publisher started in ${SystemClock.elapsedRealtime() - t0}ms")
                }, "kdkit-publisher").start()
            }

            KdEngineTheme(engine = engine, themeMode = mode, glass = glass) {
                // 关于页的返回**不在这里拦**：交给 AboutPage 的 predictiveBackLayer
                // （PredictiveBackHandler）。两者同时启用的话普通 BackHandler 会
                // 抢先消费手势，页面就不会跟手 —— 实测过。

                // 全局越界回弹（Cresto）：Mochi 的标题骨架自己也会建一份，这里保证自定义滚动容器也有
                ProvideMochiOverscroll {
                    // 根节点铺分组底色（浅灰 / 深黑），卡片才有"浮起来"的层次；
                    // 不能用纯白，否则白卡片叠白底、分组直接糊在一起。
                    Box(Modifier.fillMaxSize().background(MochiDefaults.groupedBackground())) {
                        when {
                            !oobeDone -> OobeFlow(onDone = { oobeDone = true })
                            about -> AboutPage(
                                modifier = Modifier.predictiveBackLayer(enabled = true) { about = false },
                                onBack = { about = false },
                                onReplayOobe = {
                                    UiPrefs.resetOobe(ctx)
                                    about = false
                                    oobeDone = false
                                },
                            )
                            engine == UiPrefs.ENGINE_MIUIX -> MiuixSettingsScreen(
                                mode = mode,
                                onSetTheme = { next -> UiPrefs.setTheme(ctx, next); mode = next },
                                engine = engine,
                                barStyle = barStyle,
                                onSetEngine = { UiPrefs.setEngine(ctx, it); engine = it },
                                onSetBar = { UiPrefs.setBarStyle(ctx, it); barStyle = it },
                                onOpenAbout = { about = true },
                                states = kdStates,
                                onSet = { id, on -> kdStates = kdStates + (id to on); KdConfig.setApp(ctx, id, on) },
                            )
                            engine == UiPrefs.ENGINE_M3 -> M3SettingsScreen(
                                mode = mode,
                                onSetTheme = { next -> UiPrefs.setTheme(ctx, next); mode = next },
                                engine = engine,
                                barStyle = barStyle,
                                onSetEngine = { UiPrefs.setEngine(ctx, it); engine = it },
                                onSetBar = { UiPrefs.setBarStyle(ctx, it); barStyle = it },
                                onOpenAbout = { about = true },
                                states = kdStates,
                                onSet = { id, on -> kdStates = kdStates + (id to on); KdConfig.setApp(ctx, id, on) },
                            )
                            else -> SettingsScreen(
                                mode = mode,
                                onSetTheme = { next ->
                                    UiPrefs.setTheme(ctx, next)
                                    mode = next
                                },
                                onOpenAbout = { about = true },
                                engine = engine,
                                barStyle = barStyle,
                                onSetEngine = { UiPrefs.setEngine(ctx, it); engine = it },
                                onSetBar = { UiPrefs.setBarStyle(ctx, it); barStyle = it },
                            )
                        }
                    }
                }
            }
        }
    }
}
