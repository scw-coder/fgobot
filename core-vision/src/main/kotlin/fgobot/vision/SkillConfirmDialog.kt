package fgobot.vision

object SkillConfirmDialog {

    /**
     * 「决定/取消」明度比值低于此值即判为置灰。
     *
     * 取值：enabled 比值 1.0003 与 disabled 比值 0.5331 的中点 0.7667，圆整为
     * 0.77——enabled 侧留裕度 0.2303（1.0003−0.77），disabled 侧留裕度 0.2369
     * （0.77−0.5331），两侧都不算局促。
     */
    const val DISABLED_RATIO_MAX = 0.77f

    const val CANCEL_V_MIN = 0.80f

    /** 见 [CANCEL_V_MIN] 关于上界未被样本验证过的说明。 */
    const val CANCEL_V_MAX = 0.90f

    const val CANCEL_S_MAX = 0.10f

    fun isPresent(frame: Frame): Boolean =
        frame.meanValue(Rois.CONFIRM_CANCEL) in CANCEL_V_MIN..CANCEL_V_MAX &&
            frame.meanSaturation(Rois.CONFIRM_CANCEL) <= CANCEL_S_MAX

    /** 「决定」按钮是否置灰。调用方须先确认 [isPresent]。 */
    fun isOkDisabled(frame: Frame): Boolean {
        val cancel = frame.meanValue(Rois.CONFIRM_CANCEL)
        if (cancel <= 0f) return false
        return frame.meanValue(Rois.CONFIRM_OK) / cancel < DISABLED_RATIO_MAX
    }
}
