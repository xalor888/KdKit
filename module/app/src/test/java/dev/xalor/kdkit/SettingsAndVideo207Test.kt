package dev.xalor.kdkit

import android.content.Intent
import dev.xalor.kdkit.config.KdConfigProvider
import dev.xalor.kdkit.features.host.SettingsEntry
import dev.xalor.kdkit.features.host.VideoExplainDownload
import dev.xalor.kdkit.util.RateLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 2.0.7 设置入口路由：所有模式优先拉起真 MainActivity，失败才回退内置页。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsEntryRouting207Test {

    @Before fun setUp() { RateLimit.reset() }

    @Test fun `launches real MainActivity with host extras and no fallback`() {
        val ctx = RuntimeEnvironment.getApplication()
        var launched: Intent? = null
        var fallbackCalls = 0
        SettingsEntry.openFrom(
            ctx,
            launch = { _, intent -> launched = intent },
            fallback = { fallbackCalls++; true },
        )
        val i = requireNotNull(launched) { "必须调用一次 startActivity" }
        assertEquals(SettingsEntry.MODULE_ACTIVITY, i.component?.className)
        assertEquals("io.github.xalor888.kdkit", i.component?.packageName)
        assertEquals(ctx.packageName, i.getStringExtra(SettingsEntry.EXTRA_HOST_PKG))
        assertTrue(i.getBooleanExtra(SettingsEntry.EXTRA_FROM_HOST, false))
        assertEquals(0, fallbackCalls)
    }

    @Test fun `falls back to in-app only when launching MainActivity throws`() {
        val ctx = RuntimeEnvironment.getApplication()
        var launchCalls = 0
        var fallbackCalls = 0
        RateLimit.reset()
        SettingsEntry.openFrom(
            ctx,
            launch = { _, _ -> launchCalls++; throw android.content.ActivityNotFoundException("no such pkg") },
            fallback = { fallbackCalls++; true },
        )
        assertEquals(1, launchCalls)
        assertEquals(1, fallbackCalls)
    }

    @Test fun `fallback works in any config channel including embedded`() {
        // 反向钉住 2.0.6 的 bug：内置通道不再提前短路到 InAppSettings。
        val ctx = RuntimeEnvironment.getApplication()
        var launchCalls = 0
        RateLimit.reset()
        SettingsEntry.openFrom(ctx, launch = { _, _ -> launchCalls++ }, fallback = { false })
        assertEquals(1, launchCalls)
    }

    @Test fun `default launch uses applicationContext so Activity override cannot swallow exception`() {
        // 2.0.7 实测根因：宿主 BaseCacheHybridActivity.startActivityForResult 会 catch 吞掉异常。
        // 默认 launch 必须调 applicationContext.startActivity（落到 ContextImpl），不走 Activity 的 startActivityForResult。
        var appContextCalls = 0
        var directActivityStartCalls = 0
        val base = RuntimeEnvironment.getApplication()
        val ctx = object : android.content.ContextWrapper(base) {
            override fun getApplicationContext(): android.content.Context {
                appContextCalls++
                return base
            }
            override fun startActivity(intent: Intent?) {
                directActivityStartCalls++
                throw AssertionError("不应直接调用 Activity.startActivity（会被宿主基类吞异常）")
            }
        }
        RateLimit.reset()
        SettingsEntry.openFrom(ctx, fallback = { false })
        assertEquals(1, appContextCalls)
        assertEquals(0, directActivityStartCalls)
    }
}

/** 2.0.7 KdConfigProvider：只暴露已知功能/子选项键，并支持宿主通过 call("set") 同步写。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KdConfigProvider207Test {

    @Test fun `query filters unknown keys and set call writes allowed ones`() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("kdkit", 0).edit()
            .clear()
            .putBoolean("rm_splash", false)
            .putBoolean("_internal", true)
            .putBoolean("totally_unknown_junk", true)
            .putString("ui_theme", "dark")
            .commit()

        val provider = Robolectric.buildContentProvider(KdConfigProvider::class.java).create().get()
        val uri = android.net.Uri.parse("content://io.github.xalor888.kdkit.config/config")
        val keys = mutableMapOf<String, String>()
        provider.query(uri, null, null, null, null)?.use { c ->
            while (c.moveToNext()) keys[c.getString(0)] = c.getString(2)
        }
        assertEquals("0", keys["rm_splash"])
        assertFalse(keys.containsKey("totally_unknown_junk"))
        assertFalse(keys.containsKey("_internal"))

        val extras = android.os.Bundle().apply {
            putString("json", "{\"block_ad_sdk\":true,\"unknown_key_xyz\":false}")
        }
        val res = provider.call("set", null, extras)
        assertEquals(1, res?.getInt("written"))
        val prefs = app.getSharedPreferences("kdkit", 0)
        assertTrue(prefs.getBoolean("block_ad_sdk", false))
        assertFalse(prefs.contains("unknown_key_xyz"))
    }
}

/** 2.0.7 下载播放列表解析（EXTINF 时长汇总 + 去查询串去重）。 */
class VideoExplainDownloadParse207Test {

    @Test fun `parseLeafSegments sums durations and dedupes by url without query`() {
        val m3u8 = "#EXTM3U\n#EXTINF:10.5,\na.ts?q=1\n#EXTINF:12.25,\nb.ts?q=2\n#EXT-X-ENDLIST"
        val parsed = VideoExplainDownload.parseLeafSegments(m3u8, "https://cdn.example.com/hls/x.m3u8")
        assertEquals(2, parsed.size)
        assertEquals("https://cdn.example.com/hls/a.ts?q=1", parsed["https://cdn.example.com/hls/a.ts"]?.first)
        val sum = parsed.values.sumOf { it.second }
        assertEquals(22.75, sum, 0.001)
        assertEquals(22, sum.toInt())
    }
}
