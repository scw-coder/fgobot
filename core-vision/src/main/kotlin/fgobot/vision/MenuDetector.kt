package fgobot.vision

class MenuDetector(private val threshold: Float = SceneDetector.MATCH_THRESHOLD) {

    fun detect(frame: Frame): MenuScene {
        if (hit(frame, MenuAnchor.ENTRY_TOKEN_REQUIRED) && hit(frame, MenuAnchor.ENTRY_TOKEN_RETURN)) {
            return MenuScene.ENTRY_TOKEN_INSUFFICIENT
        }
        if (hit(frame, MenuAnchor.APPLE_CONFIRM_TITLE) || hit(frame, MenuAnchor.APPLE_GOLD_ASK)) return MenuScene.APPLE_CONFIRM
        if (hit(frame, MenuAnchor.REFRESH_TITLE)) return MenuScene.REFRESH_CONFIRM
        if (hit(frame, MenuAnchor.CONTINUE_PROMPT)) return MenuScene.CONTINUE_PROMPT
        if (hit(frame, MenuAnchor.BOND_CE_TYPE) && hit(frame, MenuAnchor.BOND_CE_HINT)) return MenuScene.BOND_CE_REWARD
        if (hit(frame, MenuAnchor.BOND_CE_DETAIL_TYPE) && hit(frame, MenuAnchor.BOND_CE_CLOSE)) return MenuScene.BOND_CE_DETAIL
        if (hit(frame, MenuAnchor.FRIEND_REQUEST)) return MenuScene.FRIEND_REQUEST
        if (hit(frame, MenuAnchor.EVENT_REWARD_HINT)) return MenuScene.EVENT_REWARD
        if (hit(frame, MenuAnchor.DROPS_TITLE)) return MenuScene.DROPS
        // 牵绊升级弹窗上方仍可见「战斗结果」。先识别独立弹层，避免沿用底页的补点计时。
        if (hit(frame, MenuAnchor.BOND_LEVEL_MESSAGE) && hit(frame, MenuAnchor.BOND_LEVEL_BANNER)) {
            return MenuScene.BOND_LEVEL_UP
        }
        if (hit(frame, MenuAnchor.EXP_TITLE)) return MenuScene.EXP_GAIN
        if (hit(frame, MenuAnchor.BATTLE_RESULT) || hit(frame, MenuAnchor.BOND_TITLE)) return MenuScene.RESULT
        if (hit(frame, MenuAnchor.AP_RECOVER_TITLE)) return MenuScene.AP_RECOVER
        if (hit(frame, MenuAnchor.SUPPORT_TITLE)) return MenuScene.SUPPORT_LIST
        return MenuScene.UNKNOWN
    }

    /**
     * 吃果实的确认弹窗是不是黄金那一版（没有标题、没有滑条，「决定」在 [Rois.TAP_APPLE_CONFIRM_OK_GOLD]）。
     * 只在 [detect] 已判 APPLE_CONFIRM 的帧上有意义；判据是「是否执行?」锚点，别的整帧上全部 < 0.70（`MenuDetectorTest.黄金确认判出版式`）。
     */
    fun isGoldConfirm(frame: Frame): Boolean = hit(frame, MenuAnchor.APPLE_GOLD_ASK)

    /** 锚点在它搜索窗里的最高 NCC。测试打分数表用。 */
    internal fun score(frame: Frame, anchor: MenuAnchor): Float =
        matchTemplate(frame, anchor.template.forFrame(frame), anchor.search).score

    private fun hit(frame: Frame, anchor: MenuAnchor): Boolean = score(frame, anchor) >= threshold
}

/** [MenuDetector] 的锚点：模板资源与搜索窗。前三个沿用战斗内 [SceneDetector] 的模板与窗口。 */
internal enum class MenuAnchor(resource: String, val search: Roi) {
    BATTLE_RESULT("anchor_battle_result.tpl", Rois.SEARCH_BATTLE_RESULT),
    BOND_TITLE("anchor_bond_title.tpl", Rois.SEARCH_BOND_TITLE),
    CONTINUE_PROMPT("anchor_continue_prompt.tpl", Rois.SEARCH_CONTINUE_PROMPT),
    ENTRY_TOKEN_REQUIRED("anchor_entry_token_required.tpl", Rois.menuSearch(Rois.ENTRY_TOKEN_REQUIRED_TEMPLATE)),
    ENTRY_TOKEN_RETURN("anchor_entry_token_return.tpl", Rois.menuSearch(Rois.ENTRY_TOKEN_RETURN_TEMPLATE)),
    BOND_CE_TYPE("anchor_bond_ce_type.tpl", Rois.menuSearch(Rois.BOND_CE_TYPE_TEMPLATE)),
    BOND_CE_HINT("anchor_bond_ce_hint.tpl", Rois.menuSearch(Rois.BOND_CE_HINT_TEMPLATE)),
    BOND_CE_DETAIL_TYPE("anchor_bond_ce_detail_type.tpl", Rois.menuSearch(Rois.BOND_CE_DETAIL_TYPE_TEMPLATE)),
    BOND_CE_CLOSE("anchor_bond_ce_close.tpl", Rois.menuSearch(Rois.BOND_CE_CLOSE_TEMPLATE)),
    BOND_LEVEL_MESSAGE("anchor_bond_level_message.tpl", Rois.menuSearch(Rois.BOND_LEVEL_MESSAGE_TEMPLATE)),
    BOND_LEVEL_BANNER("anchor_bond_level_banner.tpl", Rois.menuSearch(Rois.BOND_LEVEL_BANNER_TEMPLATE)),
    EXP_TITLE("anchor_exp_title.tpl", Rois.menuSearch(Rois.EXP_TITLE_TEMPLATE)),
    DROPS_TITLE("anchor_drops_title.tpl", Rois.menuSearch(Rois.DROPS_TITLE_TEMPLATE)),
    EVENT_REWARD_HINT("anchor_event_reward_hint.tpl", Rois.menuSearch(Rois.EVENT_REWARD_HINT_TEMPLATE)),
    FRIEND_REQUEST("anchor_friend_request.tpl", Rois.menuSearch(Rois.FRIEND_REQUEST_TEMPLATE)),
    AP_RECOVER_TITLE("anchor_ap_recover_title.tpl", Rois.menuSearch(Rois.AP_RECOVER_TITLE_TEMPLATE)),
    APPLE_CONFIRM_TITLE("anchor_apple_confirm_title.tpl", Rois.menuSearch(Rois.APPLE_CONFIRM_TITLE_TEMPLATE)),
    APPLE_GOLD_ASK("anchor_apple_gold_ask.tpl", Rois.menuSearch(Rois.APPLE_GOLD_ASK_TEMPLATE)),
    SUPPORT_TITLE("anchor_support_title.tpl", Rois.menuSearch(Rois.SUPPORT_TITLE_TEMPLATE)),
    REFRESH_TITLE("anchor_refresh_title.tpl", Rois.menuSearch(Rois.REFRESH_TITLE_TEMPLATE)),
    ;

    val template = ScaledTemplate("fgobot/templates/$resource")
}

/**
 * 战斗外的点击点（归一化 0..1）。像素值全在 `Rois`「战斗外」一节。
 */
object MenuTaps {

    const val APPLE_MIN_SCORE = SceneDetector.MATCH_THRESHOLD

    const val APPLE_ROW_MIN_VALUE = 0.47f

    private val appleTemplates: Map<Apple, Frame> by TemplateIO.cached {
        Apple.entries.associateWith { TemplateIO.loadResource("fgobot/templates/apple_${it.name.lowercase()}.tpl") }
    }

    fun point(b: MenuButton): Pair<Float, Float> = norm(
        when (b) {
            MenuButton.BOND_CE_NEXT -> Rois.TAP_BOND_CE_NEXT
            MenuButton.BOND_CE_CLOSE -> Rois.TAP_BOND_CE_CLOSE
            MenuButton.DROPS_NEXT -> Rois.TAP_DROPS_NEXT
            MenuButton.EVENT_REWARD_NEXT -> Rois.TAP_EVENT_REWARD_NEXT
            MenuButton.FRIEND_DECLINE -> Rois.TAP_FRIEND_DECLINE
            MenuButton.CONTINUE_SORTIE -> Rois.TAP_CONTINUE_SORTIE
            MenuButton.APPLE_CONFIRM_OK -> Rois.TAP_APPLE_CONFIRM_OK
            MenuButton.APPLE_CONFIRM_OK_GOLD -> Rois.TAP_APPLE_CONFIRM_OK_GOLD
            MenuButton.REFRESH -> Rois.TAP_REFRESH
            MenuButton.REFRESH_YES -> Rois.TAP_REFRESH_YES
        },
    )

    /** 牵绊页、经验页翻页用的空白点（「请点击游戏界面」那一行）。战利品页**不能**用它（格子会弹详情）。 */
    val RESULT_BLANK: Pair<Float, Float> = norm(Rois.TAP_RESULT_BLANK)

    /**
     * 补 AP 列表往上拖：nx1, ny1, nx2, ny2（x 1188，y 720 → 320，起点在白银行上）。
     * **只能当拖动发，绝不能拿它的任一端点当一次点击**：终点 y 320 在没拖过的列表上正压着圣晶石那一行（[Rois.AP_DRAG_TO_Y]）。
     */
    val AP_DRAG: List<Float> = listOf(
        Rois.AP_DRAG_X.toFloat() / Rois.REFERENCE_WIDTH,
        Rois.AP_DRAG_FROM_Y.toFloat() / Rois.REFERENCE_HEIGHT,
        Rois.AP_DRAG_X.toFloat() / Rois.REFERENCE_WIDTH,
        Rois.AP_DRAG_TO_Y.toFloat() / Rois.REFERENCE_HEIGHT,
    )

    /**
     * 补 AP 列表里 [apple] 那一行的点击点：它名字（前两个字）的中心。
     *
     * 名字模板在列表名字列（[Rois.APPLE_NAME_SEARCH]，即列表视口）里找最高分；低于 [APPLE_MIN_SCORE]（没露出、露一半）→ null；
     * 命中但那块明度低于 [APPLE_ROW_MIN_VALUE]（置灰，持有 0）→ null。圣晶石那一行没有模板，永远不会返回它。
     * 只认参考分辨率（2376x1080）的帧，别的尺寸 → null：列表行怎么排没有样本，读不准只能变成没找到。
     * 不判场景——调用方先确认是 AP_RECOVER。
     */
    fun appleRow(frame: Frame, apple: Apple): Pair<Float, Float>? {
        if (frame.width != Rois.REFERENCE_WIDTH || frame.height != Rois.REFERENCE_HEIGHT) return null
        val t = appleTemplates.getValue(apple)
        val m = matchTemplate(frame, t, Rois.APPLE_NAME_SEARCH)
        if (m.score < APPLE_MIN_SCORE) return null
        val window = frame.crop(PixelRect(m.x, m.y, t.width, t.height))
        if (window.meanValue(Roi(0f, 0f, 1f, 1f)) < APPLE_ROW_MIN_VALUE) return null
        return (m.x + t.width / 2f) / Rois.REFERENCE_WIDTH to (m.y + t.height / 2f) / Rois.REFERENCE_HEIGHT
    }

    private fun norm(p: Pair<Int, Int>): Pair<Float, Float> =
        p.first.toFloat() / Rois.REFERENCE_WIDTH to p.second.toFloat() / Rois.REFERENCE_HEIGHT
}
