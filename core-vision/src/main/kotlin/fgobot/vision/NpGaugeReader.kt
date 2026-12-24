package fgobot.vision

object NpGaugeReader {

    /** 取样带上边界，占条形高度的比例分子（分母 10）。见类注释。 */
    private const val YSTART_NUM = 4

    /** 取样带下边界，占条形高度的比例分子（分母 10）。见类注释。 */
    private const val YEND_NUM = 6

    const val FILLED_V_THRESHOLD = 0.14f

    private const val GAP_TOLERANCE_FRACTION = 0.12f

    /**
     * 三条从者宝具充能，槽位对应不在场的从者为 `null`（见类注释「从者可能少于
     * 3 个」一节）。
     */
    fun readAll(frame: Frame): List<Int?> =
        (1..3).map { servant -> if (ServantPresence.isPresent(frame, servant)) read(frame, servant) else null }

    fun read(frame: Frame, servant: Int): Int {
        val bar = frame.crop(Rois.npGauge(servant))
        val yStart = bar.height * YSTART_NUM / 10
        val yEnd = (bar.height * YEND_NUM / 10).coerceAtLeast(yStart + 1)
        val gapTolerance = (bar.width * GAP_TOLERANCE_FRACTION).toInt()

        var lastFilled = -1
        for (x in 0 until bar.width) {
            var bright = 0
            for (y in yStart until yEnd) {
                if (argbToHsv(bar.pixel(x, y)).v >= FILLED_V_THRESHOLD) bright++
            }
            // 该列多数行都亮，才算这一列已填充；单行高光不足以计数
            if (bright * 2 > (yEnd - yStart)) {
                lastFilled = x
            } else if (x - lastFilled > gapTolerance) {
                // 未填充游程超出容差，判定填充区间到此为止，右侧不再继续找
                break
            }
        }
        if (lastFilled < 0) return 0
        return (((lastFilled + 1) * 100) / bar.width).coerceIn(0, 100)
    }
}
