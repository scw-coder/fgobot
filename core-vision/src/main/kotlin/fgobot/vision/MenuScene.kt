package fgobot.vision

enum class MenuScene {
    /** 战斗结果 · 与从者的牵绊（点下方空白翻页）。 */
    RESULT,

    /** 牵绊等级提升弹窗，点击下方空白继续结算。 */
    BOND_LEVEL_UP,

    /** 战斗结果 · 获得经验值（点下方空白翻页）。 */
    EXP_GAIN,

    /** 首次达到 10 羁绊时的礼装获得页，点击任意位置都会打开详情。 */
    BOND_CE_REWARD,

    /** 概念礼装详情页，点左上角「关闭」返回结算。 */
    BOND_CE_DETAIL,

    /** 获得的战利品（只点「下一步」，格子点了会弹详情）。 */
    DROPS,

    /** 活动点数报酬（点「下一步」）。 */
    EVENT_REWARD,

    /** 好友申请页（整页；点「结束」）。 */
    FRIEND_REQUEST,

    /** 「是否连续进行同一关卡?」弹窗。 */
    CONTINUE_PROMPT,

    /** 挑战所需代币不足，无法再战。保留弹窗并结束会话。 */
    ENTRY_TOKEN_INSUFFICIENT,

    /** 行动力回复（补 AP 果实列表）。 */
    AP_RECOVER,

    /** 吃果实的确认弹窗（两种版式，见 `MenuDetector.isGoldConfirm`）。 */
    APPLE_CONFIRM,

    /** 助战选择列表。 */
    SUPPORT_LIST,

    /** 「列表更新」确认弹窗（叠在助战列表上）。 */
    REFRESH_CONFIRM,

    /** 以上都不是：过场、战斗画面、没见过的界面。调用方等着，不点。 */
    UNKNOWN,
}

/** 战斗外要点的按钮。点位全在 `Rois`「战斗外」一节，`MenuTaps.point` 换成归一化坐标。 */
enum class MenuButton {
    BOND_CE_NEXT,
    BOND_CE_CLOSE,
    DROPS_NEXT,
    EVENT_REWARD_NEXT,
    FRIEND_DECLINE,
    CONTINUE_SORTIE,
    APPLE_CONFIRM_OK,
    APPLE_CONFIRM_OK_GOLD,
    REFRESH,
    REFRESH_YES,
}

/** 补 AP 的四种果实。圣晶石不在这里——它永远不该被点。 */
enum class Apple { GOLD, SILVER, BRONZE, COPPER }
