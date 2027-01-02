package dev.xalor.kdkit.config

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import dev.xalor.kdkit.features.FeatureRegistry
import dev.xalor.kdkit.util.KdLog
import org.json.JSONObject

/**
 * 配置读取通道（**免 root 内置模块**用）。
 *
 * ### 为什么需要它
 *
 * 常规模块（LSPosed / Vector）里，宿主进程用 `XposedInterface.getRemotePreferences()` 读开关，
 * 这条通道由框架的守护进程提供。**内置模式**（LSPatch 把模块 dex 塞进宿主 APK）下没有那个守护进程，
 * 远程 store 是空的 —— 实测宿主侧 `remote prefs ready: 0 key(s)`，于是所有开关回落到默认值，
 * 用户在设置应用里拨的开关对宿主完全无效。
 *
 * 设置应用是**独立安装**的另一个 uid，宿主读不到它的 `shared_prefs`；跨 uid 读只有两条合法路子：
 * 框架的 binder（内置模式下没有）和 `ContentProvider`（本类）。
 *
 * ### 契约
 *
 * - authority `io.github.xalor888.kdkit.config`，`exported=true`，**不设读权限**：
 *   它只暴露本模块自己的开关（布尔/字符串），不含任何用户数据；
 * - `query("config", ["key","type","value"])` 返回全部键值；宿主侧一次读全量再本地缓存；
 * - `call("set", null, extras{"json": ...})`：宿主内置设置页写开关时也同步写一份到这里，
 *   让内置页与独立设置应用看到的是**同一份开关状态**，不会互相覆盖；
 * - 宿主轮询周期 1.5s（见 `KdConfigPush.startProviderPolling`），拨开关约 1~2 秒生效，
 *   且**不需要拉起宿主 Activity** —— 双开 / 数据独立分身各读各的用户目录下的 Provider。
 */
class KdConfigProvider : ContentProvider() {

    /** 只暴露 FeatureRegistry 里真实存在的功能 id / 子选项 key，避免脏键混进宿主。 */
    private val allowedKeys: Set<String> by lazy {
        runCatching {
            FeatureRegistry.all.map { it.id }.toSet() +
                FeatureRegistry.all.flatMap { f -> f.options.map { it.key } }.toSet()
        }.getOrDefault(emptySet())
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val ctx = context ?: return MatrixCursor(COLUMNS)
        val prefs = ctx.getSharedPreferences(KdConfig.PREFS_NAME, android.content.Context.MODE_PRIVATE)
        val c = MatrixCursor(COLUMNS)
        for ((k, v) in prefs.all) {
            if (k.startsWith("_")) continue
            if (allowedKeys.isNotEmpty() && k !in allowedKeys) continue
            when (v) {
                is Boolean -> c.addRow(arrayOf<Any?>(k, "bool", if (v) "1" else "0"))
                is String -> c.addRow(arrayOf<Any?>(k, "str", v))
                else -> Unit
            }
        }
        return c
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/vnd.kdkit.config"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?,
    ): Int = 0

    /** 版本行/写入：`call("set", null, extras{"json": "{\"rm_splash\":true}"})` 供宿主内置页同步。 */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (method == "set") {
            val json = extras?.getString("json")
            var written = 0
            val ctx = context
            if (ctx != null && json != null) {
                runCatching {
                    val o = JSONObject(json)
                    val ed = ctx.getSharedPreferences(KdConfig.PREFS_NAME, android.content.Context.MODE_PRIVATE).edit()
                    for (k in o.keys()) {
                        if (k.startsWith("_") || (allowedKeys.isNotEmpty() && k !in allowedKeys)) continue
                        when (val v = o.get(k)) {
                            is Boolean -> { ed.putBoolean(k, v); written++ }
                            is String -> { ed.putString(k, v); written++ }
                            else -> Unit
                        }
                    }
                    ed.apply()
                }.onFailure { KdLog.w("KdConfigProvider set failed: $it") }
            }
            return Bundle().apply { putInt("written", written); putInt("keys", written) }
        }
        return Bundle().apply {
            putString("provider", "kdkit-config")
            putInt("keys", runCatching {
                context?.getSharedPreferences(KdConfig.PREFS_NAME, android.content.Context.MODE_PRIVATE)
                    ?.all?.size ?: 0
            }.getOrDefault(0))
            KdLog.d("KdConfigProvider.call($method)")
        }
    }

    private companion object {
        val COLUMNS = arrayOf("key", "type", "value")
    }
}
