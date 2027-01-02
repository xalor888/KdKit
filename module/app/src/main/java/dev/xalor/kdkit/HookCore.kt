package dev.xalor.kdkit

import android.content.Context
import dev.xalor.kdkit.config.KdConfig
import android.os.SystemClock
import dev.xalor.kdkit.config.KdConfigBridge
import dev.xalor.kdkit.config.KdConfigPush
import dev.xalor.kdkit.features.FeatureRegistry
import dev.xalor.kdkit.util.Capture
import dev.xalor.kdkit.util.GatePolicy
import dev.xalor.kdkit.util.HookAudit
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.Xp
import java.util.concurrent.atomic.AtomicBoolean

/** Runs inside the hooked 快对 process. */
object HookCore {
    private val started = AtomicBoolean(false)

    fun start(hostClassLoader: ClassLoader, ctx: Context?, processName: String?) {
        if (!started.compareAndSet(false, true)) return
        // 装钩耗时：从 HookCore.start 进入到 ready 的毫秒数（2026-11-23 性能轮加的固定日志）。
        // 进程启动 → ready 的总耗时可从 logcat 的 Start proc / HookCore ready 两行时间戳相减。
        val installStartedAt = SystemClock.elapsedRealtime()
        Xp.classLoader = hostClassLoader

        // 顺序有意为之：
        // ① 版本守卫先写一行 —— 之后所有证据都挂在"哪个宿主版本"上；
        // ② 配置通道再装 —— 后面每个功能读开关都依赖它；
        // ③ 抓取文件头一行，把"这个进程从哪开始"标出来（轮转后仍可分段）；
        // ④ 开关热读 TTL 复位，保证读到的是当前发布文件而不是上一次进程的缓存。
        HostVersion.read(ctx)
        // 映射指纹：与"这一侧用的是哪个名字"（`HostMap.describe`）成对出现。
        // `mismatch>0` 说明表里的某条已经指向别的类 —— 比"类找不到"更危险，
        // 因为 `candidates()` 仍会返回一个能装上的名字。
        runCatching { KdLog.i(HostMap.auditFingerprints()) }
            .onFailure { KdLog.w("HostMap fp audit failed: $it") }
        // ③ 之前必须先灌「没配置时的缺省值」：热开关的 gate 在回调里问 GatePolicy，
        //   而它依赖 FeatureRegistry 的 defaultOn。漏了这一步就会退回"常量 true"的旧行为。
        GatePolicy.install(FeatureRegistry.all.associate { it.id to it.defaultOn })
        // 注：2026-11-02 曾在这里补过一段 `capture_max_mb` 的读取，**加错了** ——
        // 下面 `CaptureSettings.apply()` 早就在干这件事，而且位置在 `installHostReader()` 之后。
        // 我那段在它之前，`hostReader` 还是 null，读出来永远是空 ⇒ 既多余又静默无效。
        // 一条通道只能有一个所有者；这里保留 CaptureSettings，删掉重复实现。
        KdConfigPush.onConfigLoaded = {
            runCatching { android.os.Handler(android.os.Looper.getMainLooper()).post { afterConfigLoaded() } }
                .onFailure { KdLog.w("onConfigLoaded post failed: $it") }
        }
        KdConfigBridge.installHostReader()
        KdConfig.invalidate()
        // 把 capture_max_mb / capture_max_line_kb / log_level 应用到运行期
        // （此前这两个键只有字段没人填，属于"代码读、实际不生效"的悬空项）
        KdLog.i("CaptureSettings: " + dev.xalor.kdkit.config.CaptureSettings.apply())
        Capture.mark("HookCore start process=${processName ?: "?"}")
        KdLog.i("HookCore start: process=$processName classLoader=$hostClassLoader")

        for (f in FeatureRegistry.all) {
            try {
                f.enable()
            } catch (t: Throwable) {
                KdLog.e("enable failed: ${f.id}", t)
            }
        }

        // 装机自检：开启但没装上的功能必须点名（否则只看到 "ready"，实际少了一半）
        val expected = FeatureRegistry.all.filter { it.shouldRun() || it.hot }
        val notInstalled = expected.filter { !it.isInstalled }
        if (notInstalled.isNotEmpty()) {
            KdLog.w(
                "HookCore: ${notInstalled.size}/${expected.size} enabled features NOT installed: " +
                    notInstalled.joinToString(",") { it.id },
            )
        }
        // 热功能挂了 0 条钩子 = 这个开关永远不会起作用，同样必须点名
        val hotButHookless = expected.filter { it.hot && it.isInstalled }
            .filter { (HookAudit.perFeature()[it.id]?.first ?: 0) == 0 }
            // 纯注册型功能（只往 WebInjector 注册脚本）本来就没有自己的钩子
            .filter { it.id !in NO_HOOK_BY_DESIGN }
        if (hotButHookless.isNotEmpty()) {
            KdLog.w("HookCore: hot features with no hooks: " + hotButHookless.joinToString(",") { it.id })
        }

        // WebView plumbing is shared: scripts are registered by features above and injected by a
        // single set of WebView hooks.
        val n = dev.xalor.kdkit.features.web.WebInjector.install()
        KdLog.i("WebInjector installed ($n hooks)")

        // 一行「热开关的实际生效数」。
        //
        // 为什么必须有这一行：`feature on: <id>` 只表示**钩子装上了**（热功能恒装），
        // 不表示**开关是开的** —— `kit/scripts/feature_matrix.py` 的「当前」列正是读它，
        // 于是 24 个 defaultOn=false 的 hot 功能全被显示成 ON，看着像全开。
        // 这一行直接给可断言的数字：effective-on 应该 ≈ 默认开的 + prefs 里显式开的。
        logGates()

        // 一行结论：功能数 + 钩子台账（少挂了几条在这里直接可读，不必翻几千行日志）。
        // 注意保留**旧格式** `HookCore ready (N features)` —— kit/scripts/module_report.py 用
        // `HookCore ready \((\d+) features\)` 正则取功能数，改掉它会让报告静默变成 0 项。
        val installMs = SystemClock.elapsedRealtime() - installStartedAt
        KdLog.i("HookCore ready (${FeatureRegistry.all.size} features) in ${installMs}ms")
        Capture.mark("HookCore ready in ${installMs}ms")
        // `ready N/M`：N 是**真正装上**的功能数（`enable()` 成功），M 是本进程应跑的功能数。
        // 旧实现传的是 `expected.size` 两次，于是"3 个功能没装上"仍显示 `ready 47/47` ——
        // 这一行存在的意义就是暴露那个差值，不能再用"应该装"的数量冒充"装上"的数量。
        val installed = FeatureRegistry.all.count { it.isInstalled }
        val line = HookAudit.summaryLine(expected.size, installed)
        KdLog.i("HookCore audit: $line")
        Capture.mark("HookCore audit: $line")
        // 三态明细：一行 `HookCore runtime: id=ok/failed/skipped,...`，
        // 由 `kit/scripts/hook_matrix.py` 与静态门禁的 CALLERS 列合并成一张表。
        // 写在**同一处**（而不是让脚本去正则解析 `feature on:` 行），是因为
        // "装了几条 / 哪几条失败 / 是否整体回滚"只有 `HookAudit` 知道。
        val runtime = HookAudit.runtimeLine()
        KdLog.i(runtime)
        Capture.mark(runtime)
    }

    /**
     * 宿主 prefs / 推送的配置迟到时（async load），补一次非热开关的启停。
     * 热开关不用管：钩子常驻、回调按 gate 读最新配置。
     */
    fun afterConfigLoaded() {
        for (f in FeatureRegistry.all) {
            if (f.hot) continue
            val want = runCatching { f.shouldRun() }.getOrDefault(false)
            if (want && !f.isInstalled) {
                KdLog.i("config loaded: enabling late cold feature ${f.id}")
                runCatching { f.enable() }.onFailure { KdLog.w("enable late ${f.id} failed: $it") }
            } else if (!want && f.isInstalled) {
                KdLog.i("config loaded: disabling cold feature ${f.id}")
                f.disable()
            }
        }
        logGates()
    }

    /** 重新打印热开关实际生效数（配置迟到/推送后调用）。 */
    fun logGates() {
        val hot = FeatureRegistry.all.filter { it.hot }
        val on = hot.filter { KdConfig.isOn(it.id, GatePolicy.defaultFor(it.id)) }
        val offIds = hot.filterNot { KdConfig.isOn(it.id, GatePolicy.defaultFor(it.id)) }.map { it.id }
        KdLog.i("HookCore gates: hot=${hot.size} effective-on=${on.size} effective-off=${hot.size - on.size}")
        KdLog.d("HookCore gates off: ${offIds.joinToString(",")}")
        Capture.mark("HookCore gates hot=${hot.size} on=${on.size} off=${hot.size - on.size}")
    }

    /** 这些功能靠 WebInjector 注入脚本工作，自己没有钩子，"0 hooks" 是正确状态。 */
    private val NO_HOOK_BY_DESIGN = setOf("page_js", "pk_assist", "h5_debug", "web_request_log", "video_floating_off")

    /** 诊断页用：本进程的安装快照。 */
    fun snapshot(): List<Triple<String, Boolean, Pair<Int, Int>>> =
        FeatureRegistry.all.map { f ->
            Triple(f.id, f.isInstalled, HookAudit.perFeature()[f.id] ?: (0 to 0))
        }
}
