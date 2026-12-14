package dev.xalor.kdkit.features.host

/**
 * 深色模式里可以离线单测的判定。
 *
 * 把这些从 View 遍历中拆出来，是为了让“图标容器不碰内容、只改纯色底”和
 * “卡片用 elevated 层级”这两条纪律有可执行的回归测试 —— 它们都不是
 * “看起来差不多”能验证的东西。
 */
object HostUiPolicy {

    /**
     * 容器里若有 ImageView 子孙、且自身不是图片类，则只能改它的纯色背景，
     * **不能**加 colorFilter / 改位图 / 改文字 Paint。
     */
    fun onlyRecolorContainerBackground(hasImageChild: Boolean, backgroundIsPureColor: Boolean): Boolean =
        hasImageChild && backgroundIsPureColor

    /**
     * 深色卡片颜色：
     *  * 页面根 / 满屏大块 -> surface；
     *  * 圆角卡片或面积小于 90% 屏的分组 -> elevated（保证边界可见）。
     */
    fun targetSurface(
        isRoot: Boolean,
        rounded: Boolean,
        areaFraction: Float,
        surface: Int,
        elevated: Int,
    ): Int = when {
        isRoot -> surface
        rounded -> elevated
        areaFraction < 0.90f -> elevated
        else -> surface
    }
}
