package fgobot.vision

import fgobot.vision.ocr.RecResult

/**
 * 助战条目的从者等级与宝具等级（子项目 A Task 14，spec 决定 12 第 6 步）：本类只管**裁行**与**解析识别结果**，
 * 识别本身由调用方做（App 里是 `RapidOcr`，单测里是桌面版 onnxruntime 跑同一个模型）。坐标在 `Rois`「助战列表」一节。
 *
 * - **等级**：头像右上方「等级100/100」（当前 / 上限）。这一行的位置随条目有无留言差约 20 px，两个候选行
 *   [Rois.SUPPORT_LEVEL_ROW_DY] 都识别，[pickLevel] 取合格读数里置信度高的（裁定 R60，不按图标位置判是哪一行）。
 * - **宝具**：宝具行 [Rois.supportNpRow] 识别一次，取行末「等级N」。
 *
 * 读不准一律给 null（未知），不猜：调用方对设了下限的那一项把未知当成不命中（决定 12 第 7 步）。
 *
 * 只认参考分辨率（2376x1080）的帧；行要**整个**落在视口 [[Rois.SUPPORT_VIEWPORT_TOP], [Rois.SUPPORT_VIEWPORT_BOTTOM]) 里
 * 才裁——露出半截的行识别出来可能是半截数字。
 */
object SupportLevelReader {

    private val LEVEL = Regex("""(?<!\d)(\d{2,3})/(\d{2,3})(?!\d)""")

    /** 行末「等级N」，N 1..5，后面只许跟非数字（满宝时的橙色▲常被读成「A」「^」）。 */
    private val NP = Regex("""等级([1-5])\D*$""")

    /** 等级上限的最大值（圣杯转临到 120）。 */
    private const val MAX_LEVEL = 120

    /** 「等级100/100」→ 100（当前等级）。须 1 ≤ 当前 ≤ 上限 ≤ 120，否则 null。 */
    fun parseLevel(text: String): Int? {
        val m = LEVEL.find(text) ?: return null
        val current = m.groupValues[1].toInt()
        val max = m.groupValues[2].toInt()
        return if (current in 1..max && max <= MAX_LEVEL) current else null
    }

    /** 宝具行识别结果 → 宝具等级 1..5；行末不是「等级N」（后面只许非数字）→ null。 */
    fun parseNp(text: String): Int? = NP.find(text)?.groupValues?.get(1)?.toInt()

    /** 各候选行的识别结果里，[parseLevel] 合格的取 score 最高者；都不合格（或没有行）→ null。 */
    fun pickLevel(reads: List<RecResult>): Int? =
        reads.mapNotNull { r -> parseLevel(r.text)?.let { it to r.score } }.maxByOrNull { it.second }?.first

    /** 条目 [e] 完整落在视口里的等级候选行（[Rois.SUPPORT_LEVEL_ROW_DY] 的顺序）；非参考分辨率 → 空。 */
    fun levelRows(frame: Frame, e: SupportEntry): List<Frame> =
        if (SupportList.isReference(frame)) levelRows(frame, left = 0, top = 0, labelY = e.labelY) else emptyList()

    /** 条目 [e] 的宝具行；不完整在视口里、或非参考分辨率 → null。 */
    fun npRow(frame: Frame, e: SupportEntry): Frame? =
        if (SupportList.isReference(frame)) npRow(frame, left = 0, top = 0, labelY = e.labelY, grand = e.grandLayout) else null

    /**
     * [levelRows] 的本体。[image] 是屏幕上以 ([left], [top]) 为左上角的一块（整帧就是 0, 0；测试拿 Task 14 的裁图读，
     * 同 `ClassIconReader.scores`）。视口按屏幕坐标判。
     */
    internal fun levelRows(image: Frame, left: Int, top: Int, labelY: Int): List<Frame> =
        Rois.SUPPORT_LEVEL_ROW_DY.map { Rois.supportLevelRow(labelY, it) }.filter(::inViewport).map { image.crop(it.shift(left, top)) }

    /** [npRow] 的本体，[image] / [left] / [top] 同 [levelRows]；[grand] = 冠位从者条目（宝具行横向位置不同，[Rois.supportNpRow]）。 */
    internal fun npRow(image: Frame, left: Int, top: Int, labelY: Int, grand: Boolean = false): Frame? =
        Rois.supportNpRow(labelY, grand).takeIf(::inViewport)?.let { image.crop(it.shift(left, top)) }

    private fun inViewport(r: PixelRect): Boolean =
        r.top >= Rois.SUPPORT_VIEWPORT_TOP && r.top + r.height <= Rois.SUPPORT_VIEWPORT_BOTTOM

    private fun PixelRect.shift(left: Int, top: Int) = copy(left = this.left - left, top = this.top - top)
}
