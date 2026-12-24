package fgobot.vision

object SkillReader {

    const val BRIGHT_V_THRESHOLD = 0.60f

    /**
     * 判定图标为可用的「亮像素」占比下限。见类注释「第三版」一节。
     */
    const val BRIGHT_RATIO_THRESHOLD = 0.21f

    /** 九个从者技能，顺序为 (1,1) (1,2) (1,3) (2,1) … (3,3)。 */
    fun readAll(frame: Frame): List<SkillState> = buildList {
        for (servant in 1..3) {
            val present = ServantPresence.isPresent(frame, servant)
            for (slot in 1..3) {
                val available = if (present) isAvailable(frame, Rois.servantSkill(servant, slot)) else null
                add(SkillState(servant, slot, available))
            }
        }
    }

    /**
     * 三个御主技能，`servant` 恒为 0。
     *
     * 仅在御主技能二级菜单已展开时有意义——未展开时这三个 ROI 是战场背景，
     * 读出的结果无意义。调用方需自行保证前置条件。御主技能是账号级能力，不受
     * 「从者是否在场」概念约束，不做 [ServantPresence] 检查。
     */
    fun readMasterSkills(frame: Frame): List<SkillState> =
        (1..3).map { slot -> SkillState(0, slot, isAvailable(frame, Rois.masterSkill(slot))) }

    /**
     * ROI 内明度大于 [BRIGHT_V_THRESHOLD] 的像素占比是否超过
     * [BRIGHT_RATIO_THRESHOLD]。逐像素整数运算，不涉及三角函数，代价与
     * [Frame.meanValue] 同一量级。
     */
    private fun isAvailable(frame: Frame, roi: Roi): Boolean {
        val sub = frame.crop(roi)
        var bright = 0
        for (p in sub.pixels) {
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val v = maxOf(r, g, b) / 255f
            if (v > BRIGHT_V_THRESHOLD) bright++
        }
        val ratio = bright.toFloat() / sub.pixels.size
        return ratio > BRIGHT_RATIO_THRESHOLD
    }
}
