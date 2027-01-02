package dev.xalor.kdkit.features.host

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp4CttsTest {
    private fun beInt(v: Int) = ByteBuffer.allocate(4).putInt(v).array()
    private fun box(type: String, body: ByteArray) = ByteArrayOutputStream().apply {
        write(beInt(8 + body.size)); write(type.toByteArray(Charsets.ISO_8859_1)); write(body)
    }.toByteArray()
    private fun fullBox(type: String, version: Int, body: ByteArray) = box(type, byteArrayOf(version.toByte(), 0, 0, 0) + body)

    @Test fun `injects ctts after stts and updates ancestor sizes without moving mdat`() {
        val dir = File(java.nio.file.Files.createTempDirectory("ctts_test").toString())
        try {
            val mdatBody = ByteArray(2048) { (it and 0xFF).toByte() }
            val mdat = box("mdat", mdatBody)
            val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000".toByteArray(Charsets.ISO_8859_1))

            // stts / stsz(sample_count=4) / stco(chunk_offset 指向 mdat 内绝对位置)
            val stts = fullBox("stts", 0, beInt(2) + beInt(4) + beInt(1500) + beInt(1) + beInt(3000))
            val stsz = fullBox("stsz", 0, beInt(0) + beInt(4) + beInt(100) + beInt(200) + beInt(300) + beInt(400))
            val mdatPayloadAbs = (ftyp.size + 8).toInt()
            val stco = fullBox("stco", 0, beInt(1) + beInt(mdatPayloadAbs))
            val stbl = box("stbl", stts + stsz + stco)
            val minf = box("minf", stbl)
            val mdhd = fullBox("mdhd", 0, beInt(0) + beInt(0) + beInt(90000) + beInt(6000) + beInt(0x55c4) + beInt(0))
            val hdlr = fullBox("hdlr", 0, beInt(0) + "vide".toByteArray(Charsets.ISO_8859_1) + ByteArray(12))
            val mdia = box("mdia", mdhd + hdlr + minf)
            val trak = box("trak", mdia)
            val moov = box("moov", trak)
            val f = File(dir, "sample.mp4")
            f.writeBytes(ftyp + mdat + moov)

            val ok = Mp4Ctts.injectVideoCtts(f, longArrayOf(3000, 7500, 7500, 0))
            assertTrue(ok)

            val out = f.readBytes()
            // mdat 前缀字节与内容完全未动
            assertArrayEquals(ftyp + mdat, out.copyOfRange(0, ftyp.size + mdat.size))
            // 新 moov 大小 = 旧 moov 大小 + ctts box 大小（4 条样本分 3 个 run：ctts box = 16 + 3*8 = 40 字节）
            val newMoovOff = ftyp.size + mdat.size
            val newMoovSize = ByteBuffer.wrap(out, newMoovOff, 4).int
            assertEquals(moov.size + 40, newMoovSize)
            assertEquals(out.size, newMoovOff + newMoovSize)

            // 在 stbl 里查找 ctts 的位置与内容
            val moovBoxStart = newMoovOff
            // stbl 紧跟 trak->mdia->minf，且 ctts 紧跟 stts 后面
            val sttsPos = out.size - (stsz.size + stco.size + stts.size + 40)
            // 更稳妥：按字节找 'ctts' fourcc
            var cttsTypeIdx = -1
            for (i in moovBoxStart until out.size - 8) {
                if (out[i] == 'c'.code.toByte() && out[i + 1] == 't'.code.toByte() &&
                    out[i + 2] == 't'.code.toByte() && out[i + 3] == 's'.code.toByte()) { cttsTypeIdx = i; break }
            }
            assertTrue(cttsTypeIdx > 0)
            val cttsSize = ByteBuffer.wrap(out, cttsTypeIdx - 4, 4).int
            assertEquals(40, cttsSize)
            val cttsBody = ByteBuffer.wrap(out, cttsTypeIdx + 4, 32)
            assertEquals(0x01000000, cttsBody.int) // version 1
            assertEquals(3, cttsBody.int)         // entry_count = 3
            assertEquals(1, cttsBody.int); assertEquals(3000, cttsBody.int)
            assertEquals(2, cttsBody.int); assertEquals(7500, cttsBody.int)
            assertEquals(1, cttsBody.int); assertEquals(0, cttsBody.int)

            // ctts 紧跟在 stts 之后：stts 结束位置 == ctts box 起始位置
            val cttsBoxStart = cttsTypeIdx - 4
            assertEquals(sttsPos + stts.size, cttsBoxStart)

            // stco 中的 chunk_offset 没变
            val stcoNewOff = cttsBoxStart + 40 + stsz.size
            val stcoChunkOffset = ByteBuffer.wrap(out, stcoNewOff + 16, 4).int
            assertEquals(mdatPayloadAbs, stcoChunkOffset)
        } finally {
            dir.deleteRecursively()
        }
    }
}
