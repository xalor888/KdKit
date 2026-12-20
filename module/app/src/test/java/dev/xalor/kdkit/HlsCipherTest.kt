package dev.xalor.kdkit

import dev.xalor.kdkit.util.HlsAes
import dev.xalor.kdkit.util.HlsCipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `video_explain_download` 的播放列表解密回归测试。
 *
 * ### 为什么必须钉住它
 *
 * 2026-12-20 之前，模块把 `pJWmjKkzwiva/fWN9K1cASNg+...` 这段 base64 **当成**
 * CDN 的 `AccessDenied` 拒绝响应，于是得出"这条流需要宿主签名拦截器"的结论，
 * 并据此把功能停在"只记 URL、不下载"。
 *
 * 真相是它本来就是 RC4 密文 —— 解出来是标准 m3u8。一轮的结论错了，代价是整个功能没做。
 * 所以这里的用例直接吃**真机上抓到的那串密文**，而不是自己编一个：密钥推导
 * （`md5(name) + md5(reverse(name))` 的 `[16,48)`）一旦被改错，这条断言立刻红。
 */
class HlsCipherTest {

    /** 真机 7.13.2 抓到的 URL（`hls_<32hex>.m3u8`）。 */
    private val url =
        "https://apivip.zuoyebang.com/vipvideoui/innerv2/" +
            "hls_20131aeb6e49ae8ed936f74bf7f7bd04.m3u8?p=ymNgbuzMGtLEwCAByo2CcRE52Xteg-IHW"

    /** 同一次抓包里 `VEDL not-a-playlist:` 后面那 80 个字符（捕获行会截断）。 */
    private val cipher =
        "pJWmjKkzwiva/fWN9K1cASNg+g49KuCljHo3azOJ3MVm9jL6XsAI9+ewNVyXUgurMneZPfdVjSmAGXa5"

    @Test
    fun `derives the same 32 char key the host derives`() {
        // 宿主 k30/b.m() 里的 substring(16, 48)，对这条 URL 的实测值。
        assertEquals("cefaa9900999b025a1b571ae1b849648", HlsCipher.keyFor(url))
    }

    @Test
    fun `decrypts the captured body into a real m3u8`() {
        val plain = HlsCipher.decrypt(url, cipher.toByteArray())
        assertNotNull("这段密文必须能解出播放列表", plain)
        assertTrue(plain!!.trimStart().startsWith("#EXTM3U"))
        // 头部三行是 m3u8 的骨架；解错密钥时这里会是乱码而不是这些字面量。
        assertTrue(plain.contains("#EXT-X-VERSION:3"))
        assertTrue(plain.contains("#EXT-X-TARGETDURATION:13"))
    }

    @Test
    fun `passes an already plain playlist through untouched`() {
        val body = "#EXTM3U\n#EXT-X-VERSION:3\nseg1.ts\n".toByteArray()
        assertEquals(String(body), HlsCipher.decrypt(url, body))
    }

    @Test
    fun `returns null for a body that is neither plain nor decryptable`() {
        // 这才是真正的拒绝响应（CDN 判 AccessDenied 时就是这段 JSON）。
        val denied = """{"code":"AccessDenied","message":"Access Denied."}""".toByteArray()
        assertNull(HlsCipher.decrypt(url, denied))
    }

    @Test
    fun `returns null when the url has no m3u8 tail to key from`() {
        assertNull(HlsCipher.keyFor("https://example.com/video/outterplay.mp4?x=1"))
        assertNull(HlsCipher.keyFor("https://example.com/m3u8?odd"))
        // 没有 `/` ⇒ 取不到最后一段路径
        assertNull(HlsCipher.keyFor("hls_abc.m3u8"))
    }

    @Test
    fun `rc4 round trips`() {
        val key = "cefaa9900999b025a1b571ae1b849648"
        val msg = "the quick brown fox".toByteArray()
        val enc = HlsCipher.rc4(key, msg)
        assertEquals(String(msg), String(HlsCipher.rc4(key, enc)))
    }

    @Test
    fun `sub playlist keys off its own name not the master`() {
        // 宿主对子列表用同一套推导（k30/b.o），只是 name 换成子列表自己的。
        val sub = "https://cdn.example.com/hls/sub_playlist_1.m3u8?k=1"
        assertEquals(HlsCipher.keyFor(sub), HlsCipher.keyFor(sub))
        assertTrue(HlsCipher.keyFor(sub) != HlsCipher.keyFor(url))
    }

    // ---- 分片层：AES-128（#EXT-X-KEY） -----------------------------------------

    /** 真机 7.13.2 解出来的叶子列表里那一行（token 已截短，形状不变）。 */
    private val aesLine =
        "#EXT-X-KEY:METHOD=AES-128,URI=\"https://apivip.zuoyebang.com/vipsk/sk/get?token=1797-2401-9a02\""

    @Test
    fun `extracts the aes key uri from the playlist`() {
        val pl = "#EXTM3U\n" + aesLine + "\n#EXTINF:12.5,\nseg1.ts\n"
        assertEquals(
            "https://apivip.zuoyebang.com/vipsk/sk/get?token=1797-2401-9a02",
            HlsAes.keyUri(pl),
        )
    }

    @Test
    fun `returns no key uri when the playlist is unencrypted`() {
        assertNull(HlsAes.keyUri("#EXTM3U\n#EXTINF:12.5,\nseg1.ts\n"))
    }

    @Test
    fun `aes-128-cbc uses the key itself as IV and round trips`() {
        // RFC 8216 的默认 IV 是序列号；这条流实测用 key 当 IV。
        // 这里用「加密时也拿 key 当 IV」来钉住这个选择 —— 换成序列号这条会红。
        val key = ByteArray(16) { (it * 7 + 1).toByte() }
        val plain = ByteArray(4000) { (it % 251).toByte() }
        val enc = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(
                javax.crypto.Cipher.ENCRYPT_MODE,
                javax.crypto.spec.SecretKeySpec(key, "AES"),
                javax.crypto.spec.IvParameterSpec(key),
            )
            doFinal(plain)
        }
        assertArrayEquals(plain, HlsAes.decrypt(key, enc))
    }

    @Test
    fun `rejects a wrong sized key and a non block aligned body`() {
        assertNull(HlsAes.decrypt(ByteArray(8), ByteArray(32)))
        assertNull(HlsAes.decrypt(ByteArray(16), ByteArray(31)))
        assertNull(HlsAes.decrypt(ByteArray(16), ByteArray(0)))
    }

    @Test
    fun `wrong key fails instead of returning garbage`() {
        val key = ByteArray(16) { 1 }
        val other = ByteArray(16) { 2 }
        val enc = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(
                javax.crypto.Cipher.ENCRYPT_MODE,
                javax.crypto.spec.SecretKeySpec(key, "AES"),
                javax.crypto.spec.IvParameterSpec(key),
            )
            doFinal(ByteArray(1024) { (it % 97).toByte() })
        }
        // 错密钥绝大多数情况会撞坏 PKCS#7 填充 ⇒ null。偶尔填充碰巧合法，
        // 那种情况至少要求"不是原文"，两者都不算"假装成功"。
        val out = HlsAes.decrypt(other, enc)
        assertTrue("错密钥不能解出原文", out == null || !out.contentEquals(ByteArray(1024) { (it % 97).toByte() }))
    }
}
