package dev.xalor.kdkit.ui

import android.content.Context
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.config.KdConfigBridge

data class Health(val ok: Boolean, val line: String)

/**
 * 配置通道自检（现代 libxposed）。
 *
 * 旧实现读发布器写的 `kdkit_status.txt`（文件 + chmod 时代）。现代通道是
 * `XposedServiceHelper → IXposedService.updateRemotePreferences`，没有"发布文件"这一步，
 * 所以这里直接问 [KdConfigBridge]：服务绑没绑上、远程 store 里现在有多少项。
 */
internal fun channelHealth(ctx: Context): Health {
    val local = ctx.getSharedPreferences(KdConfig.PREFS_NAME, Context.MODE_PRIVATE).all
        .count { !it.key.startsWith("_") }
    val remote = KdConfigBridge.remoteSize()
    val fw = KdConfigBridge.frameworkLine()

    if (!KdConfigBridge.isReady()) {
        // 先看是不是「内置模式」：模块 dex 被塞进宿主 APK 时没有框架守护进程，
        // 宿主改从本应用的 ContentProvider 读开关，这条路是活的就不该报红。
        // 服务没绑上：可能是框架没启用模块，也可能只是 binder 还没到。
        return Health(
            false,
            if (local > 0) "本地 $local 项，远程通道未就绪 —— 在框架里启用模块后重开本应用"
            else "远程通道未就绪 —— 先在框架里启用模块，再打开一次本应用",
        )
    }
    if (remote == 0 && local > 0) {
        return Health(false, "远程 0 项 —— 点「立即同步」把本地 $local 项推给宿主")
    }
    val fwPart = fw?.let { " · $it" }.orEmpty()
    return Health(true, "远程配置 $remote 项$fwPart")
}
