package dev.xalor.kdkit

import dev.xalor.kdkit.features.host.AntiDetect
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.0.8 真实回归：下载器缓存文件 `cache/vedl/kdkit_*.ts` 因名字含 `kdkit` 被自家 `AntiDetect`
 * 的文件钩子回答成 `isFile=false`，导致重封装 MP4 回退成相册看不见的 `.ts`。
 * 本测试钉住：`runUnfiltered` 只在当前线程豁免、支持嵌套、异常后恢复，其它线程照常过滤。
 */
class AntiDetectOwnCallTest {

    private val path = "/data/user/0/com.kuaiduizuoye.scan/cache/vedl/kdkit_1798858754889.ts"

    @Test fun `own call bypasses file mark filtering on current thread only`() {
        assertFalse(AntiDetect.isOwnCall())
        assertTrue("默认应拦截含 kdkit 的路径", AntiDetect.blockedPath(path))

        AntiDetect.runUnfiltered {
            assertTrue(AntiDetect.isOwnCall())
            assertFalse("豁免内本模块文件不应被拦", AntiDetect.blockedPath(path))
            // 嵌套调用深度
            AntiDetect.runUnfiltered {
                assertFalse(AntiDetect.blockedPath(path))
            }
            assertTrue(AntiDetect.isOwnCall())
        }

        assertFalse("退出 runUnfiltered 后必须恢复原行为", AntiDetect.isOwnCall())
        assertTrue(AntiDetect.blockedPath(path))
    }

    @Test fun `other threads remain filtered while one thread is exempt`() {
        val otherThreadBlocked = AtomicBoolean(false)
        AntiDetect.runUnfiltered {
            val t = Thread {
                otherThreadBlocked.set(AntiDetect.blockedPath(path))
            }
            t.start()
            t.join()
        }
        assertTrue("其它线程（宿主 SDK）必须仍被过滤", otherThreadBlocked.get())
        assertFalse(AntiDetect.isOwnCall())
    }

    @Test fun `exception inside runUnfiltered restores depth`() {
        runCatching {
            AntiDetect.runUnfiltered {
                assertTrue(AntiDetect.isOwnCall())
                error("boom")
            }
        }
        assertFalse(AntiDetect.isOwnCall())
        assertTrue(AntiDetect.blockedPath(path))
    }
}
