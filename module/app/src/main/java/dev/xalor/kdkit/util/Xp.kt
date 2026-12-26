package dev.xalor.kdkit.util

import dev.xalor.kdkit.hook.HookParam
import dev.xalor.kdkit.hook.MethodHook
import dev.xalor.kdkit.hook.Bridge
import dev.xalor.kdkit.hook.Helpers
import dev.xalor.kdkit.HostMap
import dev.xalor.kdkit.config.KdConfig

/**
 * Xposed 薄封装：所有钩子都从这里过，因此**台账**（[HookAudit]）与**门控**（`gate`）只需要实现一次。
 *
 * 三条不变式：
 *  1. 钩子失败**永不抛出**给宿主 —— 一个类被改名不该让 App 崩掉；
 *  2. 每条钩子的成败都记账（`HookAudit`），这样"少挂了几条"是可查的结论而不是被淹没的日志行；
 *  3. `gate` 非空时，回调在**调用点**先问配置 —— 于是开关切换不必重启宿主（热开关），
 *     而且"关掉"等价于"回调不执行"，原方法照旧跑，行为可预测。
 *
 * 第 3 条里的「没有配置时算不算开」必须走 [GatePolicy.defaultFor]（= 功能自己声明的
 * `defaultOn`），**不能**写常量 `true`：2026-11-01 审查查出，写死 `true` 会让 24 个
 * `defaultOn = false` 的 hot 功能在用户没点过开关时照样生效，界面显示「关」而实际在改行为。
 */
object Xp {

    /**
     * 目标方法是否返回 `void`。
     *
     * `param.result = null` 的语义是"跳过原实现、用这个值当返回值"。对 `V` 无害；
     * 对有返回值的方法，调用方会拿到 `null` 并崩溃，而症状与拦截本身毫无关系
     * （2026-11-02 审查 P2-10）。
     */
    fun returnsVoid(param: HookParam): Boolean =
        (param.method as? java.lang.reflect.Method)?.returnType == Void.TYPE

    /**
     * 目标方法是否返回 `boolean`（`Z`）。
     *
     * 在 before 钩里写 `param.result = false` 只对 boolean 方法成立；
     * 写到一个返回对象的方法上，调用方拿到的会是 `Boolean.FALSE` 而不是它期望的类型
     * （2026-11-02 审查 P2-11）。
     */
    fun returnsBoolean(param: HookParam): Boolean =
        (param.method as? java.lang.reflect.Method)?.returnType == java.lang.Boolean.TYPE
    @Volatile var classLoader: ClassLoader? = null

    /** 当前正在安装哪个功能的钩子（由 [under] 设置），用于台账归属。 */
    private val owner = ThreadLocal<String?>()

    init {
        // `Xp` 的所有钩子都经 `Bridge`，所以在 object 初始化时接一次就够。
        Bridge.handleSink = { unhook ->
            val o = owner.get() ?: "<shared>"
            HookHandles.add(o, unhook)
        }
    }

    /** 当前功能名下的 handle 数（诊断/测试用）。 */
    internal fun handleCount(ownerId: String): Int = HookHandles.count(ownerId)

    /**
     * 撤销 [ownerId] 名下已装的全部钩子，并返回撤销条数。
     *
     * 单条 `unhook()` 失败不打断其余条：回滚是"尽量恢复"，一条撤不掉不该让剩下九条留着。
     */
    fun unhookAll(ownerId: String): Int {
        return HookHandles.unhookAll(ownerId)
    }

    /** 在 [ownerId] 名下安装钩子；之后每条 [hook] 都记到它账上。 */
    fun <T> under(ownerId: String, block: () -> T): T {
        val prev = owner.get()
        owner.set(ownerId)
        try {
            return block()
        } finally {
            owner.set(prev)
        }
    }

    /**
     * 解析类，**必须成功**（失败抛出）。
     *
     * 与 [clazzOrNull] 的唯一区别是"表外的类找不到时抛不抛"。候选名的处理必须与
     * [clazzOrNull] 完全一致 —— 否则会出现一种很难查的失效：
     * `Xp.clazz("yc.a")` 在 1865 里 **能找到类**，但那已经是另一个类（R8 把旧名回收了），
     * `findClass` 返回非空、`findAndHookMethod` 随即因形参不符而失败 ——
     * 钩子"装过、返回 false、功能静默失效"，而日志里只有一行 `hook failed`。
     * 走候选则先拿 1865 的那一侧（`wc.a`），形参类型直接对上。
     */
    fun clazz(name: String, cl: ClassLoader? = classLoader): Class<*> {
        prefetchHostMap()
        var last: Throwable? = null
        for (cand in HostMap.candidates(name)) {
            try {
                val cls = Helpers.findClass(cand, cl)
                if (HostMap.verifyFingerprint(name, cls) == false) {
                    last = IllegalStateException("fingerprint mismatch: $cand")
                    HookAudit.recordSkipped(owner.get(), "$cand (fingerprint mismatch)")
                    continue
                }
                return cls
            } catch (t: Throwable) {
                last = t
            }
        }
        throw last ?: ClassNotFoundException(name)
    }

    /**
     * 解析类，失败返回 null。
     *
     * **null 本身要记账**：调用点通常写 `val c = clazzOrNull(X) ?: return`，
     * 于是这条钩子连"尝试"都没有 —— 在 [HookAudit] 里既不是 ok 也不是 failed，
     * 完全隐形。所以这里在返回 null 时记一条 `skipped`，启动日志能点名。
     *
     * 代价：同一功能多次调用同一个缺失类会重复计数，所以去重交给 [HookAudit]
     * 的列表（按 `功能:类` 字符串去重后再打印）。
     */
    fun clazzOrNull(name: String, cl: ClassLoader? = classLoader): Class<*>? {
        prefetchHostMap()
        val cands = HostMap.candidates(name)
        if (cands.isEmpty()) {
            HookAudit.recordSkipped(owner.get(), "$name (unmapped on ${HostMap.side()})")
            KdLog.d("clazzOrNull unmapped: $name on ${HostMap.side()}")
            return null
        }
        var mismatch = false
        for (cand in cands) {
            try {
                val cls = Helpers.findClass(cand, cl)
                if (HostMap.verifyFingerprint(name, cls) == false) {
                    mismatch = true
                    HookAudit.recordSkipped(owner.get(), "$cand (fingerprint mismatch)")
                    KdLog.d("clazzOrNull fingerprint mismatch: $name -> $cand")
                    continue
                }
                return cls
            } catch (_: Throwable) {
                // 换名候选：继续试下一个
            }
        }
        if (!mismatch) HookAudit.recordSkipped(owner.get(), "${cands.joinToString("|")} (class not found)")
        KdLog.d("clazzOrNull miss: $name (tried $cands)")
        return null
    }

    @Volatile
    private var hostMapLogged = false

    /**
     * 让 [HostMap] 的版本判定在装钩子之前就定型。
     *
     * 为什么需要：`HostVersion.read()` 在 `handleLoadPackage` 早期常常拿不到 Context，
     * 于是 `versionCode` 暂为 -1、由后台线程 3 s 后再读。若此时就开始装钩子，
     * `HostMap` 会在"版本未知"下选候选 —— 走的是指纹兜底路径，能对，但那是**兜底**，
     * 不该是常态。这里先问一次，把判定（版本号优先 / 指纹次之）落在第一条钩子之前。
     */
    fun prefetchHostMap() {
        HostMap.is1865()
        if (!hostMapLogged) {
            hostMapLogged = true
            // 一行结论：这一侧用的是哪套名字。换版排障时，先看这行再看"少挂了哪几条"。
            KdLog.i(HostMap.describe())
        }
    }

    /**
     * Hook 一个方法。返回 false 表示目标缺失/签名不符（已记账，不抛）。
     *
     * [gate] 是功能 id：非空时，回调执行前会检查该开关的**当前**值 —— 关着就直接返回，
     * 原方法行为不变。这让"装了钩子"与"功能生效"解耦（热开关）。
     */
    /**
     * `gate` 的**唯一判据**（2026-11-04 收敛）。
     *
     * 原来这条判据在 `Xp.kt` 里**抄了 6 遍**（`hook` ×2 / `hookCtor` ×2 /
     * `hookAllBefore` / `hookAllAfter`）。抄 6 遍的风险不是"抄错"，
     * 而是**改的时候漏改** —— 而漏改的那一处会让"关掉功能"失效，
     * 症状是 UI 上开关是关的、App 侧行为完全不变，**不报错**。
     *
     * 收敛成一个函数后：改一处 ⇒ 六处一起变；
     * 而且"这六处都调用它"这件事由 `check_hook_gate_predicate.py` 静态钉住。
     */
    internal fun gateOpen(gate: String?): Boolean {
        if (gate == null) return true
        return KdConfig.isOn(gate, GatePolicy.defaultFor(gate))
    }

    /**
     * 回调体（before/after 两份）的**唯一构造点**。
     *
     * 抽出来不是"为了整洁"，而是为了让 [hook] / [hookCtor] 走同一套候选名循环时，
     * 两个回调里的 gate 判据仍然各判一次（`check_hook_gate_predicate.py` 按"回调数 ≥
     * gate 判据数"钉住它；删掉这里的一行，那道门禁就会红）。
     */
    private fun callback(
        gate: String?,
        onBefore: ((HookParam) -> Unit)?,
        onAfter: ((HookParam) -> Unit)?,
    ): MethodHook = object : MethodHook() {
        override fun beforeHookedMethod(param: HookParam) {
            if (!gateOpen(gate)) return
            onBefore?.invoke(param)
        }

        override fun afterHookedMethod(param: HookParam) {
            if (!gateOpen(gate)) return
            onAfter?.invoke(param)
        }
    }

    fun hook(
        className: String,
        methodName: String,
        vararg paramTypes: Class<*>?,
        cl: ClassLoader? = classLoader,
        gate: String? = null,
        onBefore: ((HookParam) -> Unit)? = null,
        onAfter: ((HookParam) -> Unit)? = null,
        throwThrough: Boolean = false,
    ): Boolean {
        prefetchHostMap()
        val cb = callback(gate, onBefore, onAfter)
        val cands = HostMap.candidates(className)
        if (cands.isEmpty()) {
            HookAudit.recordSkipped(owner.get(), "$className.$methodName (unmapped on ${HostMap.side()})")
            KdLog.i("hook skipped $className.$methodName (unmapped on ${HostMap.side()})")
            return false
        }
        var last: Throwable? = null
        for (cand in cands) {
            // 方法名也可能随版本平移（7.12.0 的 `oo.f`/`MainBottomPayDialog`/大图浏览页）；
            // 平移表按**基线字面量**建键，所以先翻译再找。
            val realMethod = HostMap.member(className, methodName)
            val tag = "$cand.$realMethod"
            try {
                // 先核对指纹：R8 名字回收会让旧短名指向另一个类，类加载本身不会报错。
                val cls = Helpers.findClass(cand, cl)
                if (HostMap.verifyFingerprint(className, cls) == false) {
                    last = IllegalStateException("fingerprint mismatch: $cand")
                    HookAudit.recordSkipped(owner.get(), "$cand (fingerprint mismatch)")
                    continue
                }
                // `Helpers.findAndHookMethod` 与经典 API 的**返回值语义不同**：
                // 经典实现找不到方法会抛 `NoSuchMethodError`，而这里的实现是
                // "匹配到的重载条数"，找不到就返回 0。只看异常会把 0 条当成成功 ——
                // 台账记 ok、功能报 armed，实际一条都没挂（2026-11-29 真机
                // `req_headers` 就是这样：`armed (hooks=3)` + `hot features with no hooks`）。
                val n = Helpers.findAndHookMethod(cand, cl, realMethod, *paramTypes, cb, throwThrough = throwThrough)
                if (n <= 0) throw NoSuchMethodException("$cand.$realMethod: no overload matched")
                HookAudit.record(owner.get(), tag, true)
                KdLog.d(
                    "hooked $tag" +
                        (if (cand != className) " (from $className)" else "") +
                        (if (gate != null) " [gate=$gate]" else ""),
                )
                return true
            } catch (t: Throwable) {
                last = t
            }
        }
        HookAudit.record(owner.get(), "$className.$methodName", false)
        KdLog.w("hook failed $className.$methodName (tried ${HostMap.candidates(className)}): $last")
        return false
    }

    /**
     * Hook 一个**构造器**。
     *
     * 为什么单独一个函数：`Helpers.findAndHookMethod(cls, "<init>", args...)` 永远失败
     * —— 它按方法名查找，而构造器没有名字。必须走 `findAndHookConstructor`。
     * 这个坑此前一直没暴露，因为那条钩子所在的 `RC4Probe` 目标没被静态门禁覆盖。
     */
    fun hookCtor(
        className: String,
        vararg paramTypes: Class<*>?,
        cl: ClassLoader? = classLoader,
        gate: String? = null,
        onBefore: ((HookParam) -> Unit)? = null,
        onAfter: ((HookParam) -> Unit)? = null,
    ): Boolean {
        prefetchHostMap()
        val cb = callback(gate, onBefore, onAfter)
        val cands = HostMap.candidates(className)
        if (cands.isEmpty()) {
            HookAudit.recordSkipped(owner.get(), "$className.<init> (unmapped on ${HostMap.side()})")
            KdLog.i("hook ctor skipped $className.<init> (unmapped on ${HostMap.side()})")
            return false
        }
        var last: Throwable? = null
        for (cand in cands) {
            val tag = "$cand.<init>"
            try {
                val cls = Helpers.findClass(cand, cl)
                if (HostMap.verifyFingerprint(className, cls) == false) {
                    last = IllegalStateException("fingerprint mismatch: $cand")
                    HookAudit.recordSkipped(owner.get(), "$cand (fingerprint mismatch)")
                    continue
                }
                // 同 [hook]：返回 0 表示没有构造器匹配，不是"成功"。
                val n = Helpers.findAndHookConstructor(cand, cl, *paramTypes, cb)
                if (n <= 0) throw NoSuchMethodException("$cand.<init>: no constructor matched")
                HookAudit.record(owner.get(), tag, true)
                KdLog.d(
                    "hooked ctor $tag" +
                        (if (cand != className) " (from $className)" else "") +
                        (if (gate != null) " [gate=$gate]" else ""),
                )
                return true
            } catch (t: Throwable) {
                last = t
            }
        }
        HookAudit.record(owner.get(), "$className.<init>", false)
        KdLog.w("hook ctor failed $className.<init> (tried ${HostMap.candidates(className)}): $last")
        return false
    }

    /** Hook 一个类上所有同名方法（任何签名），统一回调。返回成功条数。 */
    fun hookAll(className: String, methodName: String, cl: ClassLoader? = classLoader, cb: MethodHook): Int {
        prefetchHostMap()
        val c = clazzOrNull(className, cl) ?: run {
            HookAudit.record(owner.get(), "$className.$methodName", false)
            return 0
        }
        // 构造器不在 declaredMethods 里 —— 2026-12-20 踩过：`hookAll(X, "<init>")`
        // 永远返回 0，日志只显示"装了 0 个"，看起来像类找不到，其实是遍历范围不对。
        // 注意要在 `HostMap.member()` 之前判断：那个翻译表里没有 `<init>`，
        // 会把名字原样返回，但下面的 declaredMethods 遍历照样找不到构造器。
        if (methodName == "<init>" || methodName == "<clinit>") {
            var ctorCount = 0
            for (ctor in c.declaredConstructors) {
                try { Bridge.hookMethod(ctor, cb); ctorCount++ } catch (_: Throwable) {}
            }
            HookAudit.record(owner.get(), "${c.name}.$methodName", ctorCount > 0)
            return ctorCount
        }
        // 方法名也可能随版本平移（`oo.f` 整类）。不翻译会钩到**同名但语义不同**的重载 ——
        // 2026-12-06 在 1890 上实测：`vm.g.z` 直接失败，而 `vm.g.m` 变成了
        // `m(String,RC4,Z)`（解密主路径），日志却显示"已装好"。
        val realName = HostMap.member(className, methodName)
        var n = 0
        for (m in c.declaredMethods) {
            if (m.name != realName) continue
            try { Bridge.hookMethod(m, cb); n++ } catch (_: Throwable) {}
        }
        HookAudit.record(owner.get(), "${c.name}.$realName", n > 0)
        return n
    }

    /** [hookAll] 的 before 版（观测用：只看参数、不改行为）；`gate` 语义同 [hook]。 */
    fun hookAllBefore(
        className: String,
        methodName: String,
        cl: ClassLoader? = classLoader,
        gate: String? = null,
        throwThrough: Boolean = false,
        cb: (HookParam) -> Unit,
    ): Int {
        prefetchHostMap()
        val c = clazzOrNull(className, cl) ?: run {
            HookAudit.record(owner.get(), "$className.$methodName", false)
            return 0
        }
        val cbObj = object : MethodHook() {
            override fun beforeHookedMethod(param: HookParam) {
                if (!gateOpen(gate)) return
                cb(param)
            }
        }
        // 构造器同样不在 declaredMethods 里（见 hookAll 里的说明）。
        if (methodName == "<init>" || methodName == "<clinit>") {
            var ctorCount = 0
            for (ctor in c.declaredConstructors) {
                try { Bridge.hookMethod(ctor, cbObj, throwThrough); ctorCount++ } catch (_: Throwable) {}
            }
            HookAudit.record(owner.get(), "${c.name}.$methodName", ctorCount > 0)
            return ctorCount
        }
        val realName = HostMap.member(className, methodName)
        var n = 0
        for (m in c.declaredMethods) {
            if (m.name != realName) continue
            try {
                Bridge.hookMethod(m, cbObj, throwThrough)
                n++
            } catch (_: Throwable) {}
        }
        HookAudit.record(owner.get(), "${c.name}.$realName", n > 0)
        return n
    }

    /** [hookAll] 的 after 版（与 [hookAllBefore] 成对命名，避免重载歧义）。 */
    fun hookAllAfter(
        className: String,
        methodName: String,
        cl: ClassLoader? = classLoader,
        gate: String? = null,
        onAfterCb: (HookParam) -> Unit,
    ): Int {
        prefetchHostMap()
        val c = clazzOrNull(className, cl) ?: run {
            HookAudit.record(owner.get(), "$className.$methodName", false)
            return 0
        }
        val realName = HostMap.member(className, methodName)
        var n = 0
        for (m in c.declaredMethods) {
            if (m.name != realName) continue
            try {
                Bridge.hookMethod(m, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!gateOpen(gate)) return
                        onAfterCb(param)
                    }
                })
                n++
            } catch (_: Throwable) {}
        }
        HookAudit.record(owner.get(), "${c.name}.$realName", n > 0)
        return n
    }
}
