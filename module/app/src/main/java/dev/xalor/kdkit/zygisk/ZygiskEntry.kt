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
        // 用反射拿 ActivityThread（它是 @hide）：拿 system context 再查自己包名的
        // ApplicationInfo.nativeLibraryDir，就是 `/data/app/.../lib/arm64`。
        val libDir: String? = runCatching {
            val at = Class.forName("android.app.ActivityThread")
                .getMethod("currentActivityThread").invoke(null) ?: return@runCatching null
            val ctx = at.javaClass.getMethod("getSystemContext").invoke(at) as? android.content.Context
                ?: return@runCatching null
            ctx.packageManager.getApplicationInfo("io.github.xalor888.kdkit", 0).nativeLibraryDir
        }.getOrNull()
        Log.i(TAG, "module nativeLibraryDir=$libDir")
        if (libDir != null) nativeSetLibDir(libDir)
        val ok = runCatching { nativeInitHook() }.getOrDefault(false)
        Log.i(TAG, "LSPlant init = $ok")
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
}
