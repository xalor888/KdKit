package dev.xalor.kdkit.features.host

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * 把 MPEG-TS 文件无损重封装为标准 MP4（`video/mp4`），交给 `MediaStore` 写进 `Movies/KdKit`。
 * 只做封装转换、不重编码：不丢清晰度，普通 `.mp4` 后缀保证小米/HyperOS 相册、Google Photos、
 * 文件管理「视频」页都能直接索引和播放。
 *
 * 若流不是 H.264 + AAC（例如 HEVC 或 AC-3 音频），返回 `success=false`，由调用方回退存原始 `.ts`，
 * 避免强行封装出无法播放或没声音的文件。
 */
object TsMp4Muxer {

    data class Result(
        val success: Boolean,
        val videoSamples: Int = 0,
        val audioSamples: Int = 0,
        val durationUs: Long = 0L,
        val reason: String = "",
    )

    /** 判断文件是否本身已是 MP4（offset 4 处为 `ftyp` box 标识）。 */
    fun isMp4File(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val h = ByteArray(12)
            val n = input.read(h)
            n >= 8 && h[4] == 'f'.code.toByte() && h[5] == 't'.code.toByte() &&
                h[6] == 'y'.code.toByte() && h[7] == 'p'.code.toByte()
        }
    }.getOrDefault(false)

    fun remux(tsFile: File, outMp4: File): Result {
        if (!tsFile.isFile || tsFile.length() < 188) {
            return Result(false, reason = "输入文件不存在或过小")
        }
        if (isMp4File(tsFile)) {
            tsFile.copyTo(outMp4, overwrite = true)
            return Result(true, reason = "已是 MP4")
        }
        outMp4.parentFile?.mkdirs()
        if (outMp4.exists()) outMp4.delete()

        val muxer = MediaMuxer(outMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val collector = Collector(muxer)
        var error: Throwable? = null
        try {
            tsFile.inputStream().buffered(188 * 64).use { input ->
                TsDemuxer.demux(input, collector)
            }
            collector.startIfReady(atEnd = true)
        } catch (t: Throwable) {
            error = t
        } finally {
            if (collector.started) {
                // stop() 失败意味着 moov 索引没写完整，必须视为失败并删掉残文件
                val stopFailed = runCatching { muxer.stop() }.isFailure
                if (stopFailed && error == null) error = IllegalStateException("MediaMuxer.stop 失败")
            }
            runCatching { muxer.release() }
        }

        if (error != null || collector.videoWritten == 0) {
            runCatching { outMp4.delete() }
            return Result(false, reason = error?.message ?: "重封装无视频帧")
        }
        if (!outMp4.isFile || outMp4.length() <= 0L) {
            runCatching { outMp4.delete() }
            return Result(false, reason = "MP4 输出为空")
        }
        // H.264 High 含 B 帧时注入 ctts（MediaMuxer 本身不写 ctts），否则播放器会把 B 帧按解码序显示
        val offsets = collector.videoCtsOffsets.toLongArray()
        if (offsets.any { it != 0L } && !Mp4Ctts.injectVideoCtts(outMp4, offsets)) {
            runCatching { outMp4.delete() }
            return Result(false, reason = "B 帧时间表（ctts）写入失败")
        }
        return Result(true, collector.videoWritten, collector.audioWritten, collector.maxUs)
    }

    private data class Pending(
        val track: Int,
        val data: ByteArray,
        val timeUs: Long,
        val isKeyFrame: Boolean,
    )

    private class Collector(private val muxer: MediaMuxer) : TsDemuxer.Listener {
        private var expectVideo = true
        private var expectAudio = true
        private var videoFormat: MediaFormat? = null
        private var audioFormat: MediaFormat? = null
        private var videoTrack = -1
        private var audioTrack = -1
        var started = false
            private set
        var videoWritten = 0
            private set
        var audioWritten = 0
            private set
        var maxUs = 0L
            private set
        private val pending = ArrayList<Pending>()
        val videoCtsOffsets = ArrayList<Long>()

        override fun onTracksKnown(hasVideo: Boolean, hasAudio: Boolean) {
            expectVideo = hasVideo
            expectAudio = hasAudio
        }

        override fun onVideoConfig(config: TsDemuxer.VideoConfig) {
            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, config.width, config.height)
            fmt.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + config.sps))
            fmt.setByteBuffer("csd-1", ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + config.pps))
            videoFormat = fmt
        }

        override fun onAudioConfig(config: TsDemuxer.AudioConfig) {
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, config.sampleRate, config.channelCount)
            fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, config.aacObjectType)
            fmt.setByteBuffer("csd-0", ByteBuffer.wrap(config.asc))
            audioFormat = fmt
        }

        override fun onSample(track: Int, data: ByteArray, timeUs: Long, isKeyFrame: Boolean, ctsOffset90k: Long) {
            if (track == TsDemuxer.TRACK_VIDEO) videoCtsOffsets.add(ctsOffset90k)
            if (started) {
                writeOne(Pending(track, data, timeUs, isKeyFrame))
            } else {
                pending.add(Pending(track, data, timeUs, isKeyFrame))
                startIfReady(atEnd = false)
            }
        }

        fun startIfReady(atEnd: Boolean) {
            if (started) return
            val hasV = pending.any { it.track == TsDemuxer.TRACK_VIDEO }
            val hasA = pending.any { it.track == TsDemuxer.TRACK_AUDIO }
            if (!atEnd) {
                // onVideoConfig/onAudioConfig 都在各自首个样本前同步触发；这里在 onSample 内调用，
                // 只要 PMT 声明的每条轨道「格式已就绪 + 至少 1 个样本已入队」就能保证所加轨道都有样本。
                if (expectVideo && !(videoFormat != null && hasV)) return
                if (expectAudio && !(audioFormat != null && hasA)) return
                if (!expectVideo && !(videoFormat != null && hasV)) return
            } else {
                // EOF 兜底：至少有一条轨道同时有格式和样本
                if (!((videoFormat != null && hasV) || (audioFormat != null && hasA))) return
            }
            val vFmt = videoFormat
            if (vFmt != null && hasV) videoTrack = muxer.addTrack(vFmt)
            val aFmt = audioFormat
            if (aFmt != null && hasA) audioTrack = muxer.addTrack(aFmt)
            muxer.start()
            started = true
            val copy = pending.toList()
            pending.clear()
            for (p in copy) writeOne(p)
        }

        private fun writeOne(p: Pending) {
            val trackIndex = if (p.track == TsDemuxer.TRACK_VIDEO) videoTrack else audioTrack
            if (trackIndex < 0) return
            val info = MediaCodec.BufferInfo().apply {
                offset = 0
                size = p.data.size
                presentationTimeUs = p.timeUs
                flags = if (p.isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            }
            muxer.writeSampleData(trackIndex, ByteBuffer.wrap(p.data), info)
            if (p.track == TsDemuxer.TRACK_VIDEO) videoWritten++ else audioWritten++
            if (p.timeUs > maxUs) maxUs = p.timeUs
        }
    }
}
