package fgobot.vision

import kotlin.math.abs

/**
 * 同一名从者的三个技能图标中心。只存稀疏灰度样本，不保留整帧。
 * 动画期间技能栏可能整块收起，仅靠下方区域静止不能证明已经回到技能界面。
 */
class SkillBarSnapshot private constructor(private val icons: List<IntArray>) {

    fun confirmsUse(before: SkillBarSnapshot, slot: Int): Boolean {
        if (slot !in 1..3) return false
        return icons.indices.all { i ->
            val a = before.icons[i]
            val b = icons[i]
            if (i == slot - 1) {
                a.average() - b.average() >= 25 && a.indices.sumOf { abs(a[it] - 2 * b[it]) } <= 16 * a.size
            } else {
                a.indices.sumOf { abs(a[it] - b[it]) } <= 5 * a.size
            }
        }
    }

    companion object {
        fun capture(frame: Frame, servant: Int): SkillBarSnapshot? {
            if (frame.width != Rois.REFERENCE_WIDTH || frame.height != Rois.REFERENCE_HEIGHT) return null
            return SkillBarSnapshot((1..3).map { slot ->
                val r = Rois.servantSkill(servant, slot).toPixels(frame.width, frame.height)
                val cols = (r.width + 3) / 4
                IntArray(cols * ((r.height + 3) / 4)) { i ->
                    val pixel = frame.pixel(r.left + i % cols * 4, r.top + i / cols * 4)
                    (77 * ((pixel shr 16) and 255) + 150 * ((pixel shr 8) and 255) + 29 * (pixel and 255)) shr 8
                }
            })
        }
    }
}
