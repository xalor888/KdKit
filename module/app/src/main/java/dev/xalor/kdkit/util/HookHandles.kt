package dev.xalor.kdkit.util

import java.util.concurrent.ConcurrentHashMap

/**
 * 按 feature 归属的钩子撤销句柄。
 *
 * 为什么单独成对象：`Xp` 依赖 Android/框架类，JVM 单测里加载不起来；而"回滚到底有没有
 * 真的撤掉"必须能测。这里只保存 `() -> Unit`，与 libxposed 的 `HookHandle` 解耦。
 */
object HookHandles {

    private val byOwner = ConcurrentHashMap<String, MutableList<() -> Unit>>()

    fun add(ownerId: String, unhook: () -> Unit) {
        byOwner.computeIfAbsent(ownerId) {
            java.util.Collections.synchronizedList(mutableListOf())
        }.add(unhook)
    }

    fun count(ownerId: String): Int = byOwner[ownerId]?.size ?: 0

    /** 撤销并清空 [ownerId] 名下的句柄；返回成功撤销的条数。 */
    fun unhookAll(ownerId: String): Int {
        val list = byOwner.remove(ownerId) ?: return 0
        var n = 0
        synchronized(list) {
            for (unhook in list) {
                try {
                    unhook()
                    n++
                } catch (_: Throwable) {
                }
            }
            list.clear()
        }
        return n
    }

    fun reset() {
        byOwner.clear()
    }
}
