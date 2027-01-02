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
        // 没有 libxposed 守护进程（LSPatch 内嵌 / Zygisk）时，宿主走的是 KdConfigProvider
        // 主动拉取通道；探一次本应用 Provider 可读就不该报红让用户"在框架里启用模块"。
        val providerReadable = runCatching {
            ctx.contentResolver.query(
                android.net.Uri.parse(dev.xalor.kdkit.config.KdConfigPush.PROVIDER_URI),
                arrayOf("key"), null, null, null,
            )?.let { c -> c.close(); true } ?: false
        }.getOrDefault(false)
        if (providerReadable) {
            return Health(true, "内置 Provider 通道就绪 · 本地 $local 项（宿主自动同步，约 1~2 秒生效）")
        }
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
