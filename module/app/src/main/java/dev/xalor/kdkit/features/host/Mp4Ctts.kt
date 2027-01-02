package dev.xalor.kdkit.features.host

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * 给已生成的 MP4 视频轨道注入 ISO/IEC 14496-12 `ctts`（Composition Time to Sample）表。
 *
 * 为什么需要：`MediaMuxer`（`MediaAdapter`）把传入的 `presentationTimeUs` 同时写入 `stts` 时间间隔，
 * 不会生成 `ctts`。而 H.264 High 含 B 帧时解码顺序（DTS 序）≠ 显示顺序（PTS 序）：如果不给 `ctts`，
 * 播放器会把帧按解码顺序直接显示，造成 B 帧乱序抖动、时间戳非单调导致丢帧（实测 3000 帧只剩 162 帧可解码）。
 *
 * 做法：写入前先把解码顺序的单调 DTS 喂给 `MediaMuxer`（保证 `stts` 干净递增），等 `stop()` 写完后，
 * 往 `moov` 末尾的 `stbl` 中插入 `ctts`（version 1，支持有符号偏移）。由于 `moov` 位于文件末尾且 `mdat`
 * 在它之前，增大 `moov` 及其祖先容器的大小**不会移动任何媒体样本的字节偏移**，`stco`/`co64` 无需改动。
 *
 * 本类只用 JDK 标准 IO（纯 JVM），可在单测中直接构造 MP4 box 结构验证。
 */
object Mp4Ctts {

    private data class Box(
        val type: String,
        val start: Long,
        val size: Long,
        val headerSize: Int,
    ) {
        val end: Long get() = start + size
    }

    private fun readU32(raf: RandomAccessFile, pos: Long): Long {
        raf.seek(pos)
        return raf.readInt().toLong() and 0xFFFFFFFFL
    }

    private fun readBoxAt(raf: RandomAccessFile, pos: Long, containerEnd: Long): Box? {
        if (pos < 0 || pos + 8 > containerEnd) return null
        raf.seek(pos)
        val size32 = raf.readInt().toLong() and 0xFFFFFFFFL
        val typeBytes = ByteArray(4)
        raf.readFully(typeBytes)
        val type = String(typeBytes, Charsets.ISO_8859_1)
        var header = 8
        var size = size32
        if (size32 == 1L) {
            if (pos + 16 > containerEnd) return null
            size = raf.readLong()
            header = 16
        } else if (size32 == 0L) {
            size = containerEnd - pos
        }
        if (size < header || pos + size > containerEnd) return null
        return Box(type, pos, size, header)
    }

    private fun childrenOf(raf: RandomAccessFile, box: Box): List<Box> {
        val out = ArrayList<Box>()
        var pos = box.start + box.headerSize
        val end = box.end
        var guard = 0
        while (pos < end && guard++ < 4096) {
            val b = readBoxAt(raf, pos, end) ?: break
            out.add(b)
            pos += b.size
        }
        return out
    }

    private fun firstChild(raf: RandomAccessFile, box: Box, type: String): Box? =
        childrenOf(raf, box).firstOrNull { it.type == type }

    /**
     * 将 `offsets90k`（长度必须等于视频轨道 `stsz` 样本数，单位 90kHz ticks，值为 `pts90k - dts90k`）
     * 写入 `mp4File` 的视频 `stbl`。成功返回 true；结构不符 / `moov` 不在末尾 / 样本数不匹配返回 false（不改原文件）。
     */
    fun injectVideoCtts(mp4File: File, offsets90k: LongArray): Boolean {
        if (offsets90k.isEmpty() || !mp4File.isFile) return false
        val tmpFile = File(mp4File.parentFile, mp4File.name + ".ctts.tmp")
        if (tmpFile.exists()) tmpFile.delete()
        try {
            RandomAccessFile(mp4File, "r").use { raf ->
                val fileLen = raf.length()
                // 1. 顶层 box 扫描，确认 moov 是最后一个 box（在 mdat 之后，修改它不影响 mdat 偏移）
                val top = ArrayList<Box>()
                var p = 0L
                while (p + 8 <= fileLen) {
                    val b = readBoxAt(raf, p, fileLen) ?: break
                    top.add(b)
                    p += b.size
                }
                val moov = top.lastOrNull { it.type == "moov" } ?: return false
                if (moov.end != fileLen) return false // moov 不在末尾则拒绝原地插入，避免移动 mdat

                // 2. 在 moov 下找 handler_type == 'vide' 的 trak
                var videoTrak: Box? = null
                for (t in childrenOf(raf, moov)) {
                    if (t.type != "trak") continue
                    val mdia = firstChild(raf, t, "mdia") ?: continue
                    val hdlr = firstChild(raf, mdia, "hdlr") ?: continue
                    raf.seek(hdlr.start + hdlr.headerSize + 8)
                    val hBytes = ByteArray(4)
                    raf.readFully(hBytes)
                    if (String(hBytes, Charsets.ISO_8859_1) == "vide") {
                        videoTrak = t
                        break
                    }
                }
                val trak = videoTrak ?: return false
                val mdia = firstChild(raf, trak, "mdia") ?: return false
                val mdhd = firstChild(raf, mdia, "mdhd") ?: return false
                raf.seek(mdhd.start + mdhd.headerSize)
                val mdhdVer = raf.readByte().toInt() and 0xFF
                val timescalePos = mdhd.start + mdhd.headerSize + if (mdhdVer == 1) 20L else 12L
                val timescale = readU32(raf, timescalePos)
                if (timescale <= 0L) return false

                val minf = firstChild(raf, mdia, "minf") ?: return false
                val stbl = firstChild(raf, minf, "stbl") ?: return false
                val stts = firstChild(raf, stbl, "stts") ?: return false
                val stsz = firstChild(raf, stbl, "stsz")
                if (stsz != null) {
                    val sampleCount = readU32(raf, stsz.start + stsz.headerSize + 8) // 内容区: ver/flags(4) + sample_size(4) 之后
                    if (sampleCount != offsets90k.size.toLong()) return false
                }
                if (firstChild(raf, stbl, "ctts") != null) return true // 已有 ctts，无需重复注入

                // 3. 构建 ctts（version 1，int32 有符号偏移，游程编码 RLE）
                val scaled = LongArray(offsets90k.size) { i ->
                    val v = offsets90k[i] * timescale
                    val rounded = if (v >= 0L) (v + 45_000L) / 90_000L else -((-v + 45_000L) / 90_000L)
                    rounded
                }
                val runs = ArrayList<Pair<Int, Int>>()
                var i = 0
                while (i < scaled.size) {
                    val off = scaled[i].toInt()
                    var j = i + 1
                    while (j < scaled.size && scaled[j].toInt() == off) j++
                    runs.add((j - i) to off)
                    i = j
                }
                val boxSize = 16 + runs.size * 8
                val ctts = ByteArrayOutputStream(boxSize)
                fun putInt(v: Int) {
                    ctts.write((v ushr 24) and 0xFF)
                    ctts.write((v ushr 16) and 0xFF)
                    ctts.write((v ushr 8) and 0xFF)
                    ctts.write(v and 0xFF)
                }
                putInt(boxSize)
                ctts.write("ctts".toByteArray(Charsets.ISO_8859_1))
                putInt(0x01000000) // version = 1, flags = 0
                putInt(runs.size)
                for ((count, off) in runs) {
                    putInt(count)
                    putInt(off)
                }
                val cttsBytes = ctts.toByteArray()
                val delta = cttsBytes.size.toLong()

                // 4. 插入点选在 stts 之后（符合 stsd, stts, ctts, stss, stsc, stsz, stco 推荐顺序）
                val insertPos = stts.end
                // 祖先链：moov -> trak -> mdia -> minf -> stbl，其 box 头都在 insertPos 之前，位置不变
                val ancestors = listOf(moov, trak, mdia, minf, stbl)

                RandomAccessFile(tmpFile, "rw").use { out ->
                    raf.seek(0)
                    val buf = ByteArray(1024 * 1024)
                    var copied = 0L
                    while (copied < insertPos) {
                        val toRead = minOf(buf.size.toLong(), insertPos - copied).toInt()
                        val r = raf.read(buf, 0, toRead)
                        if (r <= 0) throw IllegalStateException("读取 moov 前缀失败")
                        out.write(buf, 0, r)
                        copied += r
                    }
                    out.write(cttsBytes)
                    // 把 moov 剩余部分拷到末尾
                    while (copied < moov.end) {
                        val toRead = minOf(buf.size.toLong(), moov.end - copied).toInt()
                        val r = raf.read(buf, 0, toRead)
                        if (r <= 0) throw IllegalStateException("读取 moov 后缀失败")
                        out.write(buf, 0, r)
                        copied += r
                    }
                    // 回写各祖先容器的新大小
                    for (a in ancestors) {
                        val newSize = a.size + delta
                        out.seek(a.start)
                        if (a.headerSize == 16) {
                            out.writeInt(1)
                            out.writeLong(newSize)
                        } else {
                            out.writeInt(newSize.toInt())
                        }
                    }
                    out.setLength(moov.end + delta)
                    out.fd.sync()
                }
            }

            // 原子替换原文件
            if (!tmpFile.renameTo(mp4File)) {
                tmpFile.copyTo(mp4File, overwrite = true)
                tmpFile.delete()
            }
            return true
        } catch (t: Throwable) {
            tmpFile.delete()
            return false
        }
    }
}
