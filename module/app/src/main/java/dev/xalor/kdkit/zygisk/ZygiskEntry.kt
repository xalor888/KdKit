package dev.xalor.kdkit.zygisk

import android.util.Log

/**
 * Zygisk loader 的 Kotlin 入口。
 *
 * native 侧（`module/zygisk/native/kdkit_zygisk.cpp`）在 `postAppSpecialize` 里用
 * `InMemoryDexClassLoader` 加载本 APK 的 dex，再反射调用 [attach]。
 *
 * [nativeInitHook] 与 [nativeHook] 由 `lsplant_bridge.cpp` 实现（LSPlant 6.4 + shadowhook）。
 * 两者都是 `@JvmStatic external`，所以要挂在 object 上，且名字必须与 C 侧
 * `Java_dev_xalor_kdkit_zygisk_ZygiskEntry_*` 逐字对应。
 */
object ZygiskEntry {
    private const val TAG = "KdKitZygisk"

    // 不要 System.loadLibrary：这个 .so 是 Zygisk 自己 dlopen 的，不在 APK 的 lib 目录里。
    // native 侧在加载完 dex 后会用 RegisterNatives 把下面两个方法绑上（见 lsplant_bridge.cpp）。

    /**
     * native 侧在 dex 加载完后调用。
     *
     * 这里先把自己 APK 的 native 库目录告诉 native：`liblsplant.so` / `libshadowhook.so`
     * 是随 APK 的 jniLibs 装进来的，系统解压到 `/data/app/.../lib/arm64/`，
     * 那正是宿主进程能读的位置。从 `/data/adb/modules/...` 直接 dlopen 会被 SELinux 拒。
     */
    @JvmStatic
    fun attach(processName: String) {
        Log.i(TAG, "attach process=$processName")
        // 拿**我们自己 APK** 的 nativeLibraryDir（`/data/app/.../io.github.xalor888.kdkit-xxx/lib/arm64`）。
        //
        // 2026-12-20 实测：`getSystemContext().packageManager.getApplicationInfo(...)` 返回 null
        // —— system context 的 PackageManager 有包可见性限制，查不到别的包。
        // 改成三级回退：
        //   ① 从 `/proc/self/maps` 找已加载的 kdkit .so 所在目录（最可靠，进程自己读过）
        //   ② 扫 `/data/app/*/io.github.xalor888.kdkit*/lib/arm64`（root 阶段能读）
        //   ③ 反射 getApplicationInfo（保留，某些 ROM 上能work）
        val libDir: String? = runCatching {
            // ① maps 里找
            runCatching {
                java.io.File("/proc/self/maps").readLines()
                    .firstOrNull { it.contains("io.github.xalor888.kdkit") && it.contains("/lib/") }
                    ?.substringAfterLast(' ')
                    ?.substringBeforeLast('/')
                    ?.takeIf { java.io.File(it).isDirectory }
            }.getOrNull()
            // ② 扫 /data/app —— 结构是 `/data/app/~~<hash>==/io.github.xalor888.kdkit-<hash>==/lib/arm64`，
            //    所以要下钻两层（第一层是 `~~xxx==` 这种安装会话目录）。
                ?: runCatching {
                    java.io.File("/data/app").listFiles()?.asSequence()
                        ?.flatMap { l1 -> l1.listFiles()?.asSequence() ?: emptySequence() }
                        ?.filter { it.name.startsWith("io.github.xalor888.kdkit") }
                        ?.map { java.io.File(it, "lib/arm64") }
                        ?.firstOrNull { it.isDirectory }
                        ?.absolutePath
                }.getOrNull()
            // ③ 反射
                ?: runCatching {
                    val at = Class.forName("android.app.ActivityThread")
                        .getMethod("currentActivityThread").invoke(null) ?: return@runCatching null
                    val ctx = at.javaClass.getMethod("getSystemContext").invoke(at)
                        as? android.content.Context ?: return@runCatching null
                    ctx.packageManager.getApplicationInfo("io.github.xalor888.kdkit", 0).nativeLibraryDir
                }.getOrNull()
        }.getOrNull()
        Log.i(TAG, "module nativeLibraryDir=$libDir")
        // **无条件**初始化：native 侧在 postAppSpecialize 里已经自己算好了
        // `kdkit_libs` 目录（`lib dir = /data/user/0/<pkg>/kdkit_libs`），
        // 依赖库也从 APK 解压到那里了。Kotlin 这边算不出 libDir 不影响初始化 ——
        // 之前 `if (libDir != null)` 把它挡住了（实测 libDir=null 导致 LSPlant 从没初始化）。
        if (libDir != null) nativeSetLibDir(libDir)
        Log.i(TAG, "calling nativeInitHook...")
        val ok = runCatching { nativeInitHook() }
            .onFailure {
                Log.e(TAG, "nativeInitHook threw: ${it.javaClass.name}: ${it.message}", it)
            }
            .getOrDefault(false)
        Log.i(TAG, "LSPlant init = $ok")
        if (ok) {
            // 把 LSPlant 包成 libxposed 的 XposedInterface，赋给 Hooks.iface ——
            // 这一步之后**所有 54 个功能**都能在 Zygisk 路径上工作，
            // 不需要改任何一个 feature（它们只依赖 `Bridge.hookMethod`）。
            // **用反射赋值**：`ZygiskEntry` 和 `Hooks` / `ZygiskXposed` 分在不同的 dex 里，
            // 直接写 `Hooks.iface = ZygiskXposed` 会让 R8 把 `XposedInterface` 的
            // 类型引用编进 ZygiskEntry 所在 dex 的常量池，而那个 dex 里没有这个类
            // ⇒ 运行时 `Failed resolution of: Lio/github/libxposed/api/XposedInterface;`
            //（实测）。反射走的是字符串，不产生跨 dex 的类型引用。
            runCatching {
                // **显式传自己的 ClassLoader**：默认 `Class.forName(name)` 用调用者的
                // loader，而 `ZygiskEntry`（classes.dex）和 `ZygiskXposed`（classes3.dex）
                // 虽然在同一个 InMemoryDexClassLoader 里，但跨 dex 的类解析在
                // 某些 ART 实现上会先查父 loader ⇒ `NoClassDefFoundError`。
                val cl = ZygiskEntry::class.java.classLoader
                val hooksCls = Class.forName("dev.xalor.kdkit.hook.Hooks", true, cl)
                val ifaceField = hooksCls.getDeclaredField("iface").apply { isAccessible = true }
                val impl = Class.forName("dev.xalor.kdkit.zygisk.ZygiskXposed", true, cl)
                val instance = impl.getField("INSTANCE").get(null)
                ifaceField.set(null, instance)
                Log.i(TAG, "Hooks.iface = ZygiskXposed（54 个功能走 LSPlant）")
                startHookCoreWhenReady(processName)
            }.onFailure {
                Log.e(TAG, "挂 Hooks.iface 失败: ${it.javaClass.simpleName}: ${it.message}")
                // 诊断：看看 loader 里到底有哪些类
                runCatching {
                    val cl = ZygiskEntry::class.java.classLoader
                    Log.i(TAG, "loader = ${cl?.javaClass?.name}")
                    for (probe in listOf(
                        "dev.xalor.kdkit.hook.Hooks",
                        "dev.xalor.kdkit.zygisk.ZygiskXposed",
                        "io.github.libxposed.api.XposedInterface",
                        "dev.xalor.kdkit.features.FeatureRegistry",
                    )) {
                        val ok = runCatching { Class.forName(probe, false, cl); true }.getOrDefault(false)
                        Log.i(TAG, "  probe $probe -> $ok")
                    }
                }
            }
        }
    }

    // ── 等宿主类加载器就绪后启动完整 HookCore ────────────────────────────────
    //
    // Zygisk 的 postAppSpecialize 早于 ActivityThread.handleBindApplication：这时
    // 宿主类加载器还不存在，HookCore.start 装不了任何功能钩子。以前只起 poller 装
    // 9 个 ArtMethod 硬桩（只有 video_explain_unlock），其余功能在 Zygisk 路径上
    // 根本没启动。现在轮询到宿主 PathClassLoader 后补一次 HookCore.start —— 让
    // Zygisk 与 LSPosed/Vector、LSPatch 等价地跑全部 54 个功能。
    //
    // 为什么用反射而不是直接调用：ZygiskEntry 与 HookCore 虽然同在 classes3.dex，
    // 但历史上跨 dex 类型引用被 R8 编到常量池后会报 NoClassDefFoundError；反射只传
    // 字符串，最稳（与上面挂 Hooks.iface 的做法一致）。

    private fun currentApplication(): android.app.Application? = runCatching {
        Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication")
            .invoke(null) as? android.app.Application
    }.getOrNull()

    /** 宿主 PathClassLoader：优先从 ActivityThread.mBoundApplication.info 取（Application 创建前）。 */
    private fun hostClassLoader(): ClassLoader? {
        currentApplication()?.let { app ->
            val cl = app.classLoader
            if (cl != null) return cl
        }
        return runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("currentActivityThread").invoke(null) ?: return@runCatching null
            val f = at.getDeclaredField("mBoundApplication").apply { isAccessible = true }
            val data = f.get(thread) ?: return@runCatching null
            val infoField = data.javaClass.getDeclaredField("info").apply { isAccessible = true }
            val info = infoField.get(data) ?: return@runCatching null
            val viaMethod = runCatching {
                info.javaClass.getMethod("getClassLoader").invoke(info) as? ClassLoader
            }.getOrNull()
            if (viaMethod != null) return@runCatching viaMethod
            runCatching {
                info.javaClass.getDeclaredField("mClassLoader").apply { isAccessible = true }
                    .get(info) as? ClassLoader
            }.getOrNull()
        }.getOrNull()
    }

    private fun startHookCoreWhenReady(processName: String) {
        Thread({
            var tries = 0
            while (tries++ < 1000) {
                val cl = hostClassLoader()
                if (cl != null) {
                    val selfCl = ZygiskEntry::class.java.classLoader
                    Log.i(TAG, "hostClassLoader ready (tries=$tries) -> HookCore.start")
                    var pc: ClassLoader? = selfCl
                    var depth = 0
                    while (pc != null && depth++ < 8) {
                        Log.i(TAG, "  self loader[$depth] = ${pc.javaClass.name} parent=${pc.parent?.javaClass?.name}")
                        pc = pc.parent
                    }
                    for (probe in listOf("kotlin.jvm.functions.Function1", "kotlin.jvm.internal.Intrinsics",
                            "io.github.libxposed.api.XposedInterface", "dev.xalor.kdkit.HookCore")) {
                        val ok = runCatching { Class.forName(probe, false, selfCl); true }.getOrDefault(false)
                        Log.i(TAG, "  probe $probe via selfCl -> $ok")
                    }
                    runCatching {
                        @Suppress("UNCHECKED_CAST")
                        val hc = Class.forName(
                            "dev.xalor.kdkit.HookCore", true, ZygiskEntry::class.java.classLoader,
                        )
                        val inst = hc.getField("INSTANCE").get(null)
                        val m = hc.getMethod(
                            "start", ClassLoader::class.java, android.content.Context::class.java,
                            String::class.java,
                        )
                        m.invoke(inst, cl, currentApplication(), processName)
                    }.onFailure {
                        Log.e(TAG, "HookCore.start failed: ${it.javaClass.simpleName}: ${it.message}", it)
                    }
                    return@Thread
                }
                try {
                    Thread.sleep(20)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
            Log.e(TAG, "hostClassLoader not found within 20s; HookCore not started")
        }, "KdKit-zygisk-hookcore").apply { isDaemon = true }.start()
    }

    /** 告诉 native 侧依赖库在哪个目录。 */
    @JvmStatic
    external fun nativeSetLibDir(dir: String)

    /** shadowhook 初始化 + LSPlant 初始化。true 表示后面可以 hook。 */
    @JvmStatic
    external fun nativeInitHook(): Boolean

    /** 钩一个方法；返回原方法（备份），失败返回 null。 */
    @JvmStatic
    external fun nativeHook(target: Any, hooker: Any, callback: Any): Any?

    /** 撤销一个钩子：把 `entry_point_` 写回备份。 */
    @JvmStatic
    external fun nativeUnhook(target: Any, backup: Any?)
}
