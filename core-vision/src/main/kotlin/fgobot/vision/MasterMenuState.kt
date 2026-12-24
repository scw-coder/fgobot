package fgobot.vision

object MasterMenuState {

    /** 见类注释「判据」一节。与 [SceneDetector.MATCH_THRESHOLD] 同为 spec §7 的策略下限。 */
    const val MATCH_THRESHOLD = 0.70f

    private val template = ScaledTemplate("fgobot/templates/anchor_master_menu.tpl")

    fun isExpanded(frame: Frame): Boolean =
        matchTemplate(frame, template.forFrame(frame), Rois.SEARCH_MASTER_MENU).score >= MATCH_THRESHOLD
}
