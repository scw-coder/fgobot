package fgobot.vision

import kotlin.math.abs

/** 从者强化页左侧的「当前等级 / 等级上限」。只比较同一行的字形，不读右侧强化预览。 */
object ServantLevelCap {
    /** true 已满，false 确认未满，null 无法确认。调用方需先识别从者强化页。 */
    fun read(frame: Frame): Boolean? {
        if (frame.width != Rois.REFERENCE_WIDTH || frame.height != Rois.REFERENCE_HEIGHT) return null
        val row = frame.crop(Rois.SERVANT_LEVEL)
        // 白字外沿的黑边会和「等级」及相邻数字粘连。仅保留白色笔画及其抗锯齿边缘。
        for (i in row.pixels.indices) {
            val p = row.pixels[i]
            val white = minOf(p shr 16 and 255, p shr 8 and 255, p and 255)
            row.pixels[i] = (white - 210).coerceAtLeast(0) * 0x010101 or 0xff000000.toInt()
        }
        val glyphs = split(row)
        val slash = glyphs.indices.singleOrNull { isSlash(row, glyphs[it]) } ?: return null
        val capDigits = glyphs.size - slash - 1
        if (slash !in 1..3 || capDigits !in slash..3) return null
        if (glyphs.zipWithNext().any { (a, b) -> b.left - a.left !in 24..43 }) return null
        for ((index, glyph) in glyphs.withIndex()) {
            if (index != slash && glyph.width !in 13..31) return null
            if (!isComplete(row, glyph)) return null
        }
        if (slash < capDigits) return false // 含 1/20、99/100 等位数不同的情况

        // 逐位比较，避免 102/104 这样的数字因前两位相同而得到很高的整行相似度。
        // empty.jpg 中两边的 1、0 相关系数均 > 0.96，2 与 4 < 0.10。
        val worst = (0 until slash).minOf { i ->
            val a = glyphs[i]
            val b = glyphs[slash + 1 + i]
            if (abs(a.width - b.width) > 2) return false
            val left = b.left - 2
            val width = minOf(a.width + 4, row.width - left)
            matchTemplate(row, row.crop(a), PixelRect(left, 0, width, row.height), stride = 1).score
        }
        return when {
            worst >= 0.88f -> true
            worst < 0.75f -> false
            else -> null
        }
    }

    private fun Frame.isInk(x: Int, y: Int) = (pixel(x, y) and 255) >= 22

    private fun isComplete(row: Frame, glyph: PixelRect): Boolean {
        var ink = 0
        val height = (0 until row.height).count { y ->
            val count = (glyph.left until glyph.left + glyph.width).count { x -> row.isInk(x, y) }
            ink += count
            count > 0
        }
        return height in 36..45 && ink in 60..(glyph.width * height / 2)
    }

    private fun split(row: Frame): List<PixelRect> = buildList {
        var start = -1
        for (x in 0..row.width) {
            val hasInk = x < row.width && (0 until row.height).count { y -> row.isInk(x, y) } >= 2
            if (hasInk && start < 0) start = x
            if (!hasInk && start >= 0) {
                add(PixelRect(start, 0, x - start, row.height))
                start = -1
            }
        }
    }

    /** 斜线与 1 都很窄，只有斜线的白色笔画从右上移向左下。 */
    private fun isSlash(row: Frame, glyph: PixelRect): Boolean {
        if (glyph.width !in 10..15) return false
        val mid = glyph.left + glyph.width / 2
        return (14..20).all { y -> (mid until glyph.left + glyph.width).any { x -> row.isInk(x, y) } } &&
            (44..50).all { y -> (glyph.left until mid).any { x -> row.isInk(x, y) } }
    }
}
