package dev.xalor.kdkit

import dev.xalor.kdkit.util.TtlCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 热开关 TTL 读的**成本**（2026-11-23 性能轮）。
 *
 * 为什么要有这条：验收要求“高频回调里的 TTL 读”有可复现计时，而不是只说“很快”。
 * [TtlCache] 是纯 Kotlin，没有 Android 依赖，所以可以在 JVM 单测里直接跑：
 * 预热 10 万次后连续读 100 万次，除以次数得到 ns/op。测试同时断言语义（读到的值正确）。
 *
 * 阈值取 2µs/op —— 比实测高两个数量级，只用来抓“有人把 TTL 读实现成文件/同步 IO”
 * 这类退化，不把机器差异当失败。
 */
class TtlCachePerfTest {

    @Test
    fun `warm read stays under 2 us per op`() {
        val cache = TtlCache<Boolean>()
        cache.ttlMs = 60_000
        cache.put("rm_splash", true, 1_000)

        var warm = 0
        repeat(100_000) { i ->
            if (cache.get("rm_splash", 2_000L + (i % 1_000), { false }) == true) warm++
        }
        assertEquals("预热阶段也必须命中缓存", 100_000, warm)

        val ops = 1_000_000
        var hits = 0
        val started = System.nanoTime()
        repeat(ops) {
            if (cache.get("rm_splash", 2_000, { false }) == true) hits++
        }
        val elapsedNs = System.nanoTime() - started
        val nsPerOp = elapsedNs / ops
        val ms = String.format("%.1f", elapsedNs / 1e6)
        println("TtlCache warm get: $nsPerOp ns/op ($ops ops in $ms ms)")
        assertEquals(ops, hits)
        assertTrue("warm read should stay under 2us/op, was $nsPerOp ns", nsPerOp < 2_000)
    }
}
