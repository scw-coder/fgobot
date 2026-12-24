package fgobot.app

internal enum class DockSide { LEFT, RIGHT }

/** 停靠时避开屏幕边缘的前摄，优先挪到距离更近的一侧。 */
internal fun dockY(y: Int, height: Int, screen: Int, top: Int, bottom: Int, gap: Int): Int {
    val above = top - gap - height
    val below = bottom + gap
    if (y <= above || y >= below) return y
    return if (above >= 0 && (y - above <= below - y || below + height > screen)) above
    else below.coerceAtMost((screen - height).coerceAtLeast(0))
}

/** 只在拖动结束时吸附。坐标相对可用区域，屏幕挖孔和系统栏不计入宽度。 */
internal fun dockSide(x: Int, viewWidth: Int, availableWidth: Int, threshold: Int): DockSide? {
    val travel = availableWidth - viewWidth
    if (viewWidth <= 0 || travel <= 0) return null
    val margin = threshold.coerceIn(0, travel / 2)
    return when {
        x <= margin -> DockSide.LEFT
        x >= travel - margin -> DockSide.RIGHT
        else -> null
    }
}

fun clampOverlayPosition(
    x: Int,
    y: Int,
    viewWidth: Int,
    viewHeight: Int,
    screenWidth: Int,
    screenHeight: Int,
): Pair<Int, Int> {
    val maxX = if (viewWidth > 0) (screenWidth - viewWidth).coerceAtLeast(0) else screenWidth
    val maxY = if (viewHeight > 0) (screenHeight - viewHeight).coerceAtLeast(0) else screenHeight
    return x.coerceIn(0, maxX) to y.coerceIn(0, maxY)
}

fun isTapNotDrag(dx: Int, dy: Int, slop: Int): Boolean =
    kotlin.math.abs(dx) <= slop && kotlin.math.abs(dy) <= slop

fun nextMarqueeScroll(current: Int, textWidth: Int, viewWidth: Int, step: Int): Int {
    if (viewWidth <= 0) return 0
    // 放得下就不滚，并用一个负偏移把它摆到正中：scrollX 为负等于把内容往右推。
    // 居中不能靠 View 的 gravity —— 见下面那段关于 VERY_WIDE 的说明。
    if (textWidth <= viewWidth) return -(viewWidth - textWidth) / 2
    val next = current + step
    return if (next >= textWidth) -viewWidth else next
}
