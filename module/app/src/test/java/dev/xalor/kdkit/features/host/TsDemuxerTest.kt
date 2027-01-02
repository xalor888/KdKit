package dev.xalor.kdkit.features.host

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TsDemuxerTest {
    private class CollectingListener : TsDemuxer.Listener {
        var vConfig: TsDemuxer.VideoConfig? = null
        var aConfig: TsDemuxer.AudioConfig? = null
        val vTimes = ArrayList<Long>()
        val aTimes = ArrayList<Long>()
        val vBytes = ArrayList<ByteArray>()
        val aBytes = ArrayList<ByteArray>()
        val vKeys = ArrayList<Boolean>()
        val vCts = ArrayList<Long>()
        var tracksVideo = false
        var tracksAudio = false

        override fun onTracksKnown(hasVideo: Boolean, hasAudio: Boolean) {
            tracksVideo = hasVideo
            tracksAudio = hasAudio
        }
        override fun onVideoConfig(config: TsDemuxer.VideoConfig) { vConfig = config }
        override fun onAudioConfig(config: TsDemuxer.AudioConfig) { aConfig = config }
        override fun onSample(track: Int, data: ByteArray, timeUs: Long, isKeyFrame: Boolean, ctsOffset90k: Long) {
            if (track == TsDemuxer.TRACK_VIDEO) {
                vTimes.add(timeUs); vBytes.add(data); vKeys.add(isKeyFrame); vCts.add(ctsOffset90k)
            } else {
                aTimes.add(timeUs); aBytes.add(data)
            }
        }
    }

    private fun clipBytes(): ByteArray {
        val res = javaClass.classLoader!!.getResourceAsStream("vedl_sample_clip.ts")
        assertNotNull("缺少测试资源 vedl_sample_clip.ts", res)
        return res!!.use { it.readBytes() }
    }

    private fun nalTypesFromAnnexB(sample: ByteArray): List<Int> {
        assertTrue("Annex-B 样本必须以 00 00 00 01 开头", sample.size > 4 &&
            sample[0].toInt() == 0 && sample[1].toInt() == 0 && sample[2].toInt() == 0 && sample[3].toInt() == 1)
        val types = ArrayList<Int>()
        val startPositions = ArrayList<Int>()
        var i = 0
        while (i + 3 < sample.size) {
            if (sample[i].toInt() == 0 && sample[i + 1].toInt() == 0 && sample[i + 2].toInt() == 0 && sample[i + 3].toInt() == 1) {
                startPositions.add(i + 4)
                i += 4
            } else i++
        }
        assertTrue("至少包含 1 个 4 字节起始码", startPositions.isNotEmpty())
        for (idx in startPositions.indices) {
            val from = startPositions[idx]
            var to = if (idx + 1 < startPositions.size) startPositions[idx + 1] - 4 else sample.size
            while (to > from && sample[to - 1].toInt() == 0) to--
            assertTrue("Annex-B NAL 非空", to > from)
            types.add(sample[from].toInt() and 0x1F)
        }
        return types
    }

    @Test fun `detects 188-byte TS layout and rejects non-TS`() {
        val clip = clipBytes()
        assertTrue(TsDemuxer.looksLikeTs(clip))
        assertEquals(0 to 188, TsDemuxer.detectLayout(clip, clip.size))
        val mp4Like = ByteArray(2048).also { it[4] = 'f'.code.toByte(); it[5] = 't'.code.toByte(); it[6] = 'y'.code.toByte(); it[7] = 'p'.code.toByte() }
        assertFalse(TsDemuxer.looksLikeTs(mp4Like))
    }

    @Test fun `demuxes real H264 High B-frame plus AAC stream with exact SPS dimensions and monotonic DTS`() {
        val clip = clipBytes()
        val l = CollectingListener()
        val stats = ByteArrayInputStream(clip).use { TsDemuxer.demux(it, l) }
        assertTrue(stats.hasVideoTrack)
        assertTrue(stats.hasAudioTrack)
        assertEquals(l.vBytes.size, stats.videoSamples)
        assertEquals(l.aBytes.size, stats.audioSamples)
        // ffprobe 对同一 3 秒裁剪样本的视频包计数为 182、音频 ADTS 帧约 125
        assertEquals(182, l.vBytes.size)
        assertTrue("音频帧数应约 125，实际 ${l.aBytes.size}", l.aBytes.size in 110..135)

        val vc = l.vConfig!!
        assertEquals(1920, vc.width)
        assertEquals(1080, vc.height)
        assertEquals(7, vc.sps[0].toInt() and 0x1F)
        assertEquals(8, vc.pps[0].toInt() and 0x1F)

        val ac = l.aConfig!!
        assertEquals(44100, ac.sampleRate)
        assertEquals(1, ac.channelCount)
        assertEquals(2, ac.aacObjectType)
        assertArrayEquals(byteArrayOf(0x12, 0x08), ac.asc)

        // 视频：首帧 IDR、时间戳从 0 起严格递增（传给 MediaMuxer 的是解码顺序 DTS）
        assertTrue(l.vKeys.first())
        assertEquals(0L, l.vTimes.first())
        for (i in 1 until l.vTimes.size) {
            assertTrue("视频时间戳必须递增: idx=$i ${l.vTimes[i - 1]} -> ${l.vTimes[i]}", l.vTimes[i] > l.vTimes[i - 1])
        }
        // 视频总时长约 3 秒（2.5s~3.5s 容差）
        assertTrue("视频时长应在 2.5~3.5s，实际 ${stats.durationUs}us", stats.durationUs in 2_000_000L..3_500_000L)
        assertTrue("含 B 帧流应同时出现 IDR 与普通帧", l.vKeys.contains(true) && l.vKeys.contains(false))
        assertEquals(3000L, l.vCts.first()) // 首帧 PTS 129000 - DTS 126000 = 3000 (90kHz ticks)
        assertTrue("B 帧流应有非零 cts 偏移", l.vCts.any { it != 0L })

        for ((idx, sample) in l.vBytes.withIndex()) {
            val types = nalTypesFromAnnexB(sample)
            assertFalse("样本里不应残留 SPS/PPS/AUD: $types", types.any { it == 7 || it == 8 || it == 9 })
            assertTrue("样本里必须有 VCL 帧: $types", types.any { it in 1..5 })
            if (l.vKeys[idx]) assertTrue("关键帧标记必须与 IDR NAL 一致: $types", types.contains(5))
        }

        // 音频：去 ADTS 头后的 AAC 裸帧非空且时间戳非递减
        for (i in l.aTimes.indices) {
            assertTrue(l.aBytes[i].isNotEmpty())
            if (i > 0) assertTrue(l.aTimes[i] >= l.aTimes[i - 1])
        }
    }

    @Test fun `streaming tiny chunk input produces identical demux result`() {
        val clip = clipBytes()
        val l1 = CollectingListener()
        val s1 = ByteArrayInputStream(clip).use { TsDemuxer.demux(it, l1) }
        // 每次只吐 37 字节（模拟跨包网络读取切得很碎的情况）
        val l2 = CollectingListener()
        val tiny = object : ByteArrayInputStream(clip) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 37))
            override fun read(): Int = super.read()
        }
        val s2 = tiny.use { TsDemuxer.demux(it, l2) }
        assertEquals(s1.videoSamples, s2.videoSamples)
        assertEquals(s1.audioSamples, s2.audioSamples)
        assertTrue(kotlin.math.abs(s1.durationUs - s2.durationUs) <= 2000L)
        assertEquals(l1.vBytes.size, l2.vBytes.size)
        for (i in l1.vBytes.indices) assertArrayEquals(l1.vBytes[i], l2.vBytes[i])
        assertEquals(l1.aBytes.size, l2.aBytes.size)
        for (i in l1.aBytes.indices) assertArrayEquals(l1.aBytes[i], l2.aBytes[i])
    }

    @Test fun `handles non-TS leading junk prefix plus tiny chunk reads without phase drift`() {
        val clean = clipBytes()
        // 构造：前置 188 字节非 0x47 的垃圾（首字节非同步），再接真实 TS 流
        val junk = ByteArray(188) { (0x20 + (it % 0x40)).toByte() }
        val prefixed = junk + clean
        val l = CollectingListener()
        val stats = java.io.ByteArrayInputStream(prefixed).use { TsDemuxer.demux(it, l) }
        assertEquals(182, stats.videoSamples)

        // 再用 13 字节超碎块读同一个带垃圾前缀的流，样本必须字节级完全一致
        val l2 = CollectingListener()
        val tiny = object : java.io.ByteArrayInputStream(prefixed) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 13))
            override fun read(): Int = super.read()
        }
        val stats2 = tiny.use { TsDemuxer.demux(it, l2) }
        assertEquals(stats.videoSamples, stats2.videoSamples)
        assertEquals(stats.audioSamples, stats2.audioSamples)
        for (i in l.vBytes.indices) assertArrayEquals(l.vBytes[i], l2.vBytes[i])
        for (i in l.aBytes.indices) assertArrayEquals(l.aBytes[i], l2.aBytes[i])
    }

    @Test fun `non-TS garbage does not produce video samples`() {
        val garbage = ByteArray(50_000) { ((it * 37) and 0x7F).toByte() }
        val l = CollectingListener()
        val stats = ByteArrayInputStream(garbage).use { TsDemuxer.demux(it, l) }
        assertEquals(0, stats.videoSamples)
        assertEquals(0, stats.audioSamples)
    }
}
