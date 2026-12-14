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
        // 生成器的输出全部是 16 位小写十六进制；手填的"看起来像"的串也要符合这一点，
        // 但占位值通常是递增/重复的。这里至少钉住格式与"没有全零"。
        for ((id, bySide) in HostMap.FINGERPRINTS) {
            assertTrue("$id 缺某一侧", bySide.size == HostMap.HostSide.values().size)
            for ((side, fp) in bySide) {
                assertEquals("$id/$side 不是 16 位 hex: $fp", 16, fp.length)
                assertTrue("$id/$side 不是小写 hex: $fp", fp.matches(Regex("[0-9a-f]{16}")))
                assertTrue("$id/$side 是占位值", fp != "0000000000000000")
            }
        }
    }

    @Test fun `every rename has a fingerprint entry`() {
        // 表里新增一条 `Rename` 却忘了重新生成指纹 ⇒ 运行时那条永远不校验（`verify` 返回 null）。
        val ids = HostMap.candidates("ads.splash").size // 触发表初始化
        assertTrue(ids > 0)
        for (id in listOf("ads.splash", "host.antidetect", "host.scanPage", "vip.questionPrivilege")) {
            assertTrue("$id 没有指纹", HostMap.FINGERPRINTS.containsKey(id))
        }
    }
}
