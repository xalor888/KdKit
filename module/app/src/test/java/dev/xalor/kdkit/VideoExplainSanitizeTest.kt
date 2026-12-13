package dev.xalor.kdkit

import dev.xalor.kdkit.features.host.VideoExplainUnlock
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `video_explain_unlock` 的第二层（播放器参数改写）的回归测试。
 *
 * 为什么值得单独测：`platformRTCVideo` 的 JSON 同时携带**流地址与解密参数**
 * 和**会员蒙层配置**。手滑把 `encrypt` / `videoPlayKey` 一起清掉，症状不是"门禁没绕过"，
 * 而是"视频直接解不出来"—— 看起来与功能无关，排查会从钩子一路找到播放器。
 * 所以这里钉住两件事：门禁/蒙层字段被改、**播放参数原样保留**。
 */
class VideoExplainSanitizeTest {

    private fun sample(): JSONObject = JSONObject(
        """
        {
          "hasBuy": 0,
          "freeType": 1,
          "freePercent": 0.1,
          "freeTime": 30,
          "vipStatus": 0,
          "svipStatus": 0,
          "maskUrl": "zyb://kd-vip/page/vip-player-mask",
          "preVideoMaskLink": "zyb://kd-vip/page/vip-video-mask",
          "playEndMaskUrl": "zyb://kd-vip/page/vip-video-mask",
          "vipUrl": "zyb://kd-vip/page/vip-buy",
          "yinliuURL": "zyb://kd-vip/page/svip-video-mask",
          "url": "https://apivip.zuoyebang.com/vipvideoui/video/outterplay.m3u8?x=1",
          "videoPlayKey": "k3y",
          "encrypt": 1,
          "videoExpire": "1700000000"
        }
        """.trimIndent(),
    )

    @Test
    fun `marks the video as bought and unlimited`() {
        val json = sample()
        assertTrue(VideoExplainUnlock.sanitize(json))
        assertEquals(1, json.getInt("hasBuy"))
        assertEquals(0, json.getInt("freeType"))
        assertEquals(1.0, json.getDouble("freePercent"), 1e-9)
        assertEquals(0, json.getInt("freeTime"))
        assertEquals(1, json.getInt("vipStatus"))
        assertEquals(1, json.getInt("svipStatus"))
    }

    @Test
    fun `clears mask links but keeps playback parameters`() {
        val json = sample()
        val url = json.getString("url")
        VideoExplainUnlock.sanitize(json)
        for (k in listOf("maskUrl", "preVideoMaskLink", "playEndMaskUrl", "vipUrl", "yinliuURL")) {
            assertEquals("$k 应该被清空", "", json.getString(k))
        }
        assertEquals("流地址不能被改", url, json.getString("url"))
        assertEquals("解密必须保留", "k3y", json.getString("videoPlayKey"))
        assertEquals(1, json.getInt("encrypt"))
        assertEquals("1700000000", json.getString("videoExpire"))
    }

    @Test
    fun `unrelated json is untouched`() {
        val json = JSONObject("""{"sid":"s","tid":"t"}""")
        VideoExplainUnlock.sanitize(json)
        assertEquals("s", json.getString("sid"))
        assertEquals("t", json.getString("tid"))
        assertFalse(json.has("encrypt"))
    }
}
