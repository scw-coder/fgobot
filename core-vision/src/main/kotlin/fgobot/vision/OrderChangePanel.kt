package fgobot.vision

object OrderChangePanel {

    /** 与 [SceneDetector.MATCH_THRESHOLD] 同为总 spec §7 的策略下限。 */
    const val MATCH_THRESHOLD = 0.70f

    /** 「进行更替」平均 V ÷ 标题区平均 V 不低于此值即判为已亮。取值见类注释。 */
    const val ENABLED_RATIO_MIN = 1.65f

    private val marker = ScaledTemplate("fgobot/templates/order_pick_marker.tpl")

    /** 第 [card] 张卡（1..3 先发、4..6 候补）上方是否出现「选取」标记。 */
    fun isCardSelected(frame: Frame, card: Int): Boolean =
        matchTemplate(frame, marker.forFrame(frame), Rois.searchOrderPickMarker(card)).score >= MATCH_THRESHOLD

    /** 「进行更替」是否已由灰变亮。 */
    fun isConfirmEnabled(frame: Frame): Boolean {
        val title = frame.meanValue(Rois.ANCHOR_ORDER_TITLE)
        if (title <= 0f) return false
        return frame.meanValue(Rois.ORDER_CONFIRM_BUTTON) / title >= ENABLED_RATIO_MIN
    }
}
