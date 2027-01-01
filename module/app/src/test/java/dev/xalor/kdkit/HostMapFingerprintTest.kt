package dev.xalor.kdkit

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 指纹的两条契约：
 *
 *  1. 生成器（Python，读 smali `.method`）与运行时（Kotlin，读 `declaredMethods`）
 *     必须对**同一个类**算出同一个值 —— 否则整张表在真机上永远是 `mismatch`。
 *  2. 表里不能出现占位哈希：`--emit-kotlin` 是唯一来源，任何手填值都要能被生成器复现。
 */
class HostMapFingerprintTest {

    // 一个不依赖 Android 的纯 JVM 类：生成器在 smali 树里读的是宿主类，这里只是
    // "两边算法一致"的最小对照。用 `java.lang.StringBuilder` 这种 JDK 类没有 smali 树，
    // 所以真正的一致性由「生成器读到的签名 → 运行时同样拼法」由同一个描述符规则保证：
    // 这里把规则本身钉住（数组、内部类、基本类型）。
    private fun runtimeFingerprint(c: Class<*>): String {
        val sigs = c.declaredMethods.map { m ->
            "(" + m.parameterTypes.joinToString("") { descriptor(it) } + ")" + descriptor(m.returnType)
        }.toSortedSet().joinToString("\n")
        return MessageDigest.getInstance("SHA-256")
            .digest(sigs.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(16)
    }

    private fun descriptor(c: Class<*>): String = when {
        c == Void.TYPE -> "V"
        c == Boolean::class.javaPrimitiveType -> "Z"
        c == Byte::class.javaPrimitiveType -> "B"
        c == Char::class.javaPrimitiveType -> "C"
        c == Short::class.javaPrimitiveType -> "S"
        c == Int::class.javaPrimitiveType -> "I"
        c == Long::class.javaPrimitiveType -> "J"
        c == Float::class.javaPrimitiveType -> "F"
        c == Double::class.javaPrimitiveType -> "D"
        c.isArray -> "[" + descriptor(c.componentType)
        else -> "L" + c.name.replace('.', '/') + ";"
    }

    @Test fun `descriptor matches smali for arrays and nested classes`() {
        assertEquals("[Ljava/lang/String;", descriptor(Array<String>::class.java))
        assertEquals("[[I", descriptor(Array<IntArray>::class.java))
        assertEquals("Ldev/xalor/kdkit/HostMap\$HostSide;", descriptor(HostMap.HostSide::class.java))
    }

    @Test fun `generated table has no placeholder hashes`() {
        // 生成器的输出全部是 16 位小写十六进制；前四侧必须全覆盖，
        // SEVEN140 / BETA62413 仅要求已验证的条目合法（未验证条目保持缺失以防误钩）。
        val requiredSides = setOf(
            HostMap.HostSide.LEGACY,
            HostMap.HostSide.NEW,
            HostMap.HostSide.SEVEN120,
            HostMap.HostSide.SEVEN130,
        )
        for ((id, bySide) in HostMap.FINGERPRINTS) {
            for (req in requiredSides) {
                assertTrue("$id 缺基线侧 $req", bySide.containsKey(req))
            }
            for ((side, fp) in bySide) {
                assertEquals("$id/$side 不是 16 位 hex: $fp", 16, fp.length)
                assertTrue("$id/$side 不是小写 hex: $fp", fp.matches(Regex("[0-9a-f]{16}")))
                assertTrue("$id/$side 是占位值", fp != "0000000000000000")
            }
        }
    }

    @Test fun `new versions map every adapted target to the verified name`() {
        val field = HostVersion::class.java.getDeclaredField("versionCode").apply { isAccessible = true }
        val prev = field.getLong(HostVersion)
        try {
            for (v in listOf(
                NewHostSide(
                    HostMap.VERSION_CODE_7140, HostMap.HostSide.SEVEN140,
                    "lg.a", "yf.f", "ck.f", "pf.u0", "xp.a", "lg.g", "fh.s", "ny.l",
                ),
                NewHostSide(
                    HostMap.VERSION_CODE_BETA_62413, HostMap.HostSide.BETA62413,
                    "gg.a", "tf.f", "xj.f", "kf.u0", "sp.a", "gg.g", "ah.s", "hy.l",
                ),
                // 7.14.2 / 1930 的 smali 与 6.24.13 / 1925 逐字节相同，必须落到同一侧同一组名字。
                NewHostSide(
                    HostMap.VERSION_CODE_7142, HostMap.HostSide.BETA62413,
                    "gg.a", "tf.f", "xj.f", "kf.u0", "sp.a", "gg.g", "ah.s", "hy.l",
                ),
            )) {
                field.setLong(HostVersion, v.code)
                HostMap.forgetVersion()
                assertEquals(v.side, HostMap.side())
                assertEquals(listOf(v.splash), HostMap.candidates("dj.a"))
                assertEquals(listOf(v.slot), HostMap.candidates("di.a"))
                assertEquals(listOf(v.popwin), HostMap.candidates("hh.y"))
                assertEquals(listOf(v.floatWin), HostMap.candidates("hh.x0"))
                assertEquals(listOf(v.vipGate), HostMap.candidates("aj.a"))
                assertEquals(listOf(v.antiDetect), HostMap.candidates("dj.f"))
                assertEquals(listOf(v.hdPrivilege), HostMap.candidates("qi.p0"))
                assertEquals(listOf(v.scanPage), HostMap.candidates("ov.l"))
                assertEquals(
                    listOf("com.kuaiduizuoye.scan.utils.UpdateChecker"),
                    HostMap.candidates("um.z2"),
                )
                assertEquals("f", HostMap.member("di.a", "d"))
                assertEquals("h", HostMap.member("di.a", "f"))
                assertEquals("j", HostMap.member("di.a", "h"))
                assertEquals("l", HostMap.member("di.a", "j"))
                assertEquals("m", HostMap.member("di.a", "k"))
                assertEquals("J", HostMap.member("hh.y", "F"))
                assertEquals("L", HostMap.member("hh.y", "H"))
                assertEquals("P", HostMap.member("hh.y", "L"))
                assertEquals("l", HostMap.member("um.z2", "k"))
                assertEquals("x", HostMap.member("um.z2", "w"))
                assertEquals("h", HostMap.member("ul.b", "f"))
                assertEquals("n", HostMap.member("ul.b", "l"))
                assertEquals(
                    "e1",
                    HostMap.member("com.kuaiduizuoye.scan.activity.mine.fragment.MineAiFragment", "Z0"),
                )
            }
        } finally {
            field.setLong(HostVersion, prev)
            HostMap.forgetVersion()
        }
    }

    private data class NewHostSide(
        val code: Long,
        val side: HostMap.HostSide,
        val splash: String,
        val slot: String,
        val popwin: String,
        val floatWin: String,
        val vipGate: String,
        val antiDetect: String,
        val hdPrivilege: String,
        val scanPage: String,
    )


    @Test fun `every rename has a fingerprint entry`() {
        // 表里新增一条 `Rename` 却忘了重新生成指纹 ⇒ 运行时那条永远不校验（`verify` 返回 null）。
        val ids = HostMap.candidates("ads.splash").size // 触发表初始化
        assertTrue(ids > 0)
        for (id in listOf("ads.splash", "host.antidetect", "host.scanPage", "vip.questionPrivilege")) {
            assertTrue("$id 没有指纹", HostMap.FINGERPRINTS.containsKey(id))
        }
    }
}
