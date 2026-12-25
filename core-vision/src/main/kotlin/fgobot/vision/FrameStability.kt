package fgobot.vision

import kotlin.math.abs

object FrameStability {

    val STABLE_MAX_DIFF get() = BattleConfig.current.vision.stableMaxDiff

    const val SAMPLE_STRIDE = 4

    /** 两帧在 [Rois.STABILITY] 内的平均绝对灰度差，0–255 尺度。 */
    fun meanAbsDiff(a: Frame, b: Frame): Double {
        require(a.width == b.width && a.height == b.height) {
            "两帧尺寸不同，无法逐像素比较：${a.width}x${a.height} vs ${b.width}x${b.height}"
        }
        val r = Rois.STABILITY.toPixels(a.width, a.height)
        val yEnd = r.top + r.height
        val xEnd = r.left + r.width
        var sum = 0.0
        var n = 0
        var y = r.top
        while (y < yEnd) {
            val rowBase = y * a.width
            var x = r.left
            while (x < xEnd) {
                sum += abs(luma(a.pixels[rowBase + x]) - luma(b.pixels[rowBase + x]))
                n++
                x += SAMPLE_STRIDE
            }
            y += SAMPLE_STRIDE
        }
        return if (n == 0) 0.0 else sum / n
    }

    /** [meanAbsDiff] 的读数是否算「画面已经静下来」。 */
    fun isStable(diff: Double): Boolean = diff <= STABLE_MAX_DIFF

    /** BT.601 灰度。入参是 ARGB_8888 打包整数（[Frame.pixels] 的格式）。 */
    private fun luma(argb: Int): Double =
        0.299 * ((argb shr 16) and 0xFF) +
            0.587 * ((argb shr 8) and 0xFF) +
            0.114 * (argb and 0xFF)
}
