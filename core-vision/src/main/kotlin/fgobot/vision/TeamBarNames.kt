package fgobot.vision

object TeamBarNames {

    const val FIRST_X = 0.13405f

    const val STEP_X = 0.20034f

    const val Y = 0.9278f

    const val W = 0.09154f

    const val H = 0.0380f

    /** 搜索窗余量，与 `Rois` 里「锚点搜索窗口」一节同尺度。 */
    private const val MARGIN_X = 0.003f
    private const val MARGIN_Y = 0.004f

    /** 名字框本身。用于烤模板与裁待识别区域。 */
    fun roi(slot: Int): Roi {
        require(slot in 1..3) { "slot 必须在 1..3，实际 $slot" }
        return Roi(FIRST_X + STEP_X * (slot - 1), Y, W, H)
    }

    /**
     * [roi] 的搜索窗。余量存在的理由与 `Rois` 那一节相同：容忍不同设备上
     * 归一化换算的取整误差，**不是**为了搜一个会移动的元素——队伍栏的位置是固定的。
     */
    fun searchRoi(slot: Int): Roi {
        val a = roi(slot)
        return Roi(a.x - MARGIN_X, a.y - MARGIN_Y, a.w + 2 * MARGIN_X, a.h + 2 * MARGIN_Y)
    }
}
