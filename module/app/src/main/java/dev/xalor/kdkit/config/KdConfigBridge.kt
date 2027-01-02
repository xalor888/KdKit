package dev.xalor.kdkit.config

import android.content.SharedPreferences
import dev.xalor.kdkit.hook.Hooks
import dev.xalor.kdkit.util.KdLog
import io.github.libxposed.service.RemotePreferences
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

/**
 * 配置通道（**现代 libxposed**）。
 *
 * ## 两条路，各管一侧
 *
 * | 进程 | 谁写 / 谁读 | 机制 |
 * |---|---|---|
 * | 快对（宿主） | 读 | `XposedInterface.getRemotePreferences("kdkit")` —— 框架用 Binder 从守护进程取 |
 * | 本模块（设置应用） | 写 | `XposedServiceHelper` 拿到 `XposedService`，再 `getRemotePreferences("kdkit").edit()` |
 *
 * 两者操作的是**同一份**由框架持有的 key-value（LSPosed 存在 `modules_config.db`，Vector 存在
 * 自己的 `PreferenceStore`），所以不需要发布文件、chmod、mtime 轮询，也不依赖
 * `xposedsharedprefs` 这个 legacy 开关 —— 那套东西在模块被判定为现代模块后本来就不会启用。
 *
 * ## 为什么设置侧必须走 `XposedServiceHelper`
 *
 * 设置应用自己的 `SharedPreferences` 在 `/data/data/io.github.xalor888.kdkit/shared_prefs/`，宿主是另一个
 * uid、另一个 mount namespace，**永远读不到**。唯一被框架允许的跨进程通道就是
 * `IXposedService.requestRemotePreferences / updateRemotePreferences`。libxposed 把它封装成
 * `io.github.libxposed.service.RemotePreferences`，编辑器 `commit()/apply()` 直接走 Binder。
 *
 * 服务 binder 由守护进程在模块 uid 启动时通过 `io.github.xalor888.kdkit.XposedService` provider 主动
 * 推过来（libxposed 的 `service` AAR 负责注册 provider 与 `XposedServiceHelper.onBinderReceived`），
 * 所以这里只需要注册监听，不需要自己 bind。
 *
 * ## 失败时怎么办
 *
 * 拿不到服务（框架太旧 / provider 没起来）时**不抛**：设置页仍可编辑本地 prefs，只是宿主读不到
 * 改动；[isReady] 给 UI 用来提示"远程通道未就绪"。
 */
object KdConfigBridge {

    /** 框架侧配置分组名，与 [KdConfig.PREFS_NAME] 一致。 */
    private const val GROUP = KdConfig.PREFS_NAME

    /** 设置应用侧拿到的远程 store（null = 服务还没绑上）。 */
    @Volatile
    private var writer: SharedPreferences? = null

    /** 已绑定的框架服务（诊断用；重绑时替换）。 */
    @Volatile
    private var service: XposedService? = null

    @Volatile
    private var listenerRegistered = false

    /** 绑定失败 / 尚未绑定的原因，给设置页显示。 */
    @Volatile
    var lastError: String? = null
        private set

    /**
     * 宿主进程当前配置通道（由 [installHostReader] 在 `HookCore.start()` 里判定）。
     *
     * 设置入口与内置设置页都读它：内置注入模式固定走宿主内设置页、写当前实例的 prefs；
     * 框架模式才允许跳独立设置应用 / 写 remote prefs。
     */
    @Volatile
    var channel: ConfigChannel = ConfigChannel.EMBEDDED_LOCAL
        private set

    /** 当前宿主是否免 root / 内置注入（没有框架守护进程的远程配置通道）。 */
    fun isEmbeddedLocal(): Boolean = channel == ConfigChannel.EMBEDDED_LOCAL

    /**
     * 远程通道状态变化的通知（设置页健康卡用）。
     *
     * 为什么需要：服务 binder 是**异步**推过来的，而健康卡在首次组合时就算完了 ——
     * 冷启动必然读到 `writer == null`，于是明明几毫秒后绑定成功，界面仍停在
     * 「配置通道待检查」（2026-11-29 真机复现：`publisher: 已镜像 42 项` 与
     * 「远程配置 0 项」同时存在）。这里在绑定/断开时发一次事件，让 UI 重算。
     *
     * 在 UI 线程上派发；监听器里只做轻量读取，不要在这里做 I/O。
     */
    private val stateListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun addStateListener(l: () -> Unit) { stateListeners.addIfAbsent(l) }
    fun removeStateListener(l: () -> Unit) { stateListeners.remove(l) }

    private fun notifyStateChanged() {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        for (l in stateListeners) main.post { runCatching { l() } }
    }

    /** 远程写通道是否可用。 */
    fun isReady(): Boolean = writer != null

    /** 当前框架名/版本（诊断页显示），未绑定时为 null。 */
    fun frameworkLine(): String? = service?.let {
        runCatching { "${it.frameworkName} ${it.frameworkVersion} (api ${it.apiVersion})" }.getOrNull()
    }

    /**
     * 宿主进程：把 `getRemotePreferences()` 接成 [KdConfig] 的读取端。
     *
     * 必须在 `HookCore.start()` 里、各功能 `enable()` 之前调用 —— 功能的 gate 在回调里读
     * [KdConfig.isOn]，通道没装就会一路回落到 `defaultOn`。
     */
    fun installHostReader() {
        val framework = runCatching { Hooks.iface?.frameworkName }.getOrNull()
        val detected = ConfigMode.channelFor(framework)
        if (detected == ConfigChannel.FRAMEWORK_REMOTE) {
            val remote = runCatching {
                Hooks.iface?.getRemotePreferences(GROUP)
            }.getOrElse {
                lastError = "getRemotePreferences failed: $it"
                null
            }
            if (remote != null) {
                channel = ConfigChannel.FRAMEWORK_REMOTE
                // 即使是空表也要装 remote reader：root 模式第一次启动时还没人在设置应用里拨过开关，
                // 旧实现看到空表就永久退回宿主本地 prefs，之后独立设置应用写框架 store 宿主也读不到。
                installFrom(remote)
                KdLog.i("[KdKit] config channel=FRAMEWORK_REMOTE (framework=$framework) prefs=${remote.all.size} key(s)")
                return
            }
            KdLog.w("[KdKit] 远程配置不可用（${lastError ?: "framework returned null"}），回退内置本地配置")
        } else {
            // LSPatch 内嵌 / Zygisk：框架侧没有守护进程（LSPatch 的 remote prefs 返回空表，
            // ZygiskXposed 返回 EmptyPrefs），配置只能走宿主自己的 kdkit_host。
            KdLog.i("[KdKit] config channel=EMBEDDED_LOCAL (framework=$framework)")
        }
        channel = ConfigChannel.EMBEDDED_LOCAL
        KdConfigPush.installReader()
    }

    /**
     * 宿主内设置页写开关：写到当前进程**真正读取**的那一份配置。
     *
     *  * [ConfigChannel.EMBEDDED_LOCAL]：宿主自己的 `kdkit_host` + 内存 reader
     *    （`KdConfigPush.setValuesInHost` 用传入的 Activity Context，双开/分身各写各的数据目录）；
     *  * [ConfigChannel.FRAMEWORK_REMOTE]：框架 remote prefs，与独立设置应用共用同一份。
     *
     * 返回 false 表示没有落盘，调用方不要假装已生效。
     */
    fun writeValues(ctx: android.content.Context, values: Map<String, Boolean>): Boolean {
        if (values.isEmpty()) return false
        if (channel == ConfigChannel.FRAMEWORK_REMOTE) {
            val remote = runCatching { Hooks.iface?.getRemotePreferences(GROUP) }.getOrNull()
            if (remote == null) {
                KdLog.w("[KdKit] remote write skipped: no remote prefs")
                return false
            }
            return runCatching {
                val ed = remote.edit()
                for ((k, v) in values) ed.putBoolean(k, v)
                if (!ed.commit()) {
                    KdLog.w("[KdKit] remote write commit() returned false")
                    false
                } else {
                    KdConfig.invalidate()
                    KdLog.i("[KdKit] remote config set: ${values.size} key(s) (in-app)")
                    true
                }
            }.onFailure { KdLog.w("[KdKit] remote config set failed: $it") }.getOrDefault(false)
        }
        return KdConfigPush.setValuesInHost(ctx, values) == values.size
    }

    private fun installFrom(prefs: SharedPreferences) {
        KdConfig.hostReader = { id ->
            try {
                if (prefs.contains(id)) prefs.getBoolean(id, true) else null
            } catch (t: Throwable) {
                null
            }
        }
        KdConfig.hostStringReader = { id ->
            try {
                prefs.getString(id, null)
            } catch (t: Throwable) {
                null
            }
        }
        // 强引用持有监听器（SharedPreferences 只存弱引用），远端写进来时立即失效 TTL 缓存。
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> KdConfig.invalidate() }
        remoteListener = l
        runCatching { prefs.registerOnSharedPreferenceChangeListener(l) }
    }

    @Volatile
    private var remoteListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /**
     * 设置应用进程：注册 libxposed 服务监听，拿到服务后把本地 prefs **镜像**过去。
     *
     * 幂等：`MainActivity` 与框架注入的 `Application.onCreate` 都会调，重复调用只注册一次监听、
     * 只挂一次本地变更监听。
     */
    fun startPublisher() {
        registerServiceListener()
        val w = writer
        if (w == null) {
            // 内置模式（没有框架守护进程）：仍要挂上本地监听，否则拨开关没人推给宿主。
            currentApplication()?.let { app ->
                attachLocalListener(app.getSharedPreferences(GROUP, android.content.Context.MODE_PRIVATE))
            }
            KdLog.i("[KdKit] publisher: 等待 libxposed 服务绑定")
            return
        }
        mirrorOnce(w)
    }

    private fun registerServiceListener() {
        if (listenerRegistered) return
        synchronized(this) {
            if (listenerRegistered) return
            listenerRegistered = true
            runCatching {
                XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                    override fun onServiceBind(svc: XposedService) {
                        service = svc
                        lastError = null
                        val remote = runCatching { svc.getRemotePreferences(GROUP) }
                            .onFailure { lastError = "getRemotePreferences: $it" }
                            .getOrNull()
                        if (remote == null) {
                            KdLog.w("[KdKit] publisher: 服务已绑定但取不到远程 prefs（$lastError）")
                            notifyStateChanged()
                            return
                        }
                        writer = remote
                        KdLog.i("[KdKit] publisher: libxposed 服务已绑定 —— ${frameworkLine()}")
                        mirrorOnce(remote)
                        notifyStateChanged()
                    }

                    override fun onServiceDied(svc: XposedService) {
                        if (service === svc) {
                            service = null
                            writer = null
                        }
                        lastError = "framework service died"
                        KdLog.w("[KdKit] publisher: libxposed 服务断开")
                        notifyStateChanged()
                    }
                })
            }.onFailure {
                listenerRegistered = false
                lastError = "registerListener: $it"
                KdLog.w("[KdKit] publisher: 注册服务监听失败（$it）")
            }
        }
    }

    /**
     * 把设置应用当前的 prefs 全量镜像到框架 store，并挂上变更监听保持同步。
     *
     * 方向只有一个：**本地 → 远程**。远程是宿主的读取源，不做反向回写 —— 反向会把"宿主读到
     * 的旧值"当成用户选择重新写回，掩盖真正的配置丢失。
     */
    private fun mirrorOnce(remote: SharedPreferences) {
        val app = currentApplication()
        if (app == null) {
            KdLog.i("[KdKit] publisher: 还没有 Application，稍后重试")
            return
        }
        val local = app.getSharedPreferences(GROUP, android.content.Context.MODE_PRIVATE)
        pushAll(local, remote)
        attachLocalListener(local)
        KdLog.i("[KdKit] publisher: 已镜像 ${local.all.size} 项到框架 store")
        notifyStateChanged()
    }

    @Volatile
    private var localListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private fun attachLocalListener(local: SharedPreferences) {
        if (localListener != null) return
        // SharedPreferences 对监听器只存弱引用，必须用字段强引用持有（2026-11-02 审查 D3）。
        val l = SharedPreferences.OnSharedPreferenceChangeListener { p, _ ->
            val r = writer
            if (r == null) {
                // 内置模式（LSPatch / Zygisk）：**不再发 Intent 拉起快对**。
                // 旧做法 startActivity 拉起的是本用户（user 0 主空间）的宿主，把用户从设置页拽回快对，
                // 且对双开/数据独立分身完全无效。现在宿主进程自己每 1.5s 拉一次本用户的
                // KdConfigProvider（见 KdConfigPush.startProviderPolling），拨完留在设置页 1~2 秒生效。
                if (dev.xalor.kdkit.util.RateLimit.every("kdkit_provider_ready", 30_000)) {
                    KdLog.i("[KdKit] publisher: 开关已写入本地，宿主通过 Provider 拉取（约 1~2 秒生效）")
                }
                return@OnSharedPreferenceChangeListener
            }
            runCatching { pushAll(p, r) }
                .onFailure { KdLog.w("[KdKit] publisher: 同步失败（$it）") }
        }
        localListener = l
        local.registerOnSharedPreferenceChangeListener(l)
    }

    /** 全量覆盖：远程有的、本地没有的键要删掉，否则"关掉某个开关"在宿主看来只是"没改过"。 */
    private fun pushAll(local: SharedPreferences, remote: SharedPreferences) {
        val want = local.all.filterKeys { !it.startsWith("_") }
        val have = remote.all.keys
        val ed = remote.edit()
        for (k in have) if (k !in want) ed.remove(k)
        for ((k, v) in want) {
            when (v) {
                is Boolean -> ed.putBoolean(k, v)
                is String -> ed.putString(k, v)
                is Int -> ed.putInt(k, v)
                is Long -> ed.putLong(k, v)
                is Float -> ed.putFloat(k, v)
                is Set<*> -> {
                    @Suppress("UNCHECKED_CAST")
                    ed.putStringSet(k, v.filterIsInstance<String>().toSet())
                }
                else -> KdLog.w("[KdKit] publisher: 跳过不支持的类型 $k=${v?.javaClass?.name}")
            }
        }
        if (!ed.commit()) {
            KdLog.w("[KdKit] publisher: commit() 返回 false")
        }
    }

    /** 设置页"立即同步"用：强制把本地 prefs 推一次。 */
    fun syncNow(): Boolean {
        val r = writer ?: run {
            startPublisher()
            // 内置模式没有框架 writer：宿主通过 Provider 自动拉取本地 prefs；
            // 这里轻量触达一次 Provider 确认可读，**不再拉起快对 Activity**。
            val ctx = currentApplication()
            if (ctx != null) {
                runCatching {
                    ctx.contentResolver.call(
                        android.net.Uri.parse(KdConfigPush.PROVIDER_URI), "keys", null, null,
                    )
                }
            }
            KdLog.i("[KdKit] publisher: 本地配置已由宿主 Provider 通道同步")
            return true
        }
        val app = currentApplication() ?: return false
        val local = app.getSharedPreferences(GROUP, android.content.Context.MODE_PRIVATE)
        return runCatching { pushAll(local, r); true }
            .onFailure { lastError = "syncNow: $it"; KdLog.w("[KdKit] publisher: syncNow 失败（$it）") }
            .getOrDefault(false)
    }

    /** 诊断：远程 store 里当前有多少键（未绑定返回 -1）。 */
    fun remoteSize(): Int = runCatching { writer?.all?.size ?: -1 }.getOrDefault(-1)

}

/**
 * 当前进程的 Application。
 *
 * 设置应用里直接可用；被框架注入到模块进程时 `onCreate` 可能还没跑完，返回 null 让调用方稍后重试。
 */
private fun currentApplication(): android.app.Application? = runCatching {
    Class.forName("android.app.ActivityThread")
        .getMethod("currentApplication")
        .invoke(null) as? android.app.Application
}.getOrNull()

/**
 * 宿主进程里的 Context，不依赖 `Application` 是否已经建好。
 *
 * `currentApplication()` 在 `onPackageLoaded` 阶段恒为 null；`getSystemContext()` 在
 * `ActivityThread` 构造完就可用，读 `SharedPreferences` 不需要它代表宿主包名。
 */
/** 宿主进程的 Application（可能为 null：`onPackageLoaded` 早于 `Application` 创建）。 */
internal fun appContext(): android.content.Context? = currentApplication()

internal fun hostContextPublic(): android.content.Context? = hostContext()

private fun hostContext(): android.content.Context? = runCatching {
    val at = Class.forName("android.app.ActivityThread")
        .getMethod("currentActivityThread").invoke(null) ?: return@runCatching null
    at.javaClass.getMethod("getSystemContext").invoke(at) as? android.content.Context
}.getOrNull()
