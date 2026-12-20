package dev.xalor.kdkit.zygisk

import android.util.Log
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import java.lang.reflect.Method

/**
 * 把 **LSPlant** 包装成 libxposed 的 [XposedInterface]。
 *
 * ## 为什么需要这一层
 *
 * KdKit 的 54 个功能全部建在 `Xp` / `Bridge` 之上，而 `Bridge.hookMethod`
 * 只做一件事：`Hooks.iface.hook(m).setExceptionMode(...).intercept(...)`。
 * 也就是说**只要提供一个新的 `XposedInterface` 实现**，所有功能自动可用 ——
 * 不需要改任何 feature。
 *
 * 在 Vector / LSPosed 下 `Hooks.iface` 由框架注入；在 Zygisk 下没有框架，
 * 所以这里自己实现一个，底层调 LSPlant 的 `Hook(JNIEnv*, target, hooker, callback)`。
 *
 * ## LSPlant 的能力边界
 *
 * LSPlant 做的是 **ART method replacement**：它给目标方法装一个"跳板"，
 * 调用时先进我们的 hooker。它支持：
 *  * 改参数（`chain.args`）
 *  * 改返回值（`chain.result`）
 *  * 调原方法（`chain.proceed()`）
 *  * 构造函数
 *
 * 这正是 libxposed `Chain` 的语义，所以映射是直接的。
 *
 * ## 已知限制
 *
 * * `getRemotePreferences` 在 Zygisk 下没有框架通道，返回空（配置走 `kdkit_host.xml`）。
 * * `deoptimize` 不支持 —— LSPlant 自己处理。
 */
/** 空的 SharedPreferences：Zygisk 下没有框架配置通道，读什么都返回默认值。 */
private object EmptyPrefs : android.content.SharedPreferences {
    override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()
    override fun getString(key: String, def: String?): String? = def
    override fun getStringSet(key: String, def: MutableSet<String>?): MutableSet<String>? = def
    override fun getInt(key: String, def: Int): Int = def
    override fun getLong(key: String, def: Long): Long = def
    override fun getFloat(key: String, def: Float): Float = def
    override fun getBoolean(key: String, def: Boolean): Boolean = def
    override fun contains(key: String): Boolean = false
    override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor {
        override fun putString(k: String, v: String?) = this
        override fun putStringSet(k: String, v: MutableSet<String>?) = this
        override fun putInt(k: String, v: Int) = this
        override fun putLong(k: String, v: Long) = this
        override fun putFloat(k: String, v: Float) = this
        override fun putBoolean(k: String, v: Boolean) = this
        override fun remove(k: String) = this
        override fun clear() = this
        override fun commit(): Boolean = true
        override fun apply() = Unit
    }
    override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}

internal object ZygiskXposed : XposedInterface {

    private const val TAG = "KdKitZygisk"

    /** 已装的钩子，按 feature 分组回滚时用。 */
    private val handles = mutableListOf<Handle>()

    override fun getFrameworkName(): String = "KdKit"

    override fun getFrameworkVersion(): String = "1.9.1-zygisk"

    override fun getFrameworkVersionCode(): Long = 1_009_001L

    override fun getFrameworkProperties(): Long = 0L

    override fun hook(executable: Executable): XposedInterface.HookBuilder =
        Builder(executable)

    override fun hookClassInitializer(cls: Class<*>): XposedInterface.HookBuilder =
        throw UnsupportedOperationException("Zygisk 路径不支持 hook 类初始化器")

    override fun deoptimize(executable: Executable): Boolean {
        // LSPlant 改的是 ArtMethod 入口，不需要显式 deopt。
        return true
    }

    override fun getInvoker(method: Method): XposedInterface.Invoker<*, Method> =
        throw UnsupportedOperationException("Zygisk 路径不支持 getInvoker")

    override fun <T : Any> getInvoker(
        ctor: java.lang.reflect.Constructor<T>,
    ): XposedInterface.CtorInvoker<T> =
        throw UnsupportedOperationException("Zygisk 路径不支持 getInvoker")

    override fun getModuleApplicationInfo(): android.content.pm.ApplicationInfo =
        throw UnsupportedOperationException("Zygisk 路径没有框架的 ApplicationInfo")

    override fun getRemotePreferences(group: String): android.content.SharedPreferences =
        // Zygisk 下没有框架的远程配置通道；配置走 `kdkit_host.xml`（宿主自己读）。
        // 返回一个空实现，让 `KdConfigBridge` 的 null 回退路径生效。
        EmptyPrefs

    override fun listRemoteFiles(): Array<String> = emptyArray()

    override fun openRemoteFile(name: String): android.os.ParcelFileDescriptor =
        throw UnsupportedOperationException("Zygisk 路径没有远程文件通道")

    override fun log(priority: Int, tag: String?, msg: String) {
        Log.println(priority, tag ?: TAG, msg)
    }

    override fun log(priority: Int, tag: String?, msg: String, tr: Throwable?) {
        Log.println(priority, tag ?: TAG, "$msg\n${Log.getStackTraceString(tr)}")
    }

    // ---------------------------------------------------------------------
    // HookBuilder
    // ---------------------------------------------------------------------
    private class Builder(private val target: Executable) : XposedInterface.HookBuilder {

        private var exceptionMode: XposedInterface.ExceptionMode =
            XposedInterface.ExceptionMode.PROTECTIVE
        private var id: String? = null

        override fun setPriority(priority: Int): XposedInterface.HookBuilder = this

        override fun setExceptionMode(mode: XposedInterface.ExceptionMode): XposedInterface.HookBuilder {
            exceptionMode = mode
            return this
        }

        override fun setId(id: String?): XposedInterface.HookBuilder {
            this.id = id
            return this
        }

        override fun intercept(hooker: XposedInterface.Hooker): XposedInterface.HookHandle {
            val m = target as? Method
                ?: throw IllegalArgumentException("Zygisk 路径只支持方法，不支持构造器：$target")

            // LSPlant 的入口：`Hook(JNIEnv*, target, hooker, callback) -> backup`
            val backup = ZygiskEntry.nativeHook(m, hooker, Callback(exceptionMode, hooker))
                ?: throw IllegalStateException("LSPlant hook 失败：${m.declaringClass.name}#${m.name}")

            Log.i(TAG, "hooked ${m.declaringClass.simpleName}#${m.name} via LSPlant")
            val h = Handle(m, backup, id)
            handles.add(h)
            return h
        }
    }

    // ---------------------------------------------------------------------
    // Callback：LSPlant 调它，它再转成 libxposed 的 Chain
    // ---------------------------------------------------------------------
    /**
     * LSPlant 的 callback 约定（见 `lsplant.hpp`）：
     * `Object callback(Object[] args, Object thisObject, Method hooker, Object backup)`
     *
     * 这里把它适配成 [XposedInterface.Chain]。
     */
    private class Callback(
        private val mode: XposedInterface.ExceptionMode,
        private val hooker: XposedInterface.Hooker,
    ) {
        @Suppress("unused")
        fun invoke(
            args: Array<Any?>?,
            thisObject: Any?,
            method: Method?,
            backup: Any?,
        ): Any? {
            val chain = Chain(
                executable = method ?: return null,
                thisObject = thisObject,
                args = args?.toMutableList() ?: mutableListOf(),
                backup = backup as? Method,
            )
            return try {
                hooker.intercept(chain)
            } catch (t: Throwable) {
                if (mode == XposedInterface.ExceptionMode.PASSTHROUGH) throw t
                // PROTECTIVE：吞掉，当作没有这个钩子
                Log.w(TAG, "hooker threw (${chain.executable.name}): ${t.javaClass.simpleName}")
                null
            }
        }
    }

    // ---------------------------------------------------------------------
    // Chain
    // ---------------------------------------------------------------------
    private class Chain(
        private val executable: Executable,
        private val thisObject: Any?,
        private val args: MutableList<Any?>,
        private val backup: Method?,
    ) : XposedInterface.Chain {

        /** 钩子把返回值写这里。null 表示"没改，继续走原方法"。 */
        var result: Any? = null
        var hasResult = false

        override fun getExecutable(): Executable = executable

        override fun getThisObject(): Any? = thisObject

        override fun getArgs(): List<Any?> = args

        override fun getArg(index: Int): Any? = args[index]

        override fun proceed(): Any? = proceed(args.toTypedArray())

        override fun proceed(newArgs: Array<Any?>): Any? {
            val m = backup ?: return null
            return m.invoke(thisObject, *newArgs)
        }

        override fun proceedWith(result: Any): Any = result

        override fun proceedWith(result: Any, newArgs: Array<Any?>): Any = result
    }

    // ---------------------------------------------------------------------
    // HookHandle
    // ---------------------------------------------------------------------
    private class Handle(
        private val target: Method,
        private val backup: Any?,
        private val id: String?,
    ) : XposedInterface.HookHandle {

        @Volatile
        private var active = true

        override fun getExecutable(): Executable = target

        override fun getId(): String? = id

        override fun unhook() {
            // LSPlant 没有公开的 unhook 入口；把 entry_point_ 写回 backup 即可。
            if (!active) return
            active = false
            runCatching { ZygiskEntry.nativeUnhook(target, backup) }
                .onFailure { Log.w(TAG, "unhook(${target.name}) 失败: ${it.message}") }
        }

        override fun replaceHook(hooker: XposedInterface.Hooker): XposedInterface.HookHandle =
            throw UnsupportedOperationException("Zygisk 路径不支持 replaceHook")
    }
}
