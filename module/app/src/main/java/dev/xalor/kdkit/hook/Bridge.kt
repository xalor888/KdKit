package dev.xalor.kdkit.hook

import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.Method

/**
 * libxposed（现代模块 API）与"经典 Xposed API"之间的**兼容层**。
 *
 * ## 为什么要这一层
 *
 * LSPosed 已经把经典 `de.robv.android.xposed` 标为 *legacy* 并在 UI 上提示
 * "使用了已废弃且即将移除的功能"，官方模块仓库也按 `META-INF/xposed/java_init.list`
 * 判定现代模块。迁到 libxposed 是迟早的事。
 *
 * 但 libxposed 的编程模型与经典 API 不同：
 *
 * | 经典 | libxposed |
 * |---|---|
 * | `Bridge.hookMethod(m, MethodHook)` | `hook(m).intercept { chain -> … }` |
 * | `before` 里设 `result` → 跳过原方法 | 不调 `chain.proceed()`，直接 return |
 * | `after` 里改 `param.result` | `chain.proceed()` 之后用 `chain.proceedWith(x)` 或直接 return 新值 |
 * | `param.args` 可改 | `chain.proceed(newArgs)` |
 *
 * 本项目有 ~50 个 feature、60+ 处钩子，全部改写成 chain 风格风险很大（每一处
 * `before`/`after` 的分支都要重新判断"结果还能不能改"）。所以这里做**语义等价层**：
 * feature 侧继续写 `beforeHookedMethod(param)` / `afterHookedMethod(param)`，由
 * [Bridge] 把它们翻译成一次 `intercept`：
 *
 * ```
 * 拦截 → 构造 HookParam → 调 before
 *      → before 设了 result / throwable ⇒ 不 proceed，直接返回
 *      → 否则 proceed() 拿到原返回值 → 调 after → 返回（after 可改 result）
 * ```
 *
 * 这正是经典 API 的语义，所以**行为不会因为迁移而改变**。
 */

/** 一次方法调用现场。字段名与经典 `HookParam` 一致，feature 侧不用改写法。 */
class HookParam internal constructor(
    val method: Executable,
    val thisObject: Any?,
    val args: Array<Any?>,
) {
    private var _result: Any? = null

    /** `before` 里**赋过值**就表示"不要执行原方法"。经典 API 用同一个字段做这件事。 */
    var resultSet: Boolean = false

    var result: Any?
        get() = _result
        set(value) {
            _result = value
            resultSet = true
        }

    var throwable: Throwable? = null

    /** 诊断：这次调用是否真的进入了原方法（`after` 里可读）。 */
    internal var proceeded: Boolean = false
}

/** 钩子实现。返回 `null` 表示"照原样走"，返回 [MethodHook] 实例本身没有意义。 */
abstract class MethodHook {
    open fun beforeHookedMethod(param: HookParam) {}
    open fun afterHookedMethod(param: HookParam) {}
}

/** 等价于经典 `MethodReplacement`：**永远不执行原方法**，由 [replaceHookedMethod] 给结果。 */
abstract class MethodReplacement : MethodHook() {
    abstract fun replaceHookedMethod(param: HookParam): Any?

    final override fun beforeHookedMethod(param: HookParam) {
        param.result = replaceHookedMethod(param)
    }
}

/** 当前进程的模块实例（[dev.xalor.kdkit.KdEntry] 在现代 API 的 `onPackageLoaded` 里赋值）。 */
internal object Hooks {
    @Volatile
    var iface: XposedInterface? = null
}

/**
 * 经典 API 的替代品：`XposedBridge` 的方法在这里。
 *
 * 全部钩子都从这里过，失败**永不抛出**给宿主 —— 一个类被改名不该让 App 崩掉。
 */
object Bridge {

    /**
     * 每装上一个钩子，把它的 [XposedInterface.HookHandle] 交给这里。
     *
     * 由 `Xp` 在类初始化时接上：`BaseFeature` 回滚时按 feature 逐个 `unhook()`。
     * 用回调而不是直接依赖 `Xp`，是因为 `Xp` 已经 import 了本对象 —— 反向 import
     * 会让两个 object 的初始化顺序变成隐式契约（JVM 单测里尤其容易踩到）。
     */
    @Volatile
    internal var handleSink: ((() -> Unit) -> Unit)? = null

    /**
     * 钩一个具体方法/构造器。返回是否装上。
     *
     * [throwThrough] = true 时用 `PASSTHROUGH`：钩子里抛的异常**原样抛给宿主调用方**。
     *
     * 为什么需要这个开关（2026-12-14 真机定位）：默认的 `PROTECTIVE` 会把钩子抛出的异常
     * 捕获并"当作没有这个钩子"继续执行 —— 对"钩子自己写错了"是保护，但对
     * `getPackageInfo("de.robv…")` 这类**故意抛 `NameNotFoundException`** 的钩子是致命的：
     * 宿主拿到的仍是真实结果，反检测看起来"装上了"，实际一条都没生效。
     * 这类钩子必须显式声明"异常就是返回值"。
     */
    fun hookMethod(m: Executable, cb: MethodHook, throwThrough: Boolean = false): Boolean {
        val iface = Hooks.iface ?: return false
        return try {
            val handle = iface.hook(m)
                .setExceptionMode(
                    if (throwThrough) XposedInterface.ExceptionMode.PASSTHROUGH
                    // protective：钩子自己抛异常时**不让宿主崩**（等价经典 Xposed 的默认行为）
                    else XposedInterface.ExceptionMode.PROTECTIVE,
                )
                .intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? = dispatch(chain, cb)
                })
            handleSink?.invoke { handle.unhook() }
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** 钩某类里**所有**同名方法（含重载）。返回装上的条数。 */
    fun hookAllMethods(cls: Class<*>, name: String, cb: MethodHook): Int {
        var n = 0
        for (m in cls.declaredMethods) {
            if (m.name != name) continue
            if (hookMethod(m, cb)) n++
        }
        return n
    }

    /** 钩某类的所有构造器。返回装上的条数。 */
    fun hookAllConstructors(cls: Class<*>, cb: MethodHook): Int {
        var n = 0
        for (c in cls.declaredConstructors) {
            if (hookMethod(c, cb)) n++
        }
        return n
    }

    /** 等价 `Bridge.log`：进框架日志（会带模块标签）。 */
    fun log(msg: String) {
        Hooks.iface?.log(4, "KdKit", msg)
    }

    /** 把一次 chain 调用翻译成经典的 before/after 语义。 */
    private fun dispatch(chain: XposedInterface.Chain, cb: MethodHook): Any? {
        val args = chain.args.toTypedArray()
        val param = HookParam(chain.executable, chain.thisObject, args)
        try {
            cb.beforeHookedMethod(param)
        } catch (t: Throwable) {
            // before 抛异常 ⇒ 按经典语义把它抛给调用方
            throw t
        }
        param.throwable?.let { throw it }
        // `before` 只要给 result 赋过值就跳过原方法（经典 API 的判据）
        if (param.resultSet) return param.result

        // 原方法执行；args 若被 before 改过就按新实参调用
        val ret = if (args.contentEquals(chain.args.toTypedArray())) {
            chain.proceed()
        } else {
            chain.proceed(args)
        }
        param.proceeded = true
        param.result = ret
        param.resultSet = false // 这一句是"原方法的返回值"，不表示跳过
        cb.afterHookedMethod(param)
        param.throwable?.let { throw it }
        return param.result
    }
}

/**
 * 经典 API 的替代品：`XposedHelpers` 的方法在这里。
 *
 * 只保留本项目实际用到的几个；`findClass` 失败会抛 [ClassNotFoundException]，
 * 调用方本来就都包了 `runCatching`。
 */
object Helpers {

    fun findClass(name: String, cl: ClassLoader?): Class<*> =
        Class.forName(name, false, cl ?: ClassLoader.getSystemClassLoader())

    fun getObjectField(obj: Any?, name: String): Any? {
        val o = obj ?: return null
        val f = o.javaClass.getField(name)
        f.isAccessible = true
        return f.get(o)
    }

    fun callMethod(obj: Any?, name: String, vararg args: Any?): Any? {
        val o = obj ?: return null
        val m = findMethod(o.javaClass, name, args)
        m.isAccessible = true
        return m.invoke(o, *args)
    }

    fun callStaticMethod(cls: Class<*>, name: String, vararg args: Any?): Any? {
        val m = findMethod(cls, name, args)
        m.isAccessible = true
        return m.invoke(null, *args)
    }

    /**
     * 按名字 + 形参类型钩方法。`paramTypes` 里既可以给 `Class`（精确匹配），
     * 也可以给 `null`（任意类型，取第一个同名同参数个数的）。
     */
    /**
     * 与经典 `XposedHelpers.findAndHookMethod` **同签名**：回调是 vararg 的最后一个元素。
     *
     * 经典 API 的形参是 `Object... parameterTypesAndCallback` —— 类型与回调共用一个 vararg，
     * 所以调用点是 `findAndHookMethod(name, cl, "m", X::class.java, cb)`。保持这个形状，
     * 迁移时 60+ 处调用不用改一个字。
     */
    fun findAndHookMethod(
        className: String,
        cl: ClassLoader?,
        methodName: String,
        vararg params: Any?,
        throwThrough: Boolean = false,
    ): Int {
        val c = findClass(className, cl)
        val cb = params.lastOrNull() as? MethodHook ?: return 0
        return hookMatching(
            c.declaredMethods.filter { it.name == methodName },
            params.dropLast(1).toTypedArray(),
            cb,
            throwThrough,
        )
    }

    fun findAndHookConstructor(
        className: String,
        cl: ClassLoader?,
        vararg params: Any?,
        throwThrough: Boolean = false,
    ): Int {
        val c = findClass(className, cl)
        val cb = params.lastOrNull() as? MethodHook ?: return 0
        return hookMatching(
            c.declaredConstructors.toList(),
            params.dropLast(1).toTypedArray(),
            cb,
            throwThrough,
        )
    }

    private fun hookMatching(
        cands: List<Executable>,
        types: Array<out Any?>,
        cb: MethodHook,
        throwThrough: Boolean,
    ): Int {
        var n = 0
        for (m in cands) {
            if (!paramsMatch(m, types)) continue
            if (Bridge.hookMethod(m, cb, throwThrough)) n++
        }
        return n
    }

    private fun paramsMatch(m: Executable, types: Array<out Any?>): Boolean {
        val ps = m.parameterTypes
        if (ps.size != types.size) return false
        for (i in types.indices) {
            when (val t = types[i]) {
                null -> continue
                is Class<*> -> if (ps[i] != t && !ps[i].isAssignableFrom(t) && !t.isAssignableFrom(ps[i])) return false
                else -> if (ps[i].name != t.toString()) return false
            }
        }
        return true
    }

    private fun findMethod(c: Class<*>, name: String, args: Array<out Any?>): Method {
        var cur: Class<*>? = c
        while (cur != null) {
            for (m in cur.declaredMethods) {
                if (m.name != name || m.parameterCount != args.size) continue
                if (paramsMatch(m, args.map { it?.javaClass }.toTypedArray())) return m
            }
            cur = cur.superclass
        }
        throw NoSuchMethodException("${c.name}#$name/${args.size}")
    }
}

/** 内部：给 `Xp` 之类的地方读当前是否已经拿到模块实例。 */
internal fun hookReady(): Boolean = Hooks.iface != null

/** 内部：`Method`/`Constructor` 统一成 `Executable`。 */
internal fun Executable.isCtor(): Boolean = this is Constructor<*>
