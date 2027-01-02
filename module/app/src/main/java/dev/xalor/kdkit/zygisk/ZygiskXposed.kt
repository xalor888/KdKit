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

    /**
     * LSPlant 一个方法只能 Hook 一次（重复 Hook 返回 null），而 KdKit 的多个功能会
     * 同时钩同一个方法（例如 `ad_probe` 与 `rm_adconfig` 都钩 `di.a.d`）。
     * LSPosed 本来是多钩子链；Zygisk 路径用 [MultiHook] 维护一条回调链，只向 LSPlant
     * 注册一次，回调里依次执行各功能的 hooker。
     */
    internal class Entry(
        val hooker: XposedInterface.Hooker,
        val mode: XposedInterface.ExceptionMode,
    )

    /** 原方法抛出的异常：沿链原样穿透，不能被当成"钩子失败"再走一次 backup。 */
    private class OriginalException(override val cause: Throwable) : RuntimeException(cause)

    internal class MultiHook(val target: Executable) {
        val entries = java.util.concurrent.CopyOnWriteArrayList<Entry>()
        @Volatile var backup: Method? = null
    }

    private val multiHooks = HashMap<Executable, MultiHook>()

    override fun getFrameworkName(): String = "KdKit Zygisk"

    override fun getFrameworkVersion(): String = "2.0.7"

    override fun getFrameworkVersionCode(): Long = 2_000_007L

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
            val entry = Entry(hooker, exceptionMode)
            val multi: MultiHook
            val first: Boolean
            synchronized(multiHooks) {
                var m = multiHooks[target]
                if (m == null) {
                    m = MultiHook(target)
                    val lsHooker = LsHooker(m)
                    // LSPlant 契约：hooker_object 必须是 callback Method 所在类的实例；
                    // callback 签名 `Object callback(Object[] args)`。
                    val callbackMethod =
                        LsHooker::class.java.getDeclaredMethod("callback", Array<Any?>::class.java)
                    val backup = ZygiskEntry.nativeHook(target, lsHooker, callbackMethod)
                        ?: throw IllegalStateException(
                            "LSPlant hook 失败：${target.declaringClass.name}#${target.name}",
                        )
                    lsHooker.backup = backup as? Method
                    m.backup = backup as? Method
                    runCatching { m.backup?.isAccessible = true }
                    multiHooks[target] = m
                    Log.i(TAG, "hooked ${target.declaringClass.simpleName}#${target.name} via LSPlant")
                }
                multi = m
                first = m.entries.isEmpty()
                m.entries.add(entry)
            }
            if (!first) {
                Log.i(TAG, "chained extra hook on ${target.declaringClass.simpleName}#${target.name} (${multi.entries.size} total)")
            }
            return Handle(multi, entry, id)
        }
    }

    // ---------------------------------------------------------------------
    // LSPlant hooker 对象（必须和 callback Method 的声明类一致）
    // ---------------------------------------------------------------------
    /**
     * LSPlant 调 [callback] 时把实参装箱成 Object[]：
     *  - 非静态方法 / 构造器：args[0] 是 this，后面是原参数；
     *  - 静态方法：args 就是原参数。
     *
     * 返回的 backup 是 LSPlant 生成的 Method，调用方式与 LSPosed 官方 test 一致：
     *  - 非静态 / 构造器：`backup.invoke(thisObject, *args)`；
     *  - 静态：`backup.invoke(null, *args)`。
     */
    class LsHooker(private val multi: MultiHook) {
        @JvmField
        var backup: Method? = null

        @Suppress("unused")
        fun callback(rawArgs: Array<Any?>): Any? {
            val target = multi.target
            val isStatic = java.lang.reflect.Modifier.isStatic(target.modifiers)
            val thisObj = if (isStatic) null else rawArgs.getOrNull(0)
            val args = if (isStatic) rawArgs.toMutableList() else rawArgs.drop(1).toMutableList()
            val entries = multi.entries.toList()
            val chain = Chain(target, thisObj, args, multi.backup ?: backup, isStatic, entries, 0)
            return chain.invoke()
        }
    }

    // ---------------------------------------------------------------------
    // Chain：多钩子链
    // ---------------------------------------------------------------------
    private class Chain(
        private val executable: Executable,
        private val thisObject: Any?,
        private val args: MutableList<Any?>,
        private val backup: Method?,
        private val isStatic: Boolean,
        private val entries: List<Entry>,
        private val index: Int,
    ) : XposedInterface.Chain {

        /** 钩子把返回值写这里。null 表示"没改，继续走原方法"。 */
        var result: Any? = null
        var hasResult = false

        override fun getExecutable(): Executable = executable

        override fun getThisObject(): Any? = thisObject

        override fun getArgs(): List<Any?> = args

        override fun getArg(index: Int): Any? = args[index]

        override fun proceed(): Any? = invoke(args.toTypedArray())

        override fun proceed(newArgs: Array<Any?>): Any? = invoke(newArgs)

        override fun proceedWith(result: Any): Any = result

        override fun proceedWith(result: Any, newArgs: Array<Any?>): Any = result

        fun invoke(callArgs: Array<Any?> = args.toTypedArray()): Any? {
            if (index >= entries.size) return invokeBackup(callArgs)
            val e = entries[index]
            val next = Chain(
                executable, thisObject, callArgs.toMutableList(), backup, isStatic, entries, index + 1,
            )
            return try {
                e.hooker.intercept(next)
            } catch (w: OriginalException) {
                throw w.cause
            } catch (t: Throwable) {
                if (e.mode == XposedInterface.ExceptionMode.PASSTHROUGH) throw t
                Log.w(TAG, "hooker threw (${executable.name}): ${t.javaClass.simpleName}: ${t.message}")
                next.invoke(callArgs)
            }
        }

        private fun invokeBackup(callArgs: Array<Any?>): Any? {
            val b = backup ?: return null
            return try {
                if (isStatic) b.invoke(null, *callArgs) else b.invoke(thisObject, *callArgs)
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw OriginalException(e.targetException ?: e)
            }
        }
    }

    // ---------------------------------------------------------------------
    // HookHandle
    // ---------------------------------------------------------------------
    private class Handle(
        private val multi: MultiHook,
        private val entry: Entry,
        private val id: String?,
    ) : XposedInterface.HookHandle {

        @Volatile
        private var active = true

        override fun getExecutable(): Executable = multi.target

        override fun getId(): String? = id

        override fun unhook() {
            // 不能对 LSPlant UnHook（会把其它功能的链也拆了）；只把自己从多钩子链移除，
            // 之后回调直接走 backup（等价"原方法"）。
            if (!active) return
            active = false
            multi.entries.remove(entry)
        }

        override fun replaceHook(hooker: XposedInterface.Hooker): XposedInterface.HookHandle =
            throw UnsupportedOperationException("Zygisk 路径不支持 replaceHook")
    }
}
