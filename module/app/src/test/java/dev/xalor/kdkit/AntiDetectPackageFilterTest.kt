package dev.xalor.kdkit

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.VersionedPackage
import dev.xalor.kdkit.config.KdConfig
import dev.xalor.kdkit.features.host.AntiDetect
import dev.xalor.kdkit.hook.HookParam
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * `AntiDetect` 的包名过滤在**真实 `ApplicationPackageManager`** 上的行为。
 *
 * 为什么不用纯 JVM 桩：`getPackageInfo(VersionedPackage, int)` 是 Android 11+ 才有的重载，
 * 而这次修复的核心正是"首参不是 String 时也要判断"。如果测试自己 new 一个假
 * `PackageManager`，它验证的只是"我们以为的签名"，不是系统真正的分派。
 *
 * 这里不能安装 libxposed 钩子（JVM 里没有框架），所以用 [HookParam] 复刻
 * `Bridge.dispatch` 的 before 语义：调用生产代码里的 `denyPackage`，它设了
 * `throwable` 就抛出（与 `dispatch` 的 `param.throwable?.let { throw it }` 逐字相同）。
 * 钩子安装本身由 `AntiDetect.selfCheck` 在真机上用同一组 API 对照。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AntiDetectPackageFilterTest {

    private val pm: PackageManager
        get() = RuntimeEnvironment.getApplication().packageManager

    private fun hookParam(method: String, vararg types: Class<*>, args: Array<Any?>): HookParam {
        val m = PackageManager::class.java.getMethod(method, *types)
        return HookParam(m, pm, args)
    }

    /** 与 `Bridge.dispatch` 相同的 before 语义：throwable 优先，否则执行原方法。 */
    private fun guardedGetPackageInfo(vp: VersionedPackage): PackageInfo {
        val p = hookParam(
            "getPackageInfo",
            VersionedPackage::class.java,
            Int::class.javaPrimitiveType!!,
            args = arrayOf(vp, 0),
        )
        AntiDetect.denyPackage(p, "getPackageInfo")
        p.throwable?.let { throw it }
        return pm.getPackageInfo(vp, 0)
    }

    @Test
    fun `VersionedPackage for the module throws NameNotFoundException`() {
        val vp = VersionedPackage(KdConfig.MODULE_PKG, 1)

        val e = assertThrows(PackageManager.NameNotFoundException::class.java) {
            guardedGetPackageInfo(vp)
        }
        assertEquals(KdConfig.MODULE_PKG, e.message)
    }

    @Test
    fun `VersionedPackage for a normal app is not blocked`() {
        // Robolectric 的 shadow 不实现 `getPackageInfo(VersionedPackage,int)`（会抛
        // UnsupportedOperationException），所以这里只断言"钩子没有拦截它" —— 这正是
        // 生产代码负责的部分；`String` 重载的真实透传由下面的用例覆盖。
        val p = hookParam(
            "getPackageInfo",
            VersionedPackage::class.java,
            Int::class.javaPrimitiveType!!,
            args = arrayOf(VersionedPackage("com.example.normal", 1), 0),
        )
        AntiDetect.denyPackage(p, "getPackageInfo")
        assertNull(p.throwable)
    }

    @Test
    fun `queryIntentActivities drops the module and keeps normal entries`() {
        val raw = listOf(
            resolveInfo(KdConfig.MODULE_PKG, "dev.xalor.kdkit.ui.MainActivity"),
            resolveInfo("com.example.normal", "com.example.normal.MainActivity"),
        )
        @Suppress("UNCHECKED_CAST")
        val filtered = AntiDetect.filterResolveInfos(raw, "queryIntentActivities") as List<ResolveInfo>
        assertEquals(1, filtered.size)
        assertEquals("com.example.normal", filtered[0].activityInfo.packageName)
        assertFalse(filtered.any { it.activityInfo.packageName == KdConfig.MODULE_PKG })
    }

    @Test
    fun `queryIntentActivities filters the real system result`() {
        // 真实 `queryIntentActivities` 的返回类型/元素形状由系统给；过滤器必须能吃下它。
        // Robolectric 里这个查询恰好返回模块自己的 launcher Activity —— 正是要被剔除的那条，
        // 于是"过滤前有、过滤后空"同时验证了输入形状与过滤效果。
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val raw = pm.queryIntentActivities(intent, 0)
        assertTrue("基线应能看到模块自己的 launcher", raw.any { it.activityInfo.packageName == KdConfig.MODULE_PKG })
        @Suppress("UNCHECKED_CAST")
        val filtered = AntiDetect.filterResolveInfos(raw, "queryIntentActivities") as List<ResolveInfo>
        assertTrue(filtered.none { it.activityInfo.packageName == KdConfig.MODULE_PKG })
    }

    @Test
    fun `queryIntentActivities without a hit returns the same instance`() {
        val list = listOf(
            resolveInfo("com.example.one", "com.example.one.Main"),
            resolveInfo("com.example.two", "com.example.two.Main"),
        )
        assertSame(list, AntiDetect.filterResolveInfos(list, "queryIntentActivities"))
    }

    @Test
    fun `framework managers are dropped too`() {
        val list = listOf(
            resolveInfo("org.lsposed.manager", "org.lsposed.manager.ui.activity.MainActivity"),
            resolveInfo("com.example.normal", "com.example.normal.MainActivity"),
        )
        @Suppress("UNCHECKED_CAST")
        val filtered = AntiDetect.filterResolveInfos(list, "queryIntentActivities") as List<ResolveInfo>
        assertEquals(1, filtered.size)
        assertEquals("com.example.normal", filtered[0].activityInfo.packageName)
    }

    @Test
    fun `string first argument still works`() {
        val p = hookParam(
            "getPackageInfo",
            String::class.java,
            Int::class.javaPrimitiveType!!,
            args = arrayOf(KdConfig.MODULE_PKG, 0),
        )
        AntiDetect.denyPackage(p, "getPackageInfo")
        assertTrue(p.throwable is PackageManager.NameNotFoundException)

        val normal = hookParam(
            "getPackageInfo",
            String::class.java,
            Int::class.javaPrimitiveType!!,
            args = arrayOf("com.example.normal", 0),
        )
        AntiDetect.denyPackage(normal, "getPackageInfo")
        assertNull(normal.throwable)
    }

    private fun resolveInfo(pkg: String, cls: String): ResolveInfo =
        ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = pkg
                name = cls
            }
        }
}
