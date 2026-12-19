package dev.xalor.kdkit.features.host

import android.app.Activity
import android.content.Intent
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdConfigPush
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.Xp

/**
 * 接收设置应用推来的配置（**免 root 内置模式专用**，热开关）。
 *
 * 设置应用没有框架 binder 可用时，把开关打包成 JSON 塞进 `Intent` extra `kdkit_config`，
 * 直接拉起宿主的启动 Activity。这里钩 `Activity.onCreate` / `onNewIntent`：
 * 看到那个 extra 就落到宿主自己的 `SharedPreferences("kdkit_host")`，
 * 并把它从 `Intent` 里移除 —— 宿主读不到就当没传，去掉更干净。
 *
 * ### 为什么钩 `Activity.onCreate` 而不是只钩一个入口 Activity
 *
 * 内置模式里宿主可能从任意 Activity 被拉起（桌面图标、通知、`kdkit://` 路由）。
 * 钩基类能覆盖全部，且失败面小：回调只在 extra 存在时做事，其余情况原样返回。
 *
 * ### 边界
 *
 * - 只写本模块自己的键；不碰宿主任何业务字段；
 * - 不做任何 UI 操作；
 * - 宿主没装设置应用时这条通道自然静默（收不到 Intent），行为与以前一致。
 */
object ConfigReceiver : SwitchFeature(
    id = "config_receiver",
    title = "接收设置应用推送的开关",
    summary = "内置模式（免 root）下，设置应用把开关塞进 Intent 拉起宿主；这里落盘并移除该 extra",
    category = Category.HOST,
    defaultOn = true,
    hot = true,
) {
    override fun install() {
        var n = 0
        // 只钩**宿主自己的** Activity，不钩 `android.app.Activity` 基类。
        // 实测（5554，LSPatch 内置模式）钩基类会让宿主「failed to complete startup」被 AMS 杀掉：
        // 基类在 boot classpath 上，对它的方法做 inline hook 要连带 deopt，启动路径上代价极高。
        if (Xp.hook("com.kuaiduizuoye.scan.activity.init.InitActivity", "onCreate",
                android.os.Bundle::class.java, gate = id, onAfter = { p -> handle(p.thisObject as? Activity) })
        ) n++
        if (Xp.hook("com.kuaiduizuoye.scan.activity.main.activity.MainActivity", "onCreate",
                android.os.Bundle::class.java, gate = id, onAfter = { p -> handle(p.thisObject as? Activity) })
        ) n++
        KdLog.i("ConfigReceiver installed ($n hooks)")
    }

    private fun handle(a: Activity?) {
        val act = a ?: return
        if (dev.xalor.kdkit.util.RateLimit.firstN("config_receiver.enter", 5)) {
            KdLog.i("ConfigReceiver: activity ${act.javaClass.name} intent=${act.intent}")
        }
        val intent = runCatching { act.intent }.getOrNull() ?: return
        val json = runCatching { intent.getStringExtra(KdConfigPush.EXTRA) }.getOrNull()
            ?: runCatching { intent.extras?.getString(KdConfigPush.EXTRA) }.getOrNull()
            ?: return
        val n = KdConfigPush.applyJson(act, json)
        runCatching { intent.removeExtra(KdConfigPush.EXTRA) }
        KdConfig.invalidate()
        KdLog.i("ConfigReceiver: applied $n key(s) from settings app")
    }
}
