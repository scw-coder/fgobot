package fgobot.vision

/** 从者强化专用，和战斗、连战分开识别。 */
enum class LevelUpScene(val label: String) {
    EMPTY("等待推荐素材"),
    RECOMMEND("推荐素材选择"),
    FILLED("已选素材"),
    CONFIRM("强化确认"),
    ANIMATION("强化动画"),
    RESULT("强化结果"),
    LIMIT_RESULT("已到达等级上限"),
    OVERFLOW("经验溢出，已达等级上限"),
    CAPPED("已达等级上限"),
    NO_MATERIALS("没有符合条件的经验卡"),
    ASCENSION("灵基再临"),
    ASCENDABLE("已达当前上限，可前往灵基再临"),
    ASCENSION_BLOCKED("灵基再临材料或量子不足"),
    ASCENSION_CONFIRM("灵基再临确认"),
    DUPLICATE("存在其他已强化的相同从者"),
    ASCENSION_RESULT("灵基再临结果"),
    ASCENSION_DIALOGUE("灵基再临对话"),
    BACK_TO_LEVEL("可返回从者强化"),
    UNKNOWN("未识别"),
}

enum class LevelUpButton(point: Pair<Int, Int>) {
    RECOMMEND(Rois.TAP_LEVEL_RECOMMEND),
    EXECUTE(Rois.TAP_LEVEL_EXECUTE),
    ENHANCE(Rois.TAP_LEVEL_ENHANCE),
    CONFIRM(Rois.TAP_LEVEL_CONFIRM),
    OPEN_ASCENSION(Rois.TAP_LEVEL_ASCENSION),
    CLOSE_OVERFLOW(Rois.TAP_LEVEL_OVERFLOW),
    BACK_TO_LEVEL(Rois.TAP_BACK_TO_LEVEL),
    SKIP(Rois.TAP_LEVEL_SKIP);

    val nx = point.first.toFloat() / Rois.REFERENCE_WIDTH
    val ny = point.second.toFloat() / Rois.REFERENCE_HEIGHT
}
