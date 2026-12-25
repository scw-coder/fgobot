package fgobot.vision

object TurnDigitReader {

    const val MIN_SCORE = 0.63f

    /** 已有模板的数字。补新数字时在这里登记。 */
    private val DIGITS = listOf(1, 2, 3, 4)

    private val templates: Map<Int, Frame> by TemplateIO.cached {
        DIGITS.associateWith { TemplateIO.loadResource("fgobot/templates/digit_$it.tpl") }
    }

    /** @return 读出的回合数；读不到返回 `null`（这是合法结果，不是错误）。 */
    fun read(frame: Frame): Int? {
        var best: Int? = null
        var bestScore = MIN_SCORE
        for ((digit, tpl) in templates) {
            val scaled = if (frame.width == Rois.REFERENCE_WIDTH && frame.height == Rois.REFERENCE_HEIGHT) {
                tpl
            } else {
                tpl.scaledTo(
                    (tpl.width.toLong() * frame.width / Rois.REFERENCE_WIDTH).toInt().coerceAtLeast(1),
                    (tpl.height.toLong() * frame.height / Rois.REFERENCE_HEIGHT).toInt().coerceAtLeast(1),
                )
            }
            // stride 用 matchTemplate 的默认值 3——见类 KDoc「stride：用回项目默认值 3」，
            // 补齐 digit_2/digit_4 模板后裕度已经足够宽，不再需要早期版本的 stride=1。
            val m = matchTemplate(frame, scaled, Rois.SEARCH_TURN_DIGIT)
            if (m.score > bestScore) {
                bestScore = m.score
                best = digit
            }
        }
        return best
    }
}
