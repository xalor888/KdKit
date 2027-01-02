package dev.xalor.kdkit.features.host

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * 纯 Kotlin MPEG-TS 解封装器（H.264 Annex-B + AAC ADTS）——零 Android 依赖，可在 JVM 单测直接跑。
 *
 * 背景：快对 HLS 下发的分片是 `.ts`，直接拼接存成 `.ts`（MIME `video/mp2t`）在小米/HyperOS 相册、
 * 文件管理的「视频」分类里经常被过滤掉，用户以为没下载。本类把 `.ts` 拆成标准 NAL / AAC 帧，
 * 交给 Android `MediaMuxer` 无损重封装为 `.mp4`。
 *
 * 两条从 AOSP `MediaMuxer` / `MPEG4Writer` 源码确认的关键约束：
 * 1. `MediaAdapter` 把 `BufferInfo.presentationTimeUs` 同时当 PTS 与 DTS 用，不支持 B 帧重排，
 *    所以视频样本必须按解码顺序输出、时间戳传单调递增的 DTS（缺失 DTS 的 PES 按帧步长推算）。
 * 2. 视频样本用 `00 00 00 01` 起始码分隔（Annex-B），剥掉 SPS/PPS/AUD；SPS/PPS 走 `MediaFormat` 的
 *    `csd-0`/`csd-1`（各带 `00 00 00 01` 起始码）。注意：不能传 4 字节长度前缀（AVCC）给 `MediaMuxer`——
 *    其内部 `addMultipleLengthPrefixedSamples_l` 调用 `getNextNALUnit` 按 `00 00 01` 起始码扫描，
 *    传长度前缀会被误当起始码解析导致 size_t 下溢崩溃（实测 SIGABRT `count=-1`，已在源码核实）。
 *    音频样本去掉 7/9 字节 ADTS 头，2 字节 ASC 放 `csd-0`。
 */
object TsDemuxer {
    const val TRACK_VIDEO = 0
    const val TRACK_AUDIO = 1

    private const val STREAM_H264 = 0x1B
    private const val STREAM_AAC_ADTS = 0x0F
    private const val WRAP_33 = 1L shl 33
    private const val HALF_WRAP_33 = 1L shl 32

    private val AAC_SAMPLE_RATES = intArrayOf(
        96000, 88200, 64000, 48000, 44100, 32000, 24000,
        22050, 16000, 12000, 11025, 8000, 7350,
    )

    data class VideoConfig(val width: Int, val height: Int, val sps: ByteArray, val pps: ByteArray)
    data class AudioConfig(val sampleRate: Int, val channelCount: Int, val aacObjectType: Int, val asc: ByteArray)

    data class DemuxStats(
        val videoSamples: Int,
        val audioSamples: Int,
        val hasVideoTrack: Boolean,
        val hasAudioTrack: Boolean,
        val durationUs: Long,
    )

    interface Listener {
        fun onTracksKnown(hasVideo: Boolean, hasAudio: Boolean) {}
        fun onVideoConfig(config: VideoConfig)
        fun onAudioConfig(config: AudioConfig)
        /** `timeUs` 为单调时间戳（视频为解码 DTS µs）；`ctsOffset90k` 为 90kHz 的 `pts90k - dts90k`（音频传 0）。 */
        fun onSample(track: Int, data: ByteArray, timeUs: Long, isKeyFrame: Boolean, ctsOffset90k: Long)
    }

    fun looksLikeTs(data: ByteArray, length: Int = data.size): Boolean = detectLayout(data, length) != null

    /** 返回 `(同步字节起始偏移, 包大小)`；检测不到周期 0x47 同步时返回 null。 */
    internal fun detectLayout(data: ByteArray, length: Int): Pair<Int, Int>? {
        val n = minOf(length, data.size)
        var best: Pair<Int, Int>? = null
        var bestScore = 0
        // off 扫前 2048 字节（而不是只看 0 until packetSize）：
        // HLS 拼接文件可能带一段非 TS 前缀垃圾（实测首段 188 字节非 0x47），首个同步字节会落在 packetSize 之后。
        for (packetSize in intArrayOf(188, 192, 204)) {
            for (off in 0 until minOf(2048, n)) {
                if ((data[off].toInt() and 0xFF) != 0x47) continue
                var score = 0
                var pos = off
                while (score < 16 && pos + 4 <= n) {
                    val b0 = data[pos].toInt() and 0xFF
                    val afc = (data[pos + 3].toInt() ushr 4) and 0x03
                    if (b0 != 0x47 || afc == 0) break
                    score++
                    pos += packetSize
                }
                // 只在大比分严格更高时替换，天然保留「最小包长(188) + 最早同步偏移 off」
                if (score > bestScore) {
                    bestScore = score
                    best = off to packetSize
                }
            }
        }
        return if (bestScore >= 4) best else null
    }

    private class TsClock {
        private var lastRaw = -1L
        private var offset = 0L
        fun unwrap(raw: Long): Long {
            val prev = lastRaw
            if (prev >= 0L) {
                if (raw < prev - HALF_WRAP_33) offset += WRAP_33
                else if (raw > prev + HALF_WRAP_33) offset -= WRAP_33
            }
            lastRaw = raw
            return raw + offset
        }
    }

    private class PesAssembler(private val onPes: (ByteArray) -> Unit) {
        private val buf = ByteArrayOutputStream()
        private var active = false
        fun feed(payload: ByteArray, pusi: Boolean) {
            if (pusi) {
                flush()
                var s = 0
                while (s + 3 < payload.size && payload[s].toInt() != 0) s++
                if (s + 3 <= payload.size) {
                    active = true
                    buf.write(payload, s, payload.size - s)
                } else {
                    active = false
                }
            } else if (active) {
                buf.write(payload, 0, payload.size)
            }
        }
        fun resetOnDiscontinuity() {
            buf.reset()
            active = false
        }
        fun flush() {
            if (active && buf.size() >= 9) {
                val b = buf.toByteArray()
                if (b[0].toInt() == 0 && b[1].toInt() == 0 && b[2].toInt() == 1) onPes(b)
            }
            buf.reset()
            active = false
        }
    }

    private class PsiAssembler(private val onSection: (ByteArray) -> Unit) {
        private var pending = ByteArray(0)
        fun reset() { pending = ByteArray(0) }
        fun feed(payload: ByteArray, pusi: Boolean) {
            if (payload.isEmpty()) return
            if (pusi) {
                val pf = minOf(payload[0].toInt() and 0xFF, payload.size - 1)
                if (pending.isNotEmpty() && pf > 0) {
                    pending = pending + payload.copyOfRange(1, 1 + pf)
                    drain()
                }
                pending = ByteArray(0)
                val rest = payload.copyOfRange(1 + pf, payload.size)
                if (rest.isNotEmpty() && rest.any { it.toInt() and 0xFF != 0xFF }) {
                    pending = rest
                    drain()
                }
            } else if (pending.isNotEmpty()) {
                pending = pending + payload
                drain()
            }
        }

        private fun drain() {
            while (pending.size >= 3) {
                val total = 3 + (((pending[1].toInt() and 0x0F) shl 8) or (pending[2].toInt() and 0xFF))
                if (total !in 8..4096) { pending = ByteArray(0); return }
                if (pending.size < total) return
                onSection(pending.copyOfRange(0, total))
                val rem = pending.copyOfRange(total, pending.size)
                val firstNonStuff = rem.indexOfFirst { it.toInt() and 0xFF != 0xFF }
                pending = if (firstNonStuff >= 0) rem.copyOfRange(firstNonStuff, rem.size) else ByteArray(0)
            }
        }
    }

    fun demux(input: InputStream, listener: Listener): DemuxStats {
        val engine = Engine(listener)
        val chunk = ByteArray(188 * 512)
        var leftover = ByteArray(0)
        var layout: Pair<Int, Int>? = null
        var firstAlignedChunk = false
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            if (n == 0) continue
            val data = ByteArray(leftover.size + n)
            leftover.copyInto(data, 0)
            chunk.copyInto(data, leftover.size, 0, n)
            if (layout == null) {
                layout = detectLayout(data, data.size)
                if (layout == null) {
                    // 还没找到同步布局：继续累积原始字节（上限 64KB，防止纯非 TS 垃圾无限占内存），
                    // 不丢字节也不错位截断，找到首个同步偏移后再一次性跳过前缀。
                    leftover = if (data.size > 65536) data.copyOfRange(data.size - 65536, data.size) else data
                    continue
                }
                firstAlignedChunk = true
            }
            val (syncOff, pktSize) = layout!!
            // 首轮从 syncOff（首个 0x47）开始，跳过它前面的垃圾前缀；
            // 之后 leftover 永远恰好从下一个完整 TS 包起点（0x47）开始，所以下一轮必须从 pos=0 起步！
            var pos = if (firstAlignedChunk) syncOff else 0
            firstAlignedChunk = false
            while (pos + pktSize <= data.size) {
                engine.onPacket(data, pos, pktSize)
                pos += pktSize
            }
            leftover = data.copyOfRange(pos, data.size)
        }
        engine.finish()
        return engine.stats()
    }

    private class Engine(private val listener: Listener) {
        private val lastCc = IntArray(8192) { -1 }
        private var pmtPid = -1
        private var pmtParsed = false
        private var videoPid = -1
        private var audioPid = -1
        private var unsupportedAudioType = 0
        private var sawOtherVideoCodec = false
        private val pmtPidsSeen = HashSet<Int>()

        private val patAsm = PsiAssembler { sec -> if ((sec[0].toInt() and 0xFF) == 0x00) parsePat(sec) }
        private val pmtAsm = PsiAssembler { sec ->
            if ((sec[0].toInt() and 0xFF) == 0x02) {
                parsePmt(sec)
                pmtPidsSeen.add(currentPsiPid)
            }
        }
        private var currentPsiPid = -1

        private var videoAsm: PesAssembler? = null
        private var audioAsm: PesAssembler? = null

        private val videoPtsClock = TsClock()
        private val videoDtsClock = TsClock()
        private val audioPtsClock = TsClock()
        private var prevVideoDts = -1L
        private val dtsDeltas = ArrayList<Long>()

        private var originTicks = Long.MAX_VALUE
        private var lastOutVideoUs = -1L
        private var lastOutAudioUs = -1L

        private var latestSps: ByteArray? = null
        private var latestPps: ByteArray? = null
        private var spsKey: String? = null
        private var cachedW = 0
        private var cachedH = 0
        private var videoConfigSent = false
        private var audioConfigSent = false

        private val auNals = ArrayList<ByteArray>()
        private var auHasVcl = false
        private var auIsIdr = false
        private var auDts90k = 0L
        private var auPts90k = 0L

        private var audioPending = ByteArray(65536)
        private var audioPendingLen = 0
        private var lastAudioPts = 0L
        private var audioRunBaseTicks = 0L
        private var audioRunFrames = 0L

        private var videoSamples = 0
        private var audioSamples = 0

        fun stats(): DemuxStats {
            val maxUs = maxOf(maxOf(0L, lastOutVideoUs), maxOf(0L, lastOutAudioUs))
            return DemuxStats(videoSamples, audioSamples, videoPid > 0, audioPid > 0, maxUs)
        }

        fun onPacket(buf: ByteArray, offset: Int, pktSize: Int) {
            val h = if (pktSize == 192) offset + 4 else offset
            if (h + 4 > buf.size) return
            if ((buf[h].toInt() and 0xFF) != 0x47) return
            val pid = ((buf[h + 1].toInt() and 0x1F) shl 8) or (buf[h + 2].toInt() and 0xFF)
            val pusi = (buf[h + 1].toInt() and 0x40) != 0
            val afc = (buf[h + 3].toInt() ushr 4) and 0x03
            if (afc == 0 || afc == 2) return
            val pStart = if (afc == 3) h + 5 + (buf[h + 4].toInt() and 0xFF) else h + 4
            val pEnd = minOf(offset + pktSize, buf.size)
            if (pStart >= pEnd) return

            val cc = buf[h + 3].toInt() and 0x0F
            val last = lastCc[pid]
            if (last != -1 && cc == last) return // 重复包
            val ccJump = last != -1 && cc != ((last + 1) and 0x0F)
            lastCc[pid] = cc
            val pl = buf.copyOfRange(pStart, pEnd)

            if (pid == 0) {
                if (ccJump) patAsm.reset()
                patAsm.feed(pl, pusi)
                return
            }
            // 兜底：个别切片缺 PAT 时直接认 PMT section（table_id=0x02）所在 PID
            if (pmtPid == -1 && pusi && pl.size > 6) {
                val pf = pl[0].toInt() and 0xFF
                if (1 + pf < pl.size && (pl[1 + pf].toInt() and 0xFF) == 0x02 && pid !in pmtPidsSeen) {
                    pmtPid = pid
                }
            }
            if (pid == pmtPid) {
                currentPsiPid = pid
                if (ccJump) pmtAsm.reset()
                pmtAsm.feed(pl, pusi)
                return
            }
            if (pid == videoPid) {
                val va = videoAsm ?: PesAssembler(::onVideoPes).also { videoAsm = it }
                if (ccJump) va.resetOnDiscontinuity()
                va.feed(pl, pusi)
                return
            }
            if (pid == audioPid) {
                val aa = audioAsm ?: PesAssembler(::onAudioPes).also { audioAsm = it }
                if (ccJump) aa.resetOnDiscontinuity()
                aa.feed(pl, pusi)
            }
        }

        private fun parsePat(sec: ByteArray) {
            if (pmtPid != -1 || sec.size < 16) return
            val sl = ((sec[1].toInt() and 0x0F) shl 8) or (sec[2].toInt() and 0xFF)
            val end = minOf(sec.size - 4, 3 + sl - 4)
            var i = 8
            while (i + 4 <= end) {
                val progNum = ((sec[i].toInt() and 0xFF) shl 8) or (sec[i + 1].toInt() and 0xFF)
                val pid = ((sec[i + 2].toInt() and 0x1F) shl 8) or (sec[i + 3].toInt() and 0xFF)
                if (progNum != 0 && pid != 0) { pmtPid = pid; return }
                i += 4
            }
        }

        private fun parsePmt(sec: ByteArray) {
            if (pmtParsed || sec.size < 20) return
            val sl = ((sec[1].toInt() and 0x0F) shl 8) or (sec[2].toInt() and 0xFF)
            val end = minOf(sec.size - 4, 3 + sl - 4)
            val pil = ((sec[10].toInt() and 0x0F) shl 8) or (sec[11].toInt() and 0xFF)
            var i = 12 + pil
            var foundVideoAny = false
            while (i + 5 <= end) {
                val st = sec[i].toInt() and 0xFF
                val pid = ((sec[i + 1].toInt() and 0x1F) shl 8) or (sec[i + 2].toInt() and 0xFF)
                val el = ((sec[i + 3].toInt() and 0x0F) shl 8) or (sec[i + 4].toInt() and 0xFF)
                when {
                    st == STREAM_H264 && videoPid == -1 -> { videoPid = pid; foundVideoAny = true }
                    st == 0x24 || st == 0x27 || st == 0x42 -> { foundVideoAny = true; sawOtherVideoCodec = true }
                    st == STREAM_AAC_ADTS && audioPid == -1 -> audioPid = pid
                    st in intArrayOf(0x03, 0x04, 0x11, 0x81, 0x87) && audioPid == -1 && unsupportedAudioType == 0 ->
                        unsupportedAudioType = st
                }
                i += 5 + el
            }
            if (!pmtParsed && (foundVideoAny || audioPid != -1 || unsupportedAudioType != 0 || sec.size >= 20)) {
                pmtParsed = true
                if (sawOtherVideoCodec && videoPid == -1) {
                    throw IllegalArgumentException("TS 视频编码不是 H.264，保留原格式")
                }
                if (audioPid == -1 && unsupportedAudioType != 0) {
                    throw IllegalArgumentException("TS 音频不是 AAC，保留原格式避免无声")
                }
                listener.onTracksKnown(videoPid > 0, audioPid > 0)
            }
        }

        private fun readTs33(b: ByteArray, i: Int): Long {
            if (i + 5 > b.size) return 0L
            return ((b[i].toLong() and 0x0E) shl 29) or
                ((b[i + 1].toLong() and 0xFF) shl 22) or
                ((b[i + 2].toLong() and 0xFE) shl 14) or
                ((b[i + 3].toLong() and 0xFF) shl 7) or
                ((b[i + 4].toLong() and 0xFE) ushr 1)
        }

        private fun medianStep(): Long {
            if (dtsDeltas.isEmpty()) return 3000L
            val s = dtsDeltas.sorted()
            return s[s.size / 2]
        }

        private fun onVideoPes(raw: ByteArray) {
            val sid = raw[3].toInt() and 0xFF
            if (sid !in 0xE0..0xEF) return
            val hl = raw[8].toInt() and 0xFF
            val esStart = 9 + hl
            if (esStart >= raw.size) return
            val ptsDts = (raw[7].toInt() ushr 6) and 0x03
            val pts90k = if (ptsDts == 2 || ptsDts == 3) videoPtsClock.unwrap(readTs33(raw, 9)) else null
            val dts90k = if (ptsDts == 3) {
                val d = videoDtsClock.unwrap(readTs33(raw, 14))
                if (prevVideoDts >= 0L && d > prevVideoDts && d - prevVideoDts < 90_000L) {
                    dtsDeltas.add(d - prevVideoDts)
                    if (dtsDeltas.size > 8) dtsDeltas.removeAt(0)
                }
                prevVideoDts = d
                d
            } else {
                val step = medianStep()
                val d = if (prevVideoDts >= 0L) prevVideoDts + step else (pts90k ?: 0L)
                prevVideoDts = d
                d
            }
            if (originTicks == Long.MAX_VALUE) originTicks = minOf(dts90k, pts90k ?: dts90k)

            val nals = ArrayList<ByteArray>()
            splitNalUnits(raw, esStart, raw.size, nals)
            for (n in nals) {
                val type = n[0].toInt() and 0x1F
                when (type) {
                    9 -> { // AUD 边界
                        flushVideoAu()
                        resetAu(dts90k, pts90k ?: dts90k)
                    }
                    7 -> { // SPS
                        if (auHasVcl) { flushVideoAu(); resetAu(dts90k, pts90k ?: dts90k) }
                        latestSps = n
                    }
                    8 -> { // PPS
                        if (auHasVcl) { flushVideoAu(); resetAu(dts90k, pts90k ?: dts90k) }
                        latestPps = n
                    }
                    in 1..5 -> {
                        if (auHasVcl && firstMbInSlice(n) == 0) {
                            flushVideoAu()
                            resetAu(dts90k, pts90k ?: dts90k)
                        }
                        if (!auHasVcl) resetAu(dts90k, pts90k ?: dts90k)
                        auNals.add(n)
                        auHasVcl = true
                        if (type == 5) auIsIdr = true
                    }
                    else -> { // SEI 等辅助 NAL 随当前 AU 走
                        if (auNals.isEmpty()) resetAu(dts90k, pts90k ?: dts90k)
                        auNals.add(n)
                    }
                }
            }
        }

        private fun resetAu(dts90k: Long, pts90k: Long) {
            auNals.clear()
            auHasVcl = false
            auIsIdr = false
            auDts90k = dts90k
            auPts90k = pts90k
        }

        private fun flushVideoAu() {
            if (!auHasVcl || auNals.isEmpty()) { auNals.clear(); auHasVcl = false; return }
            val sps = latestSps
            val pps = latestPps
            if (sps == null || pps == null) { auNals.clear(); auHasVcl = false; return }
            if (spsKey == null) {
                spsKey = sps.joinToString(",") { (it.toInt() and 0xFF).toString() }
                val wh = parseSpsDimensions(sps)
                cachedW = wh[0]
                cachedH = wh[1]
            }
            if (!videoConfigSent) {
                listener.onVideoConfig(VideoConfig(maxOf(16, cachedW), maxOf(16, cachedH), sps, pps))
                videoConfigSent = true
            }
            // Annex-B：每个 NAL 前加 00 00 00 01，由 MediaMuxer 转成 MP4 的 4 字节长度前缀
            var total = 0
            for (n in auNals) total += 4 + n.size
            val out = ByteArray(total)
            var o = 0
            for (n in auNals) {
                out[o] = 0
                out[o + 1] = 0
                out[o + 2] = 0
                out[o + 3] = 1
                n.copyInto(out, o + 4)
                o += 4 + n.size
            }
            val base = if (originTicks == Long.MAX_VALUE) auDts90k else originTicks
            val rawUs = ((auDts90k - base).coerceAtLeast(0L)) * 1_000_000L / 90_000L
            val us = if (lastOutVideoUs < 0L) maxOf(0L, rawUs) else maxOf(rawUs, lastOutVideoUs + 1)
            lastOutVideoUs = us
            listener.onSample(TRACK_VIDEO, out, us, auIsIdr, auPts90k - auDts90k)
            videoSamples++
            auNals.clear()
            auHasVcl = false
            auIsIdr = false
        }

        private fun onAudioPes(raw: ByteArray) {
            val sid = raw[3].toInt() and 0xFF
            if (sid !in 0xC0..0xDF) return
            val hl = raw[8].toInt() and 0xFF
            val esStart = 9 + hl
            if (esStart >= raw.size) return
            val ptsDts = (raw[7].toInt() ushr 6) and 0x03
            val pts90k = if (ptsDts == 2 || ptsDts == 3) audioPtsClock.unwrap(readTs33(raw, 9)) else null
            val basePts = pts90k ?: lastAudioPts
            if (pts90k != null) lastAudioPts = pts90k
            if (originTicks == Long.MAX_VALUE) originTicks = basePts
            val esLen = raw.size - esStart
            val wasEmpty = audioPendingLen == 0
            if (audioPending.size < audioPendingLen + esLen) {
                audioPending = audioPending.copyOf(maxOf(audioPending.size * 2, audioPendingLen + esLen))
            }
            raw.copyInto(audioPending, audioPendingLen, esStart, raw.size)
            audioPendingLen += esLen
            if (wasEmpty) {
                audioRunBaseTicks = basePts
                audioRunFrames = 0L
            }

            var pos = 0
            val len = audioPendingLen
            while (pos < len) {
                while (pos < len && (audioPending[pos].toInt() and 0xFF) != 0xFF) pos++
                if (pos >= len) break
                if (len - pos < 7) break
                val b1 = audioPending[pos + 1].toInt()
                if ((b1 and 0xF6) != 0xF0) { pos++; continue }
                val hdrLen = if ((b1 and 1) != 0) 7 else 9
                val b2 = audioPending[pos + 2].toInt()
                val b3 = audioPending[pos + 3].toInt()
                val frameLen = ((b3 and 0x03) shl 11) or
                    ((audioPending[pos + 4].toInt() and 0xFF) shl 3) or
                    ((audioPending[pos + 5].toInt() and 0xE0) ushr 5)
                if (frameLen < hdrLen || frameLen > 16384) { pos++; continue }
                if (len - pos < frameLen) break // 帧不完整，等下一个 PES
                val objectType = ((b2 ushr 6) and 0x03) + 1
                val freqIdx = (b2 ushr 2) and 0x0F
                val sr = AAC_SAMPLE_RATES.getOrElse(freqIdx) { 44100 }
                val chanCfg = ((b2 and 0x01) shl 2) or ((b3 ushr 6) and 0x03)
                val chanCount = if (chanCfg == 0) 2 else chanCfg
                if (!audioConfigSent) {
                    val asc = byteArrayOf(
                        (((objectType and 0x1F) shl 3) or ((freqIdx ushr 1) and 7)).toByte(),
                        (((freqIdx and 1) shl 7) or ((chanCfg and 0x0F) shl 3)).toByte(),
                    )
                    listener.onAudioConfig(AudioConfig(sr, chanCount, objectType, asc))
                    audioConfigSent = true
                }
                val frame = audioPending.copyOfRange(pos + hdrLen, pos + frameLen)
                val frameTicks = audioRunBaseTicks + audioRunFrames * 1024L * 90_000L / sr
                val base = if (originTicks == Long.MAX_VALUE) frameTicks else originTicks
                val rawUs = ((frameTicks - base).coerceAtLeast(0L)) * 1_000_000L / 90_000L
                val us = if (lastOutAudioUs < 0L) maxOf(0L, rawUs) else maxOf(rawUs, lastOutAudioUs)
                lastOutAudioUs = us
                listener.onSample(TRACK_AUDIO, frame, us, false, 0L)
                audioSamples++
                audioRunFrames++
                pos += frameLen
            }
            if (pos > 0) {
                audioPending.copyInto(audioPending, 0, pos, len)
                audioPendingLen = len - pos
            }
        }

        fun finish() {
            videoAsm?.flush()
            flushVideoAu()
            audioAsm?.flush()
        }
    }

    private fun splitNalUnits(data: ByteArray, start: Int, end: Int, out: MutableList<ByteArray>) {
        val starts = ArrayList<Int>()
        var i = start
        while (i + 2 < end) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                starts.add(i + 3)
                i += 3
            } else if (i + 3 < end && data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                starts.add(i + 4)
                i += 4
            } else {
                i++
            }
        }
        for (idx in starts.indices) {
            val from = starts[idx]
            var to = if (idx + 1 < starts.size) starts[idx + 1] else end
            // RBSP 末字节（stop bit）非 0，因此下一个起始码前的连续 0 都是填充，全部剥掉
            while (to > from && data[to - 1].toInt() == 0) to--
            if (to > from) out.add(data.copyOfRange(from, to))
        }
    }

    private class BitReader(private val b: ByteArray, private val bitLen: Int) {
        private var pos = 0
        fun u(n: Int): Int {
            if (n <= 0) return 0
            if (pos + n > bitLen) { pos = bitLen; return 0 }
            var v = 0
            repeat(n) {
                val byte = b[pos ushr 3].toInt() and 0xFF
                val bit = (byte ushr (7 - (pos and 7))) and 1
                v = (v shl 1) or bit
                pos++
            }
            return v
        }
        fun ue(): Int {
            var zeros = 0
            while (zeros < 30 && u(1) == 0) zeros++
            val suffix = if (zeros > 0) u(zeros) else 0
            return (((1L shl zeros) - 1L) + suffix).toInt().coerceAtLeast(0)
        }
        fun se(): Int {
            val k = ue()
            return if ((k and 1) == 1) (k + 1) / 2 else -(k / 2)
        }
    }

    private fun rbsp(nalBody: ByteArray, off: Int, len: Int): ByteArray {
        val out = ByteArrayOutputStream(len)
        var i = off
        val end = minOf(nalBody.size, off + len)
        while (i < end) {
            if (i + 2 < end && nalBody[i].toInt() == 0 && nalBody[i + 1].toInt() == 0 && nalBody[i + 2].toInt() == 3) {
                out.write(0); out.write(0)
                i += 3
            } else {
                out.write(nalBody[i].toInt() and 0xFF)
                i++
            }
        }
        return out.toByteArray()
    }

    private fun firstMbInSlice(n: ByteArray): Int {
        if (n.size < 3) return 0
        val r = rbsp(n, 1, minOf(24, n.size - 1))
        if (r.isEmpty()) return 0
        return runCatching { BitReader(r, r.size * 8).ue() }.getOrDefault(0)
    }

    internal fun parseSpsDimensions(sps: ByteArray): IntArray {
        return runCatching {
            val r = rbsp(sps, 1, sps.size - 1)
            val br = BitReader(r, r.size * 8)
            val profile = br.u(8)
            br.u(8) // constraint flags
            br.u(8) // level
            br.ue() // sps id
            var chroma = 1
            if (profile in intArrayOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)) {
                chroma = br.ue()
                if (chroma == 3) br.u(1)
                br.ue(); br.ue(); br.u(1)
                if (br.u(1) == 1) {
                    val count = if (chroma != 3) 8 else 12
                    for (i in 0 until count) {
                        if (br.u(1) == 1) {
                            var last = 8
                            var next = 8
                            val size = if (i < 6) 16 else 64
                            for (j in 0 until size) {
                                if (next != 0) next = (last + br.se() + 256) % 256
                                last = if (next == 0) last else next
                            }
                        }
                    }
                }
            }
            br.ue() // log2_max_frame_num_minus4
            val pocType = br.ue()
            if (pocType == 0) br.ue()
            else if (pocType == 1) {
                br.u(1); br.se(); br.se()
                val n = br.ue()
                repeat(minOf(n, 256)) { br.se() }
            }
            br.ue() // max_num_ref_frames
            br.u(1) // gaps_in_frame_num_value_allowed_flag
            val picWM1 = br.ue()
            val picHM1 = br.ue()
            val frameMbsOnly = br.u(1)
            if (frameMbsOnly == 0) br.u(1)
            br.u(1) // direct_8x8_inference_flag
            val cropFlag = br.u(1)
            val crop = intArrayOf(0, 0, 0, 0)
            if (cropFlag == 1) {
                crop[0] = br.ue(); crop[1] = br.ue(); crop[2] = br.ue(); crop[3] = br.ue()
            }
            val subW = intArrayOf(0, 2, 2, 1)
            val subH = intArrayOf(0, 2, 1, 1)
            val cropUnitX = if (chroma == 0) 1 else subW.getOrElse(chroma) { 2 }
            val cropUnitY = if (chroma == 0) (2 - frameMbsOnly) else subH.getOrElse(chroma) { 2 } * (2 - frameMbsOnly)
            val w = (picWM1 + 1) * 16 - (crop[0] + crop[1]) * cropUnitX
            val h = (picHM1 + 1) * 16 * (2 - frameMbsOnly) - (crop[2] + crop[3]) * cropUnitY
            intArrayOf(w, h)
        }.getOrDefault(intArrayOf(0, 0))
    }
}
