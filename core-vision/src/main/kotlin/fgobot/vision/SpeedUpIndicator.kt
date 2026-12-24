package fgobot.vision

object SpeedUpIndicator {

    private val template = ScaledTemplate("fgobot/templates/speedup_indicator.tpl")

    /** 这一帧左上角有没有「▶▶▶」。 */
    fun isVisible(frame: Frame): Boolean = score(frame) >= SceneDetector.MATCH_THRESHOLD

    /** [Rois.SEARCH_SPEEDUP_INDICATOR] 内的最高 NCC。只为测试钉裕度而开放到模块内。 */
    internal fun score(frame: Frame): Float =
        matchTemplate(frame, template.forFrame(frame), Rois.SEARCH_SPEEDUP_INDICATOR).score
}
