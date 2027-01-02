package dev.xalor.kdkit.features.host

import dev.xalor.kdkit.hook.HookParam
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import dev.xalor.kdkit.hook.MethodHook
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdOption
import dev.xalor.kdkit.features.Category
import dev.xalor.kdkit.features.SwitchFeature
import dev.xalor.kdkit.util.GatePolicy
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.RateLimit
import dev.xalor.kdkit.util.Xp
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 反检测：既中和宿主自带的 Java 反调试看门狗，也把**环境探测面**（包名 / 文件 / `su` /
 * Xposed 类 / `/proc/self/maps`）按"干净设备"回答。
 *
 * ### 一、宿主自带看门狗（原有，未改语义）
 *
 * `AntiDebugThread`（`dj.f.b(Context)` 里 new 出来的线程，每 800 ms 轮询一次）会做两个判断，
 * 任一为真就 `System.exit(0)`：
 *
 *   1. `android.os.Debug.isDebuggerConnected()`
 *   2. `dj.f.d()` —— 读 `/proc/<pid>/status`，`TracerPid != 0` 就认为被调试/被注入
 *
 * 另：`dj.f.b()` 入口还有一次 `dj.f.c(ctx)`（`ApplicationInfo.flags & FLAG_DEBUGGABLE`）。
 * 该功能把这三个判断按"干净"返回，轮询线程因此永不触发退出——Frida / 调试器可以正常附加。
 *
 * ### 二、环境探测面（2026-11-14 新增）
 *
 * 宿主里跑着两套第三方风控 SDK，它们不看调试器，而是查"这台设备上装了/加载了什么"：
 *
 * | SDK | 类 | 探测 |
 * |---|---|---|
 * | 快手 Weapon | `com.kuaishou.weapon.p0.an` | `ClassLoader.loadClass("de.robv.android.xposed.XposedBridge")`、`Bridge.jar`、包名集合 |
 * | 快手 Weapon | `com.kuaishou.weapon.p0.ac` / `z` | `FileReader("/proc/self/maps")` + `BufferedReader.readLine()` 扫映射 |
 * | 快手 Weapon | `com.kuaishou.weapon.p0.aj` / `af` | `System.getenv("PATH")`、`su`、`su -v`、`/sbin/.magisk`、`/proc/<pid>/mounts` |
 * | 快手 Weapon | `com.kuaishou.weapon.p0.ak` | `data/dalvik-cache/xposed_*.dex` |
 * | KSAd | `com.kwad.sdk.utils.s$e$1/2` | `getPackageInfo("de.robv.android.xposed.installer")`、栈帧里的 `Bridge.main` |
 * | 百度 MobAds | `...mobads...DeviceUtils` | `/sbin/.magisk`、`/data/adb/magisk` |
 *
 * 因此这里在**框架层**（`java.io.File` / `java.lang.Runtime` / `java.lang.Class` /
 * `PackageManager` 实现类 / `BufferedReader`）统一回答干净结果，而不是逐个去钩混淆过的
 * SDK 内部方法——后者一换版本就静默失效，且每个 SDK 都有一套。
 *
 * 每一条都满足四条约束：
 *  1. **静态可解析的钩点**（框架类，`cl = null`；由 `kit/scripts/check_hook_targets.py`
 *     判为 `OK(platform)`）；
 *  2. `gate = id` —— 开关关掉时回调不执行，原方法照跑（热开关，不必重启宿主）；
 *  3. **白名单**：只对"模块/框架/su 探测"命中的输入返回假值，其余一律透传；
 *  4. **失败不影响宿主**：装钩子与回调体都有兜底，异常只降级为日志（[warn] 限流）。
 *
 * 覆盖面还可以按向量关掉（`anti_detect_vectors`，见 [options]）——排查"是不是我这条
 * 过滤把宿主弄坏了"时，不必整体关功能。
 */
object AntiDetect : SwitchFeature(
    id = "anti_detect",
    title = "反调试检测绕过",
    summary = "让宿主自带的 AntiDebugThread 判定为干净，并过滤包名/文件/su 探测/Xposed 类/maps 五类环境探测",
    category = Category.HOST,
    defaultOn = true,
    hot = true,
) {
    /** 非 boolean 只告警一次，避免每次调用都刷日志。 */
    private val nonBooleanWarned = AtomicBoolean(false)

    private val ownCallDepth = object : ThreadLocal<Int>() {
        override fun initialValue(): Int = 0
    }

    /**
     * 模块自身读写产物文件时的豁免（仅当前线程，深度计数支持嵌套，异常安全恢复）。
     *
     * 2.0.8 实测根因：`PATH_MARKS` 含 `"kdkit"`，`VideoExplainDownload` 往 `cache/vedl/kdkit_*.ts`
     * 写临时文件后查 `isFile()`，被我们自己的 `AntiDetect` 回答成 `false`，MP4 重封装第一步就误判
     * “输入文件不存在”而回退存成相册看不见的 `.ts`。宿主风控 SDK 在其它线程查询不受影响。
     */
    fun <T> runUnfiltered(block: () -> T): T {
        ownCallDepth.set(ownCallDepth.get() + 1)
        return try {
            block()
        } finally {
            ownCallDepth.set(ownCallDepth.get() - 1)
        }
    }

    internal fun isOwnCall(): Boolean = ownCallDepth.get() > 0

    // ── 覆盖面（子选项）───────────────────────────────────────────────
    private const val VECTOR_KEY = "anti_detect_vectors"
    private const val VECTOR_DEFAULT = "pkg,file,exec,class,maps,prop"

    /**
     * 2026-11-29 之前的默认串。
     *
     * 老用户设备上 `anti_detect_vectors` 已经落盘成这串字面量；新加的 `prop` 向量
     * （`SystemProperties.get` 的 `ro.debuggable` / `ro.secure` 等）如果不做这层映射，
     * 升级后会**静默不生效**，而 UI 上开关仍是"开"。只有"恰好等于旧默认值"才升级，
     * 用户自己改过的串一律尊重。
     */
    private const val VECTOR_LEGACY_DEFAULT = "pkg,file,exec,class,maps"

    override val options: List<KdOption> = listOf(
        KdOption(
            key = VECTOR_KEY,
            title = "反检测覆盖面",
            summary = "逗号分隔：pkg 包名 / file 文件 / exec su 探测 / class Xposed 类 / maps 进程映射 / " +
                "prop 系统属性；" +
                "all=全开，留空=只保留反调试（用来二分定位「哪条过滤影响了宿主」）",
            kind = KdOption.Kind.STRING,
            default = VECTOR_DEFAULT,
        ),
    )

    @Volatile private var vectorSrc: String? = null
    @Volatile private var vectorSet: Set<String> = emptySet()

    /**
     * 某个向量是否开启。
     *
     * 热路径（`File.exists` 每个进程上万次）上只做**一次字符串比较 + 一次 set 查找**：
     * 配置串没变就不重新切分。`KdConfig.getString` 自带 TTL 缓存，切开关 2 秒内生效。
     */
    private fun vectorOn(name: String): Boolean {
        val stored = KdConfig.getString(VECTOR_KEY, VECTOR_DEFAULT)
        val raw = if (stored == VECTOR_LEGACY_DEFAULT) VECTOR_DEFAULT else stored
        if (raw != vectorSrc) {
            vectorSet = raw.split(',', ';', ' ', '|')
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .toSet()
            vectorSrc = raw
        }
        return name in vectorSet || "all" in vectorSet
    }

    override fun install() {
        var n = 0
        // **`gate = id` 必须传**（2026-11-04 修，代码审查 P2-13 / 目标里的"关不掉的功能"）。
        //
        // 这个功能是 `hot = true`，而 `BaseFeature.enable()` 的判据是
        // `if (!hot && !shouldRun()) return` —— **hot 直接绕过配置检查**，
        // 于是它无论如何都会装钩子。对"读侧"功能这没问题（回调里判 isOn 就行），
        // 但这个功能的钩子是**写侧**：它们把 `isDebuggerConnected()`、
        // `TracerPid`、`FLAG_DEBUGGABLE` 统统改成 false ——
        // **用户把 `antidetect` 关掉之后，它照样在骗 App。**
        //
        // 症状：UI 上开关是关的，App 侧行为完全不变。这一类缺陷不会报错，
        // 只会让人觉得"这个开关没用"。
        // 1) android.os.Debug.isDebuggerConnected() -> false （boot 类，用 boot ClassLoader）
        if (Xp.hook("android.os.Debug", "isDebuggerConnected", cl = null, gate = id, onBefore = {
            it.result = false
            note("Debug.isDebuggerConnected")
        })) n++

        // 2) lk.f.d() -> false：TracerPid 解析
        if (Xp.hook("dj.f", "d", cl = Xp.classLoader, gate = id, onBefore = {
            it.result = false
            note("lk.f.d (TracerPid)")
        })) n++

        // 3) 同义的 synthetic bridge（不同 ROM/构建可能走这条）
        //
        // **只在目标是 boolean 时**才置 false：`hookAll` 钩的是同名**全部重载**，
        // 一旦某个重载返回别的类型，写 false 会让调用方拿到一个 `Boolean.FALSE`
        // 而不是它期望的类型 —— 与"只改判定、不动其它逻辑"的自述冲突（审查 P2-11）。
        // 现状（7.9.0）：`dj.f.a()` 只有一个重载且返回 `Z`，见 check_hook_result_types.py。
        val bridge = Xp.hookAll("dj.f", "a", cl = Xp.classLoader, cb = object : MethodHook() {
            override fun beforeHookedMethod(param: HookParam) {
                // `hookAll` 没有 gate 形参 ⇒ 回调里自己判（与上面三个 hook 的语义一致）。
                if (!KdConfig.isOn(id, GatePolicy.defaultFor(id))) return
                if (!Xp.returnsBoolean(param)) {
                    if (nonBooleanWarned.compareAndSet(false, true)) {
                        KdLog.w("AntiDetect: dj.f.a 现在返回非 boolean ⇒ 跳过不改（否则会污染调用方）")
                    }
                    return
                }
                param.result = false
                note("lk.f.a bridge")
            }
        })

        // 4) 可调试标志判定（release 包恒为 false，留着防御性兜底）
        if (Xp.hook("dj.f", "c", android.content.Context::class.java, cl = Xp.classLoader, gate = id, onBefore = {
            it.result = false
            note("lk.f.c (FLAG_DEBUGGABLE)")
        })) n++

        // 5) 环境探测面（五类向量，逐类独立安装）
        n += installProbes()

        KdLog.i("AntiDetect installed ($n direct hooks + $bridge bridge)")
        // 7.13.0 的 `AntiDebugThread` 仍在 `mg.g.a.run()`：每 800ms 查 `Debug.isDebuggerConnected()`，
        // 再查 `mg.g.d()` 的 `TracerPid`。两处都由本功能的第 1/2 条钩子中和；
        // 这行把"本版本实际用的混淆类名"写进日志，换版排障时不用再翻 smali。
        KdLog.i("AntiDetect: host watchdog = mg.g (AntiDebugThread, TracerPid via mg.g.d)")
        // 6) 装机自检：等宿主起来后，用**宿主自己的 API**问一遍环境，
        //    把每条过滤的"过滤后结果"写一行 —— 这是"钩子真的生效"的进程内证据。
        //    对照面（包到底装没装、/data/adb 在不在）由 `adb shell` 另行取证。
        scheduleSelfCheck()
    }

    // ── 五类环境探测 ──────────────────────────────────────────────────

    /**
     * 逐向量安装。**每一类都在自己的 `safe()` 里**：一类装不上（框架类被厂商改签名、
     * 某个 loader 不让钩）不该拖累另外四类，更不该让 `enable()` 抛出。
     */
    private fun installProbes(): Int {
        var n = 0
        // 每个向量装了几条要单独可读：全部加总成一个数字时，"某个向量一条都没装上"
        // 会淹没在总数里，而它恰恰是最常见的失效形态（类名对不上 / 方法被内联）。
        val per = LinkedHashMap<String, Int>()
        fun vector(name: String, block: () -> Int) {
            if (!vectorOn(name)) return
            val k = safe(name, block)
            per[name] = k
            n += k
        }
        vector("pkg") { installPackageFilters() }
        vector("file") { installFileFilters() + installNioFilters() }
        vector("exec") { installExecFilters() }
        vector("maps") { installMapsFilters() }
        vector("prop") { installPropFilters() }
        // **类过滤必须最后装**：装完它之后，`de.robv.android.xposed.*` 的解析会被拦。
        // 前面的安装过程（`Xp.hook*`）要反射 `XposedHelpers`/`MethodHook` 等类，
        // 先装就会把自己也拦掉（症状是后面每条钩子都"装不上"且不报原因）。
        vector("class") { installClassFilters() }
        KdLog.i("AntiDetect vectors: " + per.entries.joinToString(" ") { "${it.key}=${it.value}" })
        return n
    }

    private inline fun safe(name: String, block: () -> Int): Int =
        try {
            block()
        } catch (t: Throwable) {
            KdLog.e("AntiDetect: $name 过滤装不上，跳过（宿主行为不变）", t)
            0
        }

    // ── (1) 包名：getInstalledPackages / getInstalledApplications / getPackageInfo ──

    private fun installPackageFilters(): Int {
        var k = 0
        k += Xp.hookAllAfter("android.app.ApplicationPackageManager", "getInstalledPackages", cl = null, gate = id) { p ->
            runCatching { p.result = filterPkgList(p.result, "getInstalledPackages") }
                .onFailure { warn("pkg.list", it) }
        }
        k += Xp.hookAllAfter("android.app.ApplicationPackageManager", "getInstalledApplications", cl = null, gate = id) { p ->
            runCatching { p.result = filterPkgList(p.result, "getInstalledApplications") }
                .onFailure { warn("pkg.apps", it) }
        }
        // `throwThrough = true`：这两个回调**故意抛 `NameNotFoundException`**。默认的
        // `PROTECTIVE` 会把它当"钩子写错了"吞掉、继续执行原方法，宿主拿到的仍是真实结果
        // （2026-12-14 真机自检 `versionedPackage blocked=false(no exception)` 就是这么来的）。
        k += Xp.hookAllBefore("android.app.ApplicationPackageManager", "getPackageInfo", cl = null, gate = id, throwThrough = true) { p ->
            runCatching { denyPackage(p, "getPackageInfo") }.onFailure { warn("pkg.info", it) }
        }
        k += Xp.hookAllBefore("android.app.ApplicationPackageManager", "getApplicationInfo", cl = null, gate = id, throwThrough = true) { p ->
            runCatching { denyPackage(p, "getApplicationInfo") }.onFailure { warn("pkg.appinfo", it) }
        }
        // `queryIntentActivities` 是另一条独立的包名探测面：宿主问“谁能处理这个 Intent”，
        // 模块的启动 Activity 会出现在返回列表里。WeKit 的 `EnvironmentHider` 同样单独
        // 过滤这个 API（`C6316iR.java:89-127` 逐个取 `activityInfo.packageName`）。
        // 不按首参类型分派：它的所有重载都是 `(Intent, int/flags)`，after 只看返回列表。
        k += Xp.hookAllAfter("android.app.ApplicationPackageManager", "queryIntentActivities", cl = null, gate = id) { p ->
            runCatching { p.result = filterResolveInfos(p.result, "queryIntentActivities") }
                .onFailure { warn("pkg.intent", it) }
        }
        return k
    }

    /** 模块自身 + 常见框架/管理器包。**精确名或前缀**，不做子串匹配（子串会误伤正常 App）。 */
    private val PKG_MARKS = arrayOf(
        "de.robv.android.xposed",
        "com.saurik.substrate",
        "org.lsposed",
        "io.github.lsposed",
        "com.elderdrivers.riru",
        "org.meowcat.edxposed",
        "com.topjohnwu.magisk",
        "me.weishu.kernelsu",
        "com.rifsxd.ksunext",
        "me.bmax.apatch",
        "eu.chainfire.supersu",
        "com.koushikdutta.superuser",
        "com.thirdparty.superuser",
    )

    private fun blockedPkg(name: String?): Boolean {
        if (name.isNullOrEmpty()) return false
        if (name.contains("kdkit", ignoreCase = true)) return true
        for (m in PKG_MARKS) if (name == m || name.startsWith("$m.")) return true
        return false
    }

    private fun pkgOf(o: Any?): String? = when (o) {
        is PackageInfo -> o.packageName
        is ApplicationInfo -> o.packageName
        else -> null
    }

    /**
     * `getPackageInfo` / `getApplicationInfo` 的首参可能是 `String`，也可能是
     * Android 11+ 的 `VersionedPackage`（`getPackageInfo(VersionedPackage, int)`）。
     *
     * 这里用反射取 `.getPackageName()`，而不是直接 `is VersionedPackage`：
     * 模块 minSdk 26，直接引用 API 29 的类会在这个方法首次执行时触发类校验；
     * 反射只在它真的出现时才解析，旧宿主上零成本。
     */
    internal fun packageNameOf(arg: Any?): String? {
        if (arg is String) return arg
        if (arg == null || arg.javaClass.name != "android.content.pm.VersionedPackage") return null
        return runCatching {
            arg.javaClass.getMethod("getPackageName").invoke(arg) as? String
        }.getOrNull()
    }

    /** 命中则返回**去掉命中项的新列表**；没命中返回原对象（不复制、不改调用方的数据）。 */
    private fun filterPkgList(src: Any?, what: String): Any? {
        val list = src as? List<*> ?: return src
        var hit = false
        for (e in list) if (blockedPkg(pkgOf(e))) { hit = true; break }
        if (!hit) return src
        val out = ArrayList<Any?>(list.size)
        var dropped = 0
        for (e in list) {
            if (blockedPkg(pkgOf(e))) dropped++ else out.add(e)
        }
        fnote("$what -$dropped")
        return out
    }

    /** `queryIntentActivities` 的返回列表：按 `activityInfo.packageName` 剔除模块/框架项。 */
    internal fun filterResolveInfos(src: Any?, what: String): Any? {
        val list = src as? List<*> ?: return src
        var hit = false
        for (e in list) if (blockedPkg(resolvePkg(e))) { hit = true; break }
        if (!hit) return src
        val out = ArrayList<Any?>(list.size)
        var dropped = 0
        for (e in list) {
            if (blockedPkg(resolvePkg(e))) dropped++ else out.add(e)
        }
        fnote("$what -$dropped")
        return out
    }

    private fun resolvePkg(o: Any?): String? = (o as? ResolveInfo)?.activityInfo?.packageName

    /** `getPackageInfo("de.robv...")` 在真机上就是 `NameNotFoundException`，这里保持一致。 */
    internal fun denyPackage(p: HookParam, what: String) {
        val name = packageNameOf(p.args.firstOrNull()) ?: return
        if (!blockedPkg(name)) return
        p.throwable = PackageManager.NameNotFoundException(name)
        fnote("$what $name")
    }

    // ── (2) 文件：exists / isFile / isDirectory / list / listFiles ──────────

    private fun installFileFilters(): Int {
        var k = 0
        // 热路径（每次 `File.exists()` 都走这里）：不用 runCatching ——
        // `runCatching` 每次调用都分配一个 `Result`，`File.exists` 在真实 App 里是
        // 每秒数百次级别的调用，这个分配白拿。改成裸 try/catch，零分配。
        k += Xp.hookAllBefore("java.io.File", "exists", cl = null, gate = id) { p ->
            try {
                denyFile(p, "exists")
            } catch (t: Throwable) {
                warn("file.exists", t)
            }
        }
        // 热路径（每次 `File.isFile()` 都走这里）：不用 runCatching ——
        // `runCatching` 每次调用都分配一个 `Result`，`File.exists` 在真实 App 里是
        // 每秒数百次级别的调用，这个分配白拿。改成裸 try/catch，零分配。
        k += Xp.hookAllBefore("java.io.File", "isFile", cl = null, gate = id) { p ->
            try {
                denyFile(p, "isFile")
            } catch (t: Throwable) {
                warn("file.isfile", t)
            }
        }
        k += Xp.hookAllBefore("java.io.File", "isDirectory", cl = null, gate = id) { p ->
            runCatching { denyFile(p, "isDirectory") }.onFailure { warn("file.isdir", it) }
        }
        k += Xp.hookAllAfter("java.io.File", "list", cl = null, gate = id) { p ->
            runCatching {
                val dir = p.thisObject as? File ?: return@runCatching
                val got = p.result as? Array<*> ?: return@runCatching
                if (blockedPath(dir.path)) {
                    p.result = emptyArray<String>()
                    fnote("File.list ${dir.path}")
                    return@runCatching
                }
                var hit = false
                for (e in got) if (e is String && blockedPath(e)) { hit = true; break }
                if (!hit) return@runCatching
                val out = ArrayList<String>(got.size)
                for (e in got) if (e is String && !blockedPath(e)) out.add(e)
                p.result = out.toTypedArray()
                fnote("File.list ${dir.path} -${got.size - out.size}")
            }.onFailure { warn("file.list", it) }
        }
        k += Xp.hookAllAfter("java.io.File", "listFiles", cl = null, gate = id) { p ->
            runCatching {
                val dir = p.thisObject as? File ?: return@runCatching
                val got = p.result as? Array<*> ?: return@runCatching
                if (blockedPath(dir.path)) {
                    p.result = emptyArray<File>()
                    fnote("File.listFiles ${dir.path}")
                    return@runCatching
                }
                var hit = false
                for (e in got) if (e is File && blockedPath(e.path)) { hit = true; break }
                if (!hit) return@runCatching
                val out = ArrayList<File>(got.size)
                for (e in got) if (e is File && !blockedPath(e.path)) out.add(e)
                p.result = out.toTypedArray()
                fnote("File.listFiles ${dir.path} -${got.size - out.size}")
            }.onFailure { warn("file.listFiles", it) }
        }
        return k
    }

    // ── (2b) NIO：Files.exists / readAllLines / lines ─────────────────────

    /**
     * `java.nio.file.Files` 是 `java.io.File` 之外的**第二条文件通道**。
     *
     * 只钩 `File.exists()` 挡不住 `Files.exists(Paths.get("/data/adb"))` —— 后者直接走
     * `UnixFileSystem`，与 `File` 完全不相交。7.11.2 的百度 MobAds 设备指纹就用 NIO 路径；
     * 之前审计把它归在"非 Java 通道"里，其实 Java 侧就能补上。
     *
     * 只做**读侧**：存在性查询返回 false，`readAllLines` 过滤敏感行。不碰写操作。
     */
    private fun installNioFilters(): Int {
        var k = 0
        val existsHooks = arrayOf("exists", "isDirectory", "isRegularFile", "isSymbolicLink")
        for (name in existsHooks) {
            k += Xp.hookAllBefore("java.nio.file.Files", name, cl = null, gate = id) { p ->
                runCatching {
                    val path = p.args.firstOrNull()?.toString() ?: return@runCatching
                    if (!blockedPath(path)) return@runCatching
                    p.result = false
                    fnote("Files.$name $path")
                }.onFailure { warn("nio.$name", it) }
            }
        }
        k += Xp.hookAllAfter("java.nio.file.Files", "readAllLines", cl = null, gate = id) { p ->
            runCatching {
                val path = p.args.firstOrNull()?.toString() ?: return@runCatching
                val src = p.result as? List<*> ?: return@runCatching
                val isMaps = path.contains("/proc/") && path.contains("maps")
                if (!isMaps && !blockedPath(path)) return@runCatching
                var dropped = 0
                val out = ArrayList<String>(src.size)
                for (e in src) {
                    val line = e as? String
                    if (line != null && blockedPath(line)) dropped++ else if (line != null) out.add(line)
                }
                if (dropped == 0) return@runCatching
                p.result = out
                fnote("Files.readAllLines $path -$dropped")
            }.onFailure { warn("nio.readAllLines", it) }
        }
        k += Xp.hookAllAfter("java.nio.file.Files", "lines", cl = null, gate = id) { p ->
            runCatching {
                val path = p.args.firstOrNull()?.toString() ?: return@runCatching
                val isMaps = path.contains("/proc/") && path.contains("maps")
                if (!isMaps && !blockedPath(path)) return@runCatching
                val src = p.result as? java.util.stream.Stream<*> ?: return@runCatching
                @Suppress("UNCHECKED_CAST")
                p.result = (src as java.util.stream.Stream<String>)
                    .filter { line -> !blockedPath(line) }
                fnote("Files.lines $path")
            }.onFailure { warn("nio.lines", it) }
        }
        return k
    }

    /** `File.exists/isFile/isDirectory` 命中敏感路径 ⇒ 按"不存在"回答。 */
    private fun denyFile(p: HookParam, what: String) {
        val f = p.thisObject as? File ?: return
        if (!blockedPath(f.path)) return
        p.result = false
        fnote("File.$what ${f.path}")
    }

    /**
     * 路径标记。**全部忽略大小写比较**（宿主里 `Bridge.jar` 与 `xposed` 两种写法都有）。
     *
     * `/data/adb` 是 Magisk / KernelSU / APatch 的公共根，比逐个列 `magisk` 目录更稳。
     */
    private val PATH_MARKS = arrayOf(
        "kdkit",
        "xposed",
        "de.robv",
        "magisk",
        "/data/adb",
        "frida",
        "substrate",
        "lsposed",
        "riru",
        "edxp",
        "zygisk",
        "apatch",
    )

    internal fun blockedPath(p: String): Boolean {
        if (isOwnCall()) return false
        for (m in PATH_MARKS) if (p.contains(m, ignoreCase = true)) return true
        // `su` 二进制本身不带任何关键字：7.11.2 的 Weapon 用
        // `File("/system/xbin", "su").exists()` / `File("/sbin/su")` 逐个目录试，
        // 路径里只有 `/system/xbin/su`。只认**文件名恰好是 root 工具名**，
        // 不做子串匹配（`/system/bin/supersu_helper` 之类不会被误伤）。
        return isRootBinaryPath(p)
    }

    private val ROOT_BINARIES = setOf("su", "magisk", "ksud", "supersu", "daemonsu")

    private fun isRootBinaryPath(p: String): Boolean {
        val name = p.substringAfterLast('/').trim().lowercase()
        if (name !in ROOT_BINARIES) return false
        val dir = p.substringBeforeLast('/', "")
        // `File.list()` 返回的是**裸条目名**（`"su"`），没有目录前缀；这种也要挡。
        if (dir.isEmpty()) return true
        // 有目录时只挡系统 bin 目录；`/sdcard/su` 这种用户自己的文件不动。
        return dir == "/sbin" || dir.endsWith("/bin") || dir.endsWith("/xbin") ||
            dir.startsWith("/system") || dir.startsWith("/data/local") ||
            dir.startsWith("/debug_ramdisk")
    }

    // ── (3) su 探测：Runtime.exec / ProcessBuilder.start ──────────────────

    /**
     * 假的 `Process`：`exitValue()/waitFor() = 1`（非 0 = "没 root"），三个流都是空的。
     *
     * 为什么返回假进程而不是抛异常：探测代码通常写成
     * `try { p = exec("su"); p.waitFor(); ... } catch (IOException ignored) {}`，
     * 抛异常也会被吞；但**不写 try 的调用方**（少数）会因此崩掉。
     * 返回非 0 退出码在两种写法下都等价于"没有 root"，且不会把异常漏到宿主栈上。
     */
    private class ProbeProcess : Process() {
        private fun empty(): java.io.InputStream = java.io.ByteArrayInputStream(ByteArray(0))
        override fun getOutputStream(): java.io.OutputStream = java.io.ByteArrayOutputStream(0)
        override fun getInputStream(): java.io.InputStream = empty()
        override fun getErrorStream(): java.io.InputStream = empty()
        override fun waitFor(): Int = 1
        override fun exitValue(): Int = 1
        override fun isAlive(): Boolean = false
        override fun destroy() {}
    }

    private fun installExecFilters(): Int {
        var k = 0
        k += Xp.hookAllBefore("java.lang.Runtime", "exec", cl = null, gate = id) { p ->
            runCatching {
                val cmd = commandOf(p.args.firstOrNull()) ?: return@runCatching
                if (!isRootProbe(cmd) && !isSdkShellProbe(cmd)) return@runCatching
                p.result = ProbeProcess()
                fnote("Runtime.exec(${cmd.take(40)})")
            }.onFailure { warn("exec.runtime", it) }
        }
        k += Xp.hookAllBefore("java.lang.ProcessBuilder", "start", cl = null, gate = id) { p ->
            runCatching {
                val pb = p.thisObject as? ProcessBuilder ?: return@runCatching
                val cmd = pb.command().joinToString(" ")
                if (!isRootProbe(cmd) && !isSdkShellProbe(cmd)) return@runCatching
                p.result = ProbeProcess()
                fnote("ProcessBuilder.start(${cmd.take(40)})")
            }.onFailure { warn("exec.pb", it) }
        }
        return k
    }

    private fun commandOf(arg: Any?): String? = when (arg) {
        is String -> arg
        is Array<*> -> arg.joinToString(" ") { it?.toString() ?: "" }
        else -> null
    }

    /**
     * 只认**明确是 root 探测**的命令形态（白名单），其余一律放行：
     *
     *  * 首 token 的 basename ∈ {su, magisk, ksud, supersu, daemonsu}（`/system/xbin/su -c id` 命中）；
     *  * 首 token 是 `which` / `type` / `command -v` 且参数是 `su`；
     *  * 含 `su -c` / `su -v` / `su --version`（宿主自己的 `sh -c`、`getprop`、`logcat` 不碰）。
     */
    private fun isRootProbe(cmd: String): Boolean {
        val c = cmd.trim()
        if (c.isEmpty()) return false
        val head = c.substringBefore(' ').substringBefore('\t').substringAfterLast('/').lowercase()
        if (head == "su" || head == "magisk" || head == "ksud" || head == "supersu" || head == "daemonsu") {
            return true
        }
        val low = c.lowercase()
        return low.startsWith("which su") || low.startsWith("command -v su") ||
            low.startsWith("type su") || low.contains("su -c") ||
            low.contains("su -v") || low.contains("su --version")
    }

    /** 只认真正的 shell 解释器（`toybox sh` 也算），不碰 `sh -c` 之外的普通子进程。 */
    private fun isShellCommand(cmd: String): Boolean {
        val c = cmd.trim().lowercase()
        if (c.isEmpty()) return false
        val head = c.substringBefore(' ').substringAfterLast('/')
        if (head in SHELL_NAMES) return true
        return head == "toybox" && c.split(' ').getOrNull(1) == "sh"
    }

    private val SHELL_NAMES = setOf("sh", "bash", "ash", "mksh", "dash")

    /**
     * `Runtime.exec("sh")` + 往 stdin 写 `su -v` / ` which su ` 的探测（7.11.2 的
     * `com.kuaishou.weapon.p0.aa.b(String)` 就是这种形态）。
     *
     * 命令串本身看不出是 root 探测（首 token 是 `sh`），所以只能看**调用方**：
     * 栈上出现风控 SDK 的包名才拦截。宿主自己的 `CpuMonitor` 也起 `sh` 读 /proc，
     * 但它不在这些包名下，因此不受影响 —— 这是"只挡探测、不动宿主功能"的边界。
     */
    private fun isSdkShellProbe(cmd: String): Boolean {
        if (!isShellCommand(cmd)) return false
        return callerIsRiskSdk()
    }

    private val RISK_SDK_PREFIX = arrayOf(
        "com.kuaishou.weapon",
        "com.kwad.",
        "com.baidu.mobads",
        "com.baidu.techain",
    )

    private fun callerIsRiskSdk(): Boolean {
        val frames = Thread.currentThread().stackTrace
        var i = 0
        while (i < frames.size && i < 32) {
            val cls = frames[i].className
            for (p in RISK_SDK_PREFIX) if (cls.startsWith(p)) return true
            i++
        }
        return false
    }

    // ── (3b) 系统属性：ro.debuggable / ro.secure / ro.kernel.qemu ─────────

    /**
     * 7.11.2 的 Weapon 用反射读 `android.os.SystemProperties`（`p0.aj.d()/e()` 读
     * `ro.secure` / `ro.debuggable`，`kwad` 的模拟器判定读 `ro.kernel.qemu`）。
     * 这不是文件、不是包名、也不是 exec —— 前五类向量全都看不到它。
     *
     * 只改写**安全标志**这一类键，且值固定成真机常见值；`ro.build.*` 之类只改会暴露
     * debug/test 的几项。其它键原样透传（宿主大量读 `ro.miui.*` 做机型适配）。
     */
    private val PROP_CLEAN = mapOf(
        "ro.debuggable" to "0",
        "ro.secure" to "1",
        "ro.adb.secure" to "1",
        "ro.kernel.qemu" to "0",
        "ro.boot.qemu" to "0",
        "service.adb.root" to "0",
        "ro.build.tags" to "release-keys",
        "ro.build.type" to "user",
        "ro.boot.verifiedbootstate" to "green",
        "ro.boot.flash.locked" to "1",
        "ro.boot.veritymode" to "enforcing",
    )

    private fun installPropFilters(): Int {
        var k = 0
        k += Xp.hookAllBefore("android.os.SystemProperties", "get", cl = null, gate = id) { p ->
            runCatching {
                val key = p.args.firstOrNull() as? String ?: return@runCatching
                val clean = PROP_CLEAN[key] ?: return@runCatching
                p.result = clean
                fnote("SystemProperties.get $key")
            }.onFailure { warn("prop.get", it) }
        }
        k += Xp.hookAllBefore("android.os.SystemProperties", "getInt", cl = null, gate = id) { p ->
            runCatching {
                val key = p.args.firstOrNull() as? String ?: return@runCatching
                val clean = PROP_CLEAN[key]?.toIntOrNull() ?: return@runCatching
                p.result = clean
                fnote("SystemProperties.getInt $key")
            }.onFailure { warn("prop.getint", it) }
        }
        return k
    }

    // ── (4) Xposed 类：Class.forName / ClassLoader.loadClass ─────────────

    /**
     * 模块自己要用、且**必须在过滤器安装之前**解析好的框架类。
     *
     * 否则（LSPosed 里模块的 ClassLoader 以宿主 loader 为 parent）：装完过滤器后模块自己
     * 去解析 `XposedHelpers` 会被同一条规则拦掉 —— 症状是后面每条钩子静默失败。
     */
    private val SELF_CLASSES = arrayOf(
        // 迁到 libxposed 后要预热的是**我们的**钩子层，不是老的 de.robv.*
        "dev.xalor.kdkit.hook.Bridge",
        "dev.xalor.kdkit.hook.Helpers",
        "dev.xalor.kdkit.hook.MethodHook",
        "dev.xalor.kdkit.hook.MethodReplacement",
        "io.github.libxposed.api.XposedInterface",
    )

    /** 模块自己的 ClassLoader：它对 [SELF_CLASSES] 的解析一律放行。 */
    private val selfLoader: ClassLoader? = AntiDetect::class.java.classLoader

    private fun installClassFilters(): Int {
        for (c in SELF_CLASSES) runCatching { Class.forName(c) }
        var k = 0
        // **`Class.forName` 一律不钩（2026-11-15 真机两次实证）**
        //
        // 现象 1（启动期）：DProtect 的 `InitializationProvider` 在安装期间反射调
        // `Class.forName`，此时栈上拿不到 caller ClassLoader ⇒ 连 `androidx.emoji2`
        // 都抛 ClassNotFound ⇒ 启动崩溃。当时的对策是"延后 15 秒再装"。
        //
        // 现象 2（延后装也不行）：15 秒后装上，`com.zybang.camera.activity.SearchCameraSDKActivity`
        // 启动时 `tu.b.i()` 里的 `Class.forName("com.zybang.camera.strategy.cameramode.ScanCameraStrategy")`
        // 抛 ClassNotFoundException ⇒ `Unable to start activity` ⇒ **拍题页直接崩/黑屏**，
         // 用户看到的就是"拍完题回不去"。把模块卸掉后同一路径正常启动（对照实验已做）。
        //
        // 结论：`Class.forName` 的单参重载依赖 native 栈上的 caller loader，被 hook 之后
        // 这条语义不可靠，**不是"什么时候装"的问题，装了就一定会坏**。而
        // `ClassLoader.loadClass` 显式带着 this(loader)，语义不受 hook 影响 —— 风控 SDK
        // 探针用的正是 `ClassLoader.getSystemClassLoader().loadClass(...)`，只钩这个就够。
        // 详见 `work/anti_detect_audit.md` §验证。
        // 同 `getPackageInfo`：命中时**故意抛 `ClassNotFoundException`**，必须 PASSTHROUGH。
        k += Xp.hookAllBefore("java.lang.ClassLoader", "loadClass", cl = null, gate = id, throwThrough = true) { p ->
            runCatching { denyClass(p, "ClassLoader.loadClass", true) }.onFailure { warn("class.load", it) }
        }
        // 栈帧扫描：KSAd 的 `HookDetection` 会遍历 `Thread.getStackTrace()`，只要有一帧
        // 是 `de.robv.android.xposed.XposedBridge` 就判定已注入。类加载过滤挡不住它 ——
        // 帧里的类名是**字符串**，不需要成功加载类。
        k += Xp.hookAllAfter("java.lang.Thread", "getStackTrace", cl = null, gate = id) { p ->
            runCatching {
                val src = p.result as? Array<*> ?: return@runCatching
                val out = filterFrames(src) ?: return@runCatching
                p.result = out
                fnote("Thread.getStackTrace -${src.size - out.size}")
            }.onFailure { warn("class.stack", it) }
        }
        k += Xp.hookAllAfter("java.lang.Thread", "getAllStackTraces", cl = null, gate = id) { p ->
            runCatching {
                val src = p.result as? Map<*, *> ?: return@runCatching
                var dropped = 0
                val out = LinkedHashMap<Any?, Any?>(src.size)
                for ((t, frames) in src) {
                    val arr = frames as? Array<*> ?: run { out[t] = frames; continue }
                    val filtered = filterFrames(arr)
                    if (filtered == null) out[t] = frames else {
                        dropped += arr.size - filtered.size
                        out[t] = filtered
                    }
                }
                if (dropped == 0) return@runCatching
                p.result = out
                fnote("Thread.getAllStackTraces -$dropped")
            }.onFailure { warn("class.stacks", it) }
        }
        // **`Throwable.getStackTrace()` 是另一条独立通道**（2026-11-29 补）：
        // 7.11.2 的 `com.kuaishou.weapon.p0.aj.k()` 与 `kwad` 的
        // `com.kwad.sdk.utils.s$e$2.cH()` 都是 `new Exception(); throw; catch; getStackTrace()`，
        // 完全不经过 `Thread.getStackTrace`。只钩后者等于没挡这两家最直接的检测。
        k += Xp.hookAllAfter("java.lang.Throwable", "getStackTrace", cl = null, gate = id) { p ->
            runCatching {
                val src = p.result as? Array<*> ?: return@runCatching
                val out = filterFrames(src) ?: return@runCatching
                p.result = out
                fnote("Throwable.getStackTrace -${src.size - out.size}")
            }.onFailure { warn("class.trace", it) }
        }
        return k
    }

    /** 命中框架帧就返回过滤后的新数组；没命中返回 null（不复制）。 */
    private fun filterFrames(src: Array<*>): Array<StackTraceElement>? {
        var hit = false
        for (e in src) {
            val cls = (e as? StackTraceElement)?.className ?: continue
            if (isHookClassName(cls) || cls.contains("kdkit", ignoreCase = true)) { hit = true; break }
        }
        if (!hit) return null
        val out = ArrayList<StackTraceElement>(src.size)
        for (e in src) {
            val f = e as? StackTraceElement ?: continue
            if (!isHookClassName(f.className) && !f.className.contains("kdkit", ignoreCase = true)) out.add(f)
        }
        return out.toTypedArray()
    }

    /**
     * 命中框架类名 ⇒ 按真机语义抛 `ClassNotFoundException`。
     *
     * `loadClass` 额外做两件事（比 `forName` 多一层顾忌）：
     *  1. 请求方是**模块自己的 loader** 就放行 —— 否则模块自己的类解析会被自己拦掉；
     *  2. 只拦"宿主 loader（= 进程的 system ClassLoader）"发起的解析：
     *     风控 SDK 用的正是 `ClassLoader.getSystemClassLoader().loadClass(...)`。
     */
    private fun denyClass(p: HookParam, what: String, isLoadClass: Boolean) {
        val name = p.args.firstOrNull() as? String ?: return
        if (!isHookClassName(name)) return
        if (isLoadClass) {
            if (p.thisObject === selfLoader) return
            if (p.thisObject !== Xp.classLoader) return
        } else {
            // `forName(String, boolean, ClassLoader)`：显式指定模块自己的 loader 就放行，
            // 与 loadClass 同一条豁免（三参数重载才看得到 loader）。
            if (p.args.getOrNull(2) === selfLoader) return
        }
        p.throwable = ClassNotFoundException(name)
        fnote("$what $name")
    }

    private fun isHookClassName(n: String): Boolean {
        if (n.startsWith("de.robv.android.xposed")) return true
        if (n.startsWith("com.saurik.substrate")) return true
        if (n.startsWith("com.elderdrivers.riru")) return true
        if (n.startsWith("org.lsposed") || n.startsWith("io.github.lsposed")) return true
        if (n.startsWith("org.meowcat.edxposed")) return true
        return n.contains("XposedBridge") || n.contains("XposedHelpers")
    }

    // ── (5) /proc/self/maps 行过滤（只过滤读，不动进程）────────────────────

    /** 当前线程是否正处在"读 /proc/self/maps 族"的窗口里。 */
    private val mapsWindow = ThreadLocal<Boolean>()

    /** 当前线程是否正处在"读 /proc/<pid>/status"的窗口里（TracerPid 在这里）。 */
    private val statusWindow = ThreadLocal<Boolean>()

    /** 跳过循环的重入深度（避免 after 钩子里再调原方法时无限递归）。 */
    private val skipDepth = ThreadLocal<Int>()

    private fun installMapsFilters(): Int {
        var k = 0
        // 窗口起点：真机上两条 SDK 路径都是 FileReader(String) / FileInputStream(File) 起手
        // （`com/kuaishou/weapon/p0/z`: FileReader("/proc/self/maps")；`.../ac`: FileInputStream）。
        k += Xp.hookCtor("java.io.FileReader", String::class.java, cl = null, gate = id, onBefore = { p ->
            runCatching { markMaps(p) }.onFailure { warn("maps.reader", it) }
        }).let { if (it) 1 else 0 }
        k += Xp.hookCtor("java.io.FileReader", File::class.java, cl = null, gate = id, onBefore = { p ->
            runCatching { markMaps(p) }.onFailure { warn("maps.reader.f", it) }
        }).let { if (it) 1 else 0 }
        k += Xp.hookCtor("java.io.FileInputStream", String::class.java, cl = null, gate = id, onBefore = { p ->
            runCatching { markMaps(p) }.onFailure { warn("maps.stream", it) }
        }).let { if (it) 1 else 0 }
        k += Xp.hookCtor("java.io.FileInputStream", File::class.java, cl = null, gate = id, onBefore = { p ->
            runCatching { markMaps(p) }.onFailure { warn("maps.stream.f", it) }
        }).let { if (it) 1 else 0 }
        k += Xp.hookAllAfter("java.io.BufferedReader", "readLine", cl = null, gate = id) { p ->
            runCatching { filterMapsLine(p) }.onFailure { warn("maps.line", it) }
        }
        return k
    }

    private fun markMaps(p: HookParam) {
        val path = when (val a = p.args.firstOrNull()) {
            is String -> a
            is File -> a.path
            else -> return
        }
        if (!path.contains("/proc/")) return
        if (path.contains("maps")) mapsWindow.set(true)
        // 7.11.2 的 Weapon `p0.ab` 读 `/proc/<pid>/status` 找 TracerPid；
        // Bugly / MobAds 也读同一个文件（VmSize / Threads），所以这里**只改那一行**。
        if (path.endsWith("/status")) statusWindow.set(true)
    }

    /**
     * 丢掉命中的行 —— 做法是**继续读下一行**，而不是把行改成空串（空串会被"逐行解析"的
     * 代码当成一条合法但字段为空的映射记录）。
     *
     * 读完（`readLine()` 返回 null）就把窗口关掉：maps 只读一次，窗口随之结束，
     * 之后同一线程上任何读文件都不再被扫描。
     */
    private fun filterMapsLine(p: HookParam) {
        if (statusWindow.get() == true) {
            filterStatusLine(p)
            return
        }
        if (mapsWindow.get() != true) return
        val line = p.result as? String
        if (line == null) {
            mapsWindow.set(false) // EOF：窗口结束
            return
        }
        if (!blockedPath(line)) return
        if ((skipDepth.get() ?: 0) > 0) return // 重入：这一次是我们自己发起的读
        val m = p.method as? java.lang.reflect.Method ?: return
        var cur: String? = line
        var dropped = 0
        while (cur != null && blockedPath(cur) && dropped < 64) {
            skipDepth.set(1)
            cur = try {
                m.invoke(p.thisObject) as? String
            } finally {
                skipDepth.set(0)
            }
            dropped++
        }
        p.result = cur
        fnote("maps dropped $dropped line(s)")
    }

    /**
     * `/proc/<pid>/status` 里的 `TracerPid:` 行改写为 0。
     *
     * **不能丢行**：探测代码通常是 `readLine()` 循环 + `line.contains("TracerPid")`，
     * 丢行会让它读到 EOF 拿到 null 再 NPE（Weapon 的 catch 会把它记成
     * `RISK_EXCEPTION_HAPPEN`，反而更像"环境异常"）。改写值则与"没被调试"完全一致。
     */
    private fun filterStatusLine(p: HookParam) {
        val line = p.result as? String
        if (line == null) {
            statusWindow.set(false) // EOF：窗口结束
            return
        }
        if (!line.startsWith("TracerPid")) return
        val clean = "TracerPid:\t0"
        if (line == clean) return
        p.result = clean
        fnote("status TracerPid -> 0")
    }

    // ── 装机自检：把"过滤后的回答"写一行 ────────────────────────────────

    /**
     * 6 秒后跑一次（等 `Application.onCreate` 与包管理器就绪）。
     *
     * 自检**走的是宿主自己的 API**（`PackageManager.getInstalledPackages`、`File.exists`、
     * `Runtime.exec`、`Class.forName`），因此它测的是"钩子是否真的改变了下游结果"，
     * 而不是"我有没有装上钩子"。同一份环境用 `adb shell` 另取一次真值，
     * 两边的差值就是这份过滤的净效果。
     */
    private fun scheduleSelfCheck() {
        runCatching {
            // **必须跑在后台线程**：`selfCheck` 里有 `Runtime.exec("su").waitFor()`，
            // 它会 fork 一个子进程并阻塞等待。之前用 Handler 投到主线程，`su` 弹授权框
            // 或迟迟不返回时，主线程直接卡死 —— ANR trace 里能看到
            // `UNIXProcess.waitFor ← AntiDetect.selfCheck ← Handler.dispatchMessage`。
            // 自检只是观测，没有任何"必须在主线程"的理由。
            Thread({
                try {
                    // 两次：t+6s（`Class.forName` 过滤还**没**装，作为基线）与 t+25s（装完之后）。
                    // 两行差异就是"延时装上的 forName 过滤真的改变了结果"的证据。
                    Thread.sleep(6_000)
                    runCatching { selfCheck("t+6s") }.onFailure { warn("selfcheck.run", it) }
                    Thread.sleep(19_000)
                    runCatching { selfCheck("t+25s") }.onFailure { warn("selfcheck.run2", it) }
                } catch (_: InterruptedException) {
                    // 进程要退出，放弃剩余自检
                }
            }, "kdkit-selfcheck").apply { isDaemon = true }.start()
        }.onFailure { warn("selfcheck.post", it) }
    }

    private fun selfCheck(whenTag: String) {
        val ctx = actCurrentApplication() ?: run {
            KdLog.w("AntiDetect selfcheck: 还拿不到 Application，跳过")
            return
        }
        val pm = ctx.packageManager
        val pkgs = runCatching { pm.getInstalledPackages(0) }.getOrNull()
        val seesModule = pkgs?.any { it.packageName == KdConfig.MODULE_PKG }
        val seesFramework = pkgs?.any { it.packageName.startsWith("de.robv.android.xposed") || it.packageName.startsWith("org.lsposed") }
        val adbDir = runCatching { File("/data/adb").exists() }.getOrDefault(false)
        val kdkitUnderDataApp = runCatching { File("/data/app").list()?.any { it.contains("kdkit") } }.getOrDefault(false)
        val suExit = runCatching { Runtime.getRuntime().exec("su").waitFor() }.getOrDefault(-999)
        val forNameOk = runCatching { Class.forName("de.robv.android.xposed.XposedBridge"); true }.getOrDefault(false)
        // 属性向量只改「读到的值」，所以必须**从宿主进程里读一次**才算证据：
        // 反射路径与 Weapon 用的完全一致（`Class.forName("android.os.SystemProperties")`
        // → `getMethod("get", String::class.java)`），返回值被改写就说明过滤真的生效。
        val propDebug = runCatching {
            val c = Class.forName("android.os.SystemProperties")
            val m = c.getMethod("get", String::class.java)
            m.invoke(null, "ro.debuggable") as? String
        }.getOrNull()
        val propSecure = runCatching {
            val c = Class.forName("android.os.SystemProperties")
            val m = c.getMethod("get", String::class.java)
            m.invoke(null, "ro.secure") as? String
        }.getOrNull()
        // Android 11+ 的 `getPackageInfo(VersionedPackage, int)` 是独立的探测面：
        // 走反射调用，旧系统（< 29）上返回 null，不会因为类不存在而抛。
        val versioned = runCatching {
            if (android.os.Build.VERSION.SDK_INT < 29) return@runCatching "n/a(<29)"
            val vpCls = Class.forName("android.content.pm.VersionedPackage")
            val vp = vpCls.getConstructor(String::class.java, Int::class.javaPrimitiveType)
                .newInstance(KdConfig.MODULE_PKG, 1)
            val m = pm.javaClass.getMethod("getPackageInfo", vpCls, Int::class.javaPrimitiveType)
            try {
                m.invoke(pm, vp, 0)
                "false(no exception)"
            } catch (e: java.lang.reflect.InvocationTargetException) {
                val c = e.cause
                if (c is PackageManager.NameNotFoundException) "true" else "false(${c?.javaClass?.name})"
            }
        }.getOrElse { "error(${it.javaClass.simpleName})" }
        // 模块自己的 launcher Activity 必须从 `queryIntentActivities` 的结果里消失。
        // 用 setPackage 把查询范围缩到模块本身：过滤前它必然有 1 条，过滤后 0 条 ——
        // 这比“全量 launcher 列表里没有模块”更强，后者可能本来就没被列出来。
        val intentDropped = runCatching {
            val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                .setPackage(KdConfig.MODULE_PKG)
            pm.queryIntentActivities(intent, 0).isEmpty()
        }.getOrNull()
        KdLog.i(
            "AntiDetect selfcheck[$whenTag]: pkgs=${pkgs?.size} seesModule=$seesModule seesFramework=$seesFramework " +
                "/data/adb=$adbDir /data/app~kdkit=$kdkitUnderDataApp exec(su).exit=$suExit forName(XposedBridge)=$forNameOk " +
                "prop(ro.debuggable)=$propDebug prop(ro.secure)=$propSecure " +
                "versionedPackage blocked=$versioned intentActivities dropped=$intentDropped",
        )
    }

    // ── 日志：命中不刷屏 ────────────────────────────────────────────────

    private fun warn(where: String, t: Throwable) {
        if (RateLimit.every("antidetect.warn.$where", 60_000)) KdLog.w("AntiDetect: $where 过滤异常（已降级）：$t")
    }

    /**
     * 过滤类命中：**按通道**各记前 [MAX_FILTER_LOG] 条，之后每 5 分钟一条心跳。
     *
     * 通道 = `what` 的第一个词（`File.exists` / `Files.readAllLines` / `SystemProperties.get` …）。
     * 为什么不能全局计数：`File.exists /su` 一轮探测就能刷掉 8 条额度，后面的向量
     * （属性、maps、栈帧）即使真的命中，日志里也只剩每 5 分钟一行心跳 ——
     * 排查时会误判成"这个向量没装上"（2026-11-29 就这样误判过一次）。
     */
    private fun fnote(what: String) {
        val channel = what.substringBefore(' ')
        val k = filterHits.computeIfAbsent(channel) { AtomicInteger(0) }.incrementAndGet()
        totalFilterHits.incrementAndGet()
        if (k <= MAX_FILTER_LOG) {
            KdLog.i("AntiDetect: filtered $what (#$k on $channel)")
            return
        }
        if (RateLimit.every("antidetect.filter.heartbeat.$channel", 300_000)) {
            KdLog.i("AntiDetect: filter heartbeat $channel #$k ($what)")
        }
    }

    private val filterHits = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
    private val totalFilterHits = AtomicInteger(0)
    private val MAX_FILTER_LOG = 8

    /**
     * 看门狗每 800ms 轮询一次、每次都问同一批判定点 ⇒ 日志量是"时间 × 4"。
     * 旧实现每条都写一行（一天下来几十万行）。现在：前 6 条逐条记（证明四个判定点都被中和），
     * 之后每 5 分钟一条心跳（证明它**持续**在工作，而不是只在启动时生效过一次）。
     */
    private fun note(what: String) {
        val k = hits.incrementAndGet()
        if (k <= MAX_LOG) {
            KdLog.i("AntiDetect: neutralised $what (#$k)")
            return
        }
        if (RateLimit.every("antidetect.heartbeat", 300_000)) {
            KdLog.i("AntiDetect: heartbeat #$k (still neutralising $what)")
        }
    }

    private val hits = AtomicInteger(0)
    private val MAX_LOG = 6

}

/** 当前进程的 Application（现代 API 不再提供 `AndroidAppHelper`）。反射取，避免隐藏 API 依赖。 */
private fun actCurrentApplication(): android.app.Application? = runCatching {
    val c = Class.forName("android.app.ActivityThread")
    c.getMethod("currentApplication").invoke(null) as? android.app.Application
}.getOrNull()
