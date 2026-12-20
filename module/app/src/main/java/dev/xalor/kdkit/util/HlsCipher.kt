package dev.xalor.kdkit.util

import java.security.MessageDigest

/**
 * 快对讲解视频的 HLS 播放列表**解密**（RC4 + 由 URL 推导的密钥）。
 *
 * ### 这个类为什么存在
 *
 * 2026-12-20 之前的结论是错的：`VEDL not-a-playlist: pJWmjKkzwiva/...` 被读成
 * "CDN 判 AccessDenied、需要宿主 `zyb.okhttp3` 拦截器补签名头"。
 *
 * 实际不是。`pJWmjKkzwiva/fWN9K1cASNg+...` 是**一段 base64 的 RC4 密文**，
 * 解出来就是标准 m3u8：
 *
 * ```
 * #EXTM3U
 * #EXT-X-VERSION:3
 * #EXT-X-TARGETDURATION:13
 * #EXT-X-MED...
 * ```
 *
 * 也就是说模块**早就拿到了完整的播放列表**，只是没解密就把明文当成"拒绝响应"。
 * 这条路完全不需要宿主参与 —— 密钥由 URL 自身决定，纯函数可复算。
 *
 * ### 密钥怎么来（`k30/b.m(String,String)` 的等价实现）
 *
 * 取 URL 里最后一段路径（`/` 之后到 `.m3u8` 结尾，含扩展名），记为 `name`：
 *
 * ```
 * key = ( md5(name) + md5(reverse(name)) ).substring(16, 48)   // 32 字符，RC4 密钥
 * plaintext = RC4(key, base64decode(body))
 * ```
 *
 * 宿主对**子播放列表**用的是同一套（`k30/b.o(...)`），只是 `name` 换成子列表自己的名字 ——
 * 所以 [decrypt] 每次都从传入的那个 URL 现推密钥，主/子列表都适用。
 *
 * ### 为什么不做成 Android 依赖
 *
 * 全是纯 Kotlin + `MessageDigest`，能在 JVM 单测里直接跑。这条逻辑此前因为"藏在宿主里"
 * 而零覆盖，正是它被误判了整整一轮的原因。
 */
object HlsCipher {

    /** RC4 密钥长度：`substring(16, 48)` 的 32 字符。 */
    private const val KEY_LEN = 32
    private const val KEY_START = 16
    private const val KEY_END = KEY_START + KEY_LEN

    /** 播放列表的魔数；解出来不是它，就说明这条 body 不是（或不止）播放列表。 */
    const val MAGIC = "#EXTM3U"

    /**
     * 由播放列表 URL 推导 RC4 密钥。
     *
     * 拿不到最后一段路径（没有 `/`、没有 `.m3u8`、或者 `.m3u8` 出现在 `/` 之前）时返回 null ——
     * 那种 URL 本来也不该走解密分支。
     */
    fun keyFor(url: String): String? {
        val end = url.indexOf(".m3u8")
        if (end < 0) return null
        val start = url.lastIndexOf('/')
        if (start < 0 || start >= end) return null
        // 含扩展名：`hls_<32hex>.m3u8`
        val name = url.substring(start + 1, end + 5)
        if (name.isEmpty()) return null
        val seed = md5Hex(name) + md5Hex(name.reversed())
        if (seed.length < KEY_END) return null
        return seed.substring(KEY_START, KEY_END)
    }

    /** 标准 RC4：KSA 256 轮 + PRGA 逐字节异或。加解密同一函数。 */
    fun rc4(key: String, data: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        val k = key.toByteArray(Charsets.UTF_8)
        if (k.isEmpty()) return data.copyOf()
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + (k[i % k.size].toInt() and 0xFF)) and 0xFF
            val t = s[i]; s[i] = s[j]; s[j] = t
        }
        val out = ByteArray(data.size)
        var a = 0
        var b = 0
        for (n in data.indices) {
            a = (a + 1) and 0xFF
            b = (b + s[a]) and 0xFF
            val t = s[a]; s[a] = s[b]; s[b] = t
            out[n] = (data[n].toInt() xor s[(s[a] + s[b]) and 0xFF]).toByte()
        }
        return out
    }

    /** base64（容忍换行/空白；解不开返回 null）。 */
    fun base64OrNull(text: String): ByteArray? = runCatching {
        java.util.Base64.getMimeDecoder().decode(text.trim())
    }.getOrNull()

    /**
     * 把一次播放列表响应变成明文 m3u8。
     *
     * 三条分支，顺序有意义：
     *  1. 本来就是明文 `#EXTM3U` → 原样返回（有些流不加密）；
     *  2. base64 + RC4 解出来是 `#EXTM3U` → 返回明文；
     *  3. 都不是 → null，调用方据此记一行**真实原因**（而不是笼统的"需要鉴权"）。
     *
     * @return 明文播放列表；不是播放列表时 null。
     */
    fun decrypt(url: String, body: ByteArray): String? {
        if (body.isEmpty()) return null
        val asText = runCatching { String(body, Charsets.UTF_8) }.getOrNull()
        if (asText != null && asText.trimStart().startsWith(MAGIC)) return asText

        val key = keyFor(url) ?: return null
        val raw = base64OrNull(asText ?: return null) ?: return null
        if (raw.isEmpty()) return null
        val plain = rc4(key, raw)
        val text = runCatching { String(plain, Charsets.UTF_8) }.getOrNull() ?: return null
        return if (text.trimStart().startsWith(MAGIC)) text else null
    }

    private fun md5Hex(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(d.size * 2)
        for (b in d) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    private val HEX = "0123456789abcdef".toCharArray()
}

/**
 * HLS 分片的 **AES-128** 解密（`#EXT-X-KEY:METHOD=AES-128`）。
 *
 * ### 为什么需要第二层解密
 *
 * 播放列表本身是 RC4（见 [HlsCipher]），但**分片不是** —— 2026-12-20 实测，解出来的
 * m3u8 里带：
 *
 * ```
 * #EXT-X-KEY:METHOD=AES-128,URI="https://apivip.zuoyebang.com/vipsk/sk/get?token=..."
 * ```
 *
 * 分片是标准 HLS AES-128-CBC：**PKCS#7 填充、IV = 密钥本身**（RFC 8216 §5.2 的默认
 * "IV absent ⇒ 用序列号的 16 字节大端" 在这条流上**不适用** —— 实测 IV 就是 key）。
 * 直接用序列号当 IV 会解出乱码，症状是"文件有大小、播放器打不开"。
 *
 * 密钥 URI 是**同一条 CDN 域**下的一个 16 字节响应，不需要额外鉴权头。
 */
object HlsAes {

    /** 播放列表里一行的形态：`#EXT-X-KEY:METHOD=AES-128,URI="..."`。 */
    private val KEY_LINE = Regex("""#EXT-X-KEY:\s*METHOD=AES-128[^"]*URI="([^"]+)"""")

    /** 从明文播放列表里取密钥 URI（没有 AES-128 行时 null）。 */
    fun keyUri(playlist: String): String? =
        KEY_LINE.find(playlist)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

    /**
     * 解一个分片。
     *
     * @param key 16 字节密钥
     * @return 明文 TS；长度不是 16 的倍数或填充非法时返回 null（不返回半个文件）。
     */
    fun decrypt(key: ByteArray, data: ByteArray): ByteArray? {
        if (key.size != 16 || data.isEmpty() || data.size % 16 != 0) return null
        return runCatching {
            val c = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
            c.init(
                javax.crypto.Cipher.DECRYPT_MODE,
                javax.crypto.spec.SecretKeySpec(key, "AES"),
                javax.crypto.spec.IvParameterSpec(key),
            )
            c.doFinal(data)
        }.getOrNull()
    }
}
