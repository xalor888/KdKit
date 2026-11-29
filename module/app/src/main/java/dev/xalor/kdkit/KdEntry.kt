package dev.xalor.kdkit

import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import dev.xalor.kdkit.hook.Hooks
import dev.xalor.kdkit.util.KdLog
import dev.xalor.kdkit.util.Xp

/**
 * 模块入口（**现代 libxposed API**）。
 *
 * ## 为什么从 `IXposedHookLoadPackage` 换成这个
 *
 * 经典入口（`assets/xposed_init` + `IXposedHookLoadPackage`）在 LSPosed 里被标成
 * *legacy*，UI 上直接写「此模块使用了已废弃且即将移除的功能」。现代入口是
 * `META-INF/xposed/java_init.list` 指向一个 `XposedModule` 子类，框架走
 * `onPackageLoaded` 回调 —— 也就是这里。
 *
 * ## 回调时机与启动顺序
 *
 * `onPackageLoaded` 在宿主 `Application` 构造**之前**、类加载器就绪之后调用，
 * 和经典 `handleLoadPackage` 的时机基本一致，所以原来"立刻装钩子"的策略不用改：
 * 到这时 hooks 已经能落在这个进程上，而我们依赖的宿主类名解析（`Xp.classLoader`）
 * 也可以马上进行。
 *
 * `isFirstPackage` 为 true 表示这是本模块在这个进程里第一次被加载（多进程宿主会
 * 每个进程各来一次）。
 */
class KdEntry : XposedModule() {

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        Hooks.iface = this
        KdLog.i("module loaded (api=${apiVersion}, framework=${frameworkName} ${frameworkVersion})")
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        // `ModuleLoadedParam` 先于本回调触发；这里再兜一次，避免框架顺序差异
        Hooks.iface = this

        // 只处理宿主。设置应用侧的配置写入**不靠注入**：`io.github.libxposed:service`
        // 会在 APK 里注册 `io.github.xalor888.kdkit.XposedService` provider，守护进程把
        // `IXposedService` binder 推进来，`MainActivity` 里 `startPublisher()` 即可。
        // （旧实现靠 hook 自己的 `Application.onCreate`，那是 `xposedsharedprefs`
        // 发布文件时代的产物，现代模块下多余。）
        if (param.packageName == TARGET) {
            KdLog.i("injected: pkg=${param.packageName} first=${param.isFirstPackage}")
            Xp.classLoader = param.defaultClassLoader
            HookCore.start(param.defaultClassLoader, null, param.packageName)
        }
    }

    private companion object {
        const val TARGET = "com.kuaiduizuoye.scan"
    }
}
