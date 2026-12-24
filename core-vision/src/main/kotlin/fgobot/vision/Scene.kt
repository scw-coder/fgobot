package fgobot.vision

enum class Scene {
    /** 可释放技能、可点「攻击」。 */
    SKILL_PHASE,

    /** 技能需要选目标，中央弹出从者选择框。 */
    TARGET_SELECT,

    /**
     * 换人面板（御主技能「换人」打开的那一屏）：六张卡一排、下方「进行更替」。
     * 子项目 C 的三次点击（换下卡 / 换上卡 / 进行更替）都要在它上面完成，
     * 所以它必须是一个独立场景而不是旁路探针——`Engine.requiredScene` 要拿它守卫。
     */
    ORDER_CHANGE,

    /**
     * 技能界面点从者头像弹出的状态窗，已加载完（看得到「宝具详细」）。
     * 子项目 E 取参考图要在它上面截图、点 ×。
     */
    SERVANT_DETAIL,

    /** 选卡界面，底部 5 张命令卡（可能另有 0~3 张宝具卡）。 */
    CARD_SELECT,

    /** 波次之间的「战斗 N/M」转场。注意：不是战斗结束。 */
    WAVE_TRANSITION,

    /** 整场战斗结束，结算界面。 */
    BATTLE_END,

    /** 动画播放中，不可操作，等待即可。 */
    ANIMATING,

    /** 无法识别，或被未知弹窗阻断。绝不可在此状态下点击。 */
    UNKNOWN,
}
