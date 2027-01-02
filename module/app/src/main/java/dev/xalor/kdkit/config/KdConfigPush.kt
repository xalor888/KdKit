package dev.xalor.kdkit.config

import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.xalor.kdkit.util.KdLog
import org.json.JSONObject

/**
 * 免 root 内置模块的配置**下行通道**。
 *
 * ### 为什么不用 ContentProvider
 *
 * 试过：设置应用导出 `content://io.github.xalor888.kdkit.config/config`，宿主进程去 query。
 * 实测在宿主进程里**拿不到能代表宿主的 Context**（`onPackageLoaded` 阶段 `currentApplication()`
 * 还是 null，`ActivityThread.getSystemContext()` 的包名是 `android`），AMS 直接拒：
 *
 * ```
 * SecurityException: Given calling package android does not match caller's uid 10214
 * ```
 *
 * 所以换一条只依赖**导出组件**的路：设置应用把配置塞进 Intent extra，直接拉起宿主已经导出的
 * 启动 Activity。宿主侧由模块钩 `Activity.onCreate` 读一次 extra，落到宿主自己的
 * `SharedPreferences("kdkit_host")` 里 —— 之后所有开关都从那份本地文件读，不再跨进程。
 *
 * ### 边界
 *
 * - 只传本模块自己的布尔/字符串开关，不含任何用户数据；
 * - 宿主被拉起时是**冷启动/回前台**，不会替用户点任何界面；
 * - 携带 `kdkit_config` extra 的 Intent 会被模块消费并从宿主 `Intent` 里移除，避免宿主自己
 *   把它当业务参数（宿主读不到就当没有，实测无副作用，但去掉更稳）。
 */
object KdConfigPush {

    const val EXTRA = "kdkit_config"
    const val HOST_PREFS = "kdkit_host"
    const val PROVIDER_URI = "content://${KdConfig.MODULE_PKG}.config/config"

    /** 配置已从宿主 prefs / 推送落到内存后回调（由 HookCore 注册，用来补装非热开关）。 */
    @Volatile
    var onConfigLoaded: (() -> Unit)? = null

    /** 把当前本地配置打包成 JSON 并推给宿主。返回是否成功发起。 */
    fun push(ctx: Context): Boolean = runCatching {
        val local = ctx.getSharedPreferences(KdConfig.PREFS_NAME, Context.MODE_PRIVATE).all
        val o = JSONObject()
        for ((k, v) in local) {
            if (k.startsWith("_")) continue
            when (v) {
                is Boolean -> o.put(k, v)
                is String -> o.put(k, v)
                else -> Unit
            }
        }
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(KdConfig.TARGET_PKG, "com.kuaiduizuoye.scan.AliasActivityDefault")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA, o.toString())
            .setData(Uri.parse("kdkit://push/${System.currentTimeMillis()}"))
        ctx.startActivity(intent)
        KdLog.i("[KdKit] pushed ${o.length()} keys to host")
        true
    }.onFailure { KdLog.w("[KdKit] push failed: $it") }.getOrDefault(false)

    /**
     * 宿主侧：先装一个**内存** reader，再异步把 JSON 落到宿主自己的 prefs。
     *
     * 启动路径上不做任何 I/O —— 7.13.2 + LSPatch 实测：`onPackageLoaded` 里读 prefs
     * 会把主线程拖到 AMS 判 `failed to complete startup`。所以这里只登记 reader，
     * 值从内存里的 map 出；落盘交给 `ConfigReceiver` 在 Activity.onCreate 里做。
     */
    @Volatile
    private var mem: Map<String, Any> = emptyMap()
    /** 宿主自己的 `kdkit_host` 里的值（兜底与冷启动来源）。 */
    @Volatile
    private var hostPrefsMap: Map<String, Any> = emptyMap()
    /** 独立设置应用 `KdConfigProvider` 拉来的值（用户最近在这个用户/分身里拨过的开关优先）。 */
    @Volatile
    private var providerMap: Map<String, Any> = emptyMap()
    private val mapLock = Any()
    private val loading = java.util.concurrent.atomic.AtomicBoolean(false)
    private val providerPolling = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun rebuildMemLocked() {
        mem = hostPrefsMap + providerMap
    }

    /** 把 prefs 里的值并进内存（后台线程调）。 */
    fun mergeFromPrefs(m: Map<String, Any>) {
        synchronized(mapLock) {
            hostPrefsMap = hostPrefsMap + m
            rebuildMemLocked()
        }
        installReaderOnly()
        dev.xalor.kdkit.config.KdConfig.invalidate()
        notifyConfigLoaded()
    }

    private fun notifyConfigLoaded() {
        runCatching { onConfigLoaded?.invoke() }
            .onFailure { KdLog.w("[KdKit] config-loaded callback failed: $it") }
    }

    private fun installReaderOnly() {
        dev.xalor.kdkit.config.KdConfig.hostReader = { id ->
            val v = mem[id]
            if (v is Boolean) v else null
        }
        dev.xalor.kdkit.config.KdConfig.hostStringReader = { id -> mem[id] as? String }
    }

    fun installReader() {
        // 启动时先给一个空 reader（值由推送填），再在**后台线程**从宿主 prefs 补读上次推送的结果。
        // 不能同步读：`onPackageLoaded` 阶段的主线程 I/O 会让 AMS 判 `failed to complete startup`
        // （7.13.2 + LSPatch 实测 ANR，trace 指到配置读取）。
        loadFromPrefsAsync()
        startProviderPolling()
        dev.xalor.kdkit.config.KdConfig.hostReader = { id ->
            val v = mem[id]
            when (v) {
                is Boolean -> v
                null -> null
                else -> null
            }
        }
        dev.xalor.kdkit.config.KdConfig.hostStringReader = { id -> mem[id] as? String }
    }

    /** 把一份 JSON 同时写进内存与宿主 prefs，并让 [dev.xalor.kdkit.config.KdConfig] 立刻重读。 */
    fun applyJson(ctx: android.content.Context?, json: String): Int {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return 0
        val map = HashMap<String, Any>()
        for (k in o.keys()) {
            when (val v = o.get(k)) {
                is Boolean -> map[k] = v
                is String -> map[k] = v
                else -> Unit
            }
        }
        synchronized(mapLock) {
            hostPrefsMap = hostPrefsMap + map
            rebuildMemLocked()
        }
        installReaderOnly()
        dev.xalor.kdkit.config.KdConfig.invalidate()
        if (ctx != null) applyInHost(ctx, json)
        KdLog.i("[KdKit] config applied from push: ${map.size} key(s)")
        notifyConfigLoaded()
        return map.size
    }

    /** 宿主侧：把收到的 JSON 落到宿主自己的 prefs。 */
    fun applyInHost(ctx: Context, json: String): Int = runCatching {
        val o = JSONObject(json)
        val ed = ctx.getSharedPreferences(HOST_PREFS, Context.MODE_PRIVATE).edit()
        var n = 0
        for (k in o.keys()) {
            when (val v = o.get(k)) {
                is Boolean -> { ed.putBoolean(k, v); n++ }
                is String -> { ed.putString(k, v); n++ }
                else -> Unit
            }
        }
        ed.commit()
        KdLog.i("[KdKit] host config applied: $n key(s)")
        n
    }.onFailure { KdLog.w("[KdKit] host config apply failed: $it") }.getOrDefault(0)

    /**
     * 单包（内置设置页）写开关：直接写宿主自己的 `kdkit_host`（冷启动读的那份）
     * 并同步内存 reader。旧实现只写 `KdConfig.setApp` 的 `kdkit` 文件，导致重启后丢失。
     */
    fun setValuesInHost(ctx: Context, values: Map<String, Boolean>): Int = runCatching {
        if (values.isEmpty()) return@runCatching 0
        val ed = ctx.getSharedPreferences(HOST_PREFS, Context.MODE_PRIVATE).edit()
        for ((k, v) in values) ed.putBoolean(k, v)
        if (!ed.commit()) {
            KdLog.w("[KdKit] host config set: commit() returned false")
            return@runCatching 0
        }
        synchronized(mapLock) {
            hostPrefsMap = hostPrefsMap + values
            rebuildMemLocked()
        }
        installReaderOnly()
        // 同步写一份到独立设置应用的 Provider，避免下次轮询把内置页刚改的值盖回旧值。
        // 独立应用没装时 runCatching 静默跳过，只写宿主自己的 `kdkit_host`。
        syncValuesToProvider(ctx, values)
        KdConfig.invalidate()
        KdLog.i("[KdKit] host config set: ${values.size} key(s)")
        notifyConfigLoaded()
        values.size
    }.onFailure { KdLog.w("[KdKit] host config set failed: $it") }.getOrDefault(0)

    /** 把宿主内置页的修改同步给独立设置应用的 Provider（没装独立应用时安全失败）。 */
    private fun syncValuesToProvider(ctx: Context, values: Map<String, Boolean>) {
        runCatching {
            val json = JSONObject()
            for ((k, v) in values) json.put(k, v)
            ctx.contentResolver.call(
                android.net.Uri.parse(PROVIDER_URI),
                "set",
                null,
                android.os.Bundle().apply { putString("json", json.toString()) },
            )
        }
    }

    /**
     * 内置模式（LSPatch / Zygisk）下后台轮询独立设置应用的 `KdConfigProvider`。
     *
     * 为什么改成**宿主主动拉**而不是"设置应用发 Intent 拉起宿主"：
     * 设置应用发 Intent 只能拉起**它所在用户**的宿主（通常 user 0 主空间），双开/分身数据独立时
     * 真正被使用的宿主在另一个用户/分身实例里，永远收不到推送（这正是用户反馈
     * "在双应用独立的情况下设置模块的应用毫无作用"的根因）。
     *
     * 改成每个宿主进程都用**自己的 Context** 去 query 本用户下的 Provider：
     *  * 分身用户里装了独立 KdKit ⇒ 拉到分身用户 KdKit 的配置，只影响这个分身实例；
     *  * 内置页刚写的值已先同步进 Provider（见 [syncValuesToProvider]），两边不会互盖；
     *  * 独立 KdKit 没装时 query 抛异常被吞掉，按 3 秒慢重试，不影响纯单包使用。
     *
     * 拉到的差异同时落一份到 `kdkit_host`，这样下次冷启动后台线程还没拉到 Provider 时
     * 也能先从宿主 prefs 恢复到上次值。
     */
    private fun startProviderPolling() {
        if (!providerPolling.compareAndSet(false, true)) return
        Thread({
            var warned = false
            while (true) {
                try {
                    val ctx = appContext()
                    if (ctx != null) {
                        val m = HashMap<String, Any>()
                        val cursor = runCatching {
                            ctx.contentResolver.query(
                                android.net.Uri.parse(PROVIDER_URI),
                                arrayOf("key", "type", "value"),
                                null, null, null,
                            )
                        }.getOrNull()
                        if (cursor != null) {
                            cursor.use { c ->
                                val ki = c.getColumnIndex("key")
                                val ti = c.getColumnIndex("type")
                                val vi = c.getColumnIndex("value")
                                if (ki >= 0 && vi >= 0) {
                                    while (c.moveToNext()) {
                                        val k = c.getString(ki) ?: continue
                                        val type = if (ti >= 0) c.getString(ti) else "bool"
                                        val raw = c.getString(vi) ?: continue
                                        if (type == "str") m[k] = raw else m[k] = (raw == "1")
                                    }
                                }
                            }
                            // query 返回了 Cursor ⇒ Provider 确实存在并可读；空 Cursor 说明还没拨过任何键。
                            val diff = synchronized(mapLock) {
                                val changed = m.filter { (k, v) -> providerMap[k] != v } +
                                    providerMap.filterKeys { k -> k !in m }
                                if (changed.isNotEmpty()) {
                                    providerMap = m.toMap()
                                    rebuildMemLocked()
                                }
                                changed
                            }
                            if (diff.isNotEmpty()) {
                                // 落一份到 kdkit_host 保证冷启动一致；同时写内存立即生效。
                                val p = ctx.getSharedPreferences(HOST_PREFS, Context.MODE_PRIVATE).edit()
                                for ((k, v) in m) {
                                    when (v) {
                                        is Boolean -> p.putBoolean(k, v)
                                        is String -> p.putString(k, v)
                                        else -> Unit
                                    }
                                }
                                p.apply()
                                synchronized(mapLock) {
                                    // 删掉已从 provider 移除的键在 hostPrefsMap 里的旧覆盖，统一以 providerMap 为准
                                    rebuildMemLocked()
                                }
                                installReaderOnly()
                                KdConfig.invalidate()
                                KdLog.i("[KdKit] config pulled from provider: ${diff.size} changed, ${m.size} total")
                                notifyConfigLoaded()
                            }
                            warned = false
                            Thread.sleep(1500)
                        } else {
                            if (!warned) {
                                KdLog.i("[KdKit] KdConfigProvider 不在当前用户（单包模式？），仅用宿主本地 prefs")
                                warned = true
                            }
                            Thread.sleep(3000)
                        }
                    } else {
                        Thread.sleep(500)
                    }
                } catch (t: Throwable) {
                    try { Thread.sleep(3000) } catch (_: InterruptedException) { return@Thread }
                }
            }
        }, "KdKit-config-provider").apply { isDaemon = true }.start()
    }

    /**
     * 后台把宿主 prefs 里上次推送的配置读进内存。
     *
     * 启动路径不做 I/O；读完后 `KdConfig.invalidate()` 让 TTL 缓存立刻失效，
     * 之后每一次 `isOn` 都拿到推送过的值。
     */
    private fun loadFromPrefsAsync() {
        if (!loading.compareAndSet(false, true)) return
        Thread({
            // **必须吞掉所有异常**：线程里未捕获的异常会走默认 handler 把整个宿主进程杀掉
            // （5554 实测 `Sending signal. PID: ... SIG: 9`，宿主当场死）。
            try {
                var tries = 0
                while (tries++ < 120) {
                    val ctx = appContext()
                    if (ctx != null) {
                        val p = ctx.getSharedPreferences(HOST_PREFS, android.content.Context.MODE_PRIVATE)
                        val all = p.all
                        if (all.isNotEmpty()) {
                            val m = HashMap<String, Any>()
                            for ((k, v) in all) {
                                when (v) {
                                    is Boolean -> m[k] = v
                                    is String -> m[k] = v
                                    else -> Unit
                                }
                            }
                            mergeFromPrefs(m)
                            KdLog.i("[KdKit] config loaded from host prefs: ${m.size} key(s)")
                            return@Thread
                        }
                    }
                    try { Thread.sleep(250) } catch (_: InterruptedException) { return@Thread }
                }
                KdLog.w("[KdKit] host prefs still empty after 30s")
            } catch (t: Throwable) {
                KdLog.w("[KdKit] host prefs load failed: $t")
            } finally {
                loading.set(false)
            }
        }, "KdKit-config-load").apply { isDaemon = true }.start()
    }
}
