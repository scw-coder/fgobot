package fgobot.script

import fgobot.vision.Apple
import fgobot.vision.MenuButton
import fgobot.vision.MenuScene

/**
 * 一次会话的设置（悬浮窗开跑时填，spec §六）。
 *
 * @param targetRuns 局数 1..99，**含首局**（spec 决定 8）。
 * @param apple 补 AP 吃哪种果实；`null` 即「不吃」。
 * @param refillLimit 补体力**次数**上限 0..99——数确认弹窗上点「决定」的次数，不数果实个数（spec 决定 7）。
 */
data class SessionConfig(val targetRuns: Int, val apple: Apple?, val refillLimit: Int)

/**
 * 会话进行到哪了。[SessionPolicy.decide] 只改 [refills]、[inResult]、[blankTaps]；
 * 进入下一局战斗时由 SessionLoop 把 `runsDone + 1`、`inResult = true`、`blankTaps = 0`。
 *
 * @param runsDone 已打完的局数（含刚打完的这一局），所以会话开始时是 1。
 * @param inResult 是否在结算段：从 BATTLE_END 起到首次点「连续出击」为止（spec §五）。
 * @param blankTaps 本结算段在 UNKNOWN 上空白轻点过几次；翻页的轻点（RESULT / BOND_LEVEL_UP / EXP_GAIN）不算。
 */
data class SessionState(val runsDone: Int = 1, val refills: Int = 0, val inResult: Boolean = true, val blankTaps: Int = 0)

/** [SessionPolicy.decide] 的输出，由 SessionLoop 执行。 */
sealed interface SessionAction {
    /** 点已识别场景上的固定按钮（点位见 `MenuTaps.point`）。 */
    data class Tap(val button: MenuButton) : SessionAction

    /** 结算段的固定空白点位轻点一下（spec 决定 9）。 */
    data object TapBlank : SessionAction

    /** SessionLoop 去补 AP 列表上找这一行（可拖）并点。圣晶石不是 [Apple]，这里表达不出来。 */
    data class EatApple(val apple: Apple) : SessionAction

    /** 交给 SupportScan 在助战列表上找人。 */
    data object FindSupport : SessionAction

    /** 正常收尾（不染红），停在当前画面不点。 */
    data class Finish(val message: String) : SessionAction

    /** 停机，停在当前画面不点。 */
    data class Halt(val message: String) : SessionAction

    /**
     * 不点，等画面变化；非结算段的 UNKNOWN（以及结算段外的 RESULT / BOND_LEVEL_UP / EXP_GAIN，裁定 R53）由 SessionLoop
     * 计满 [SessionPolicy.UNKNOWN_HALT_MS] 停机。
     */
    data object Wait : SessionAction
}

data class MenuExpect(val scenes: Set<MenuScene>, val timeoutMs: Long)

/**
 * 战斗外的决策（spec §五），纯函数：场景 + 会话状态 + 设置 → 下一步动作与新状态。不碰像素、不读时钟。
 *
 * 安全边界：
 * - 只点已识别场景上属于该场景的那一个按钮；AP_RECOVER 上**不出 [SessionAction.Tap]**，只会 [SessionAction.EatApple]
 *   或 [SessionAction.Halt]——圣晶石那一行不可能经这里被点到（spec 决定 10）。
 * - 空白轻点只在结算段（spec 决定 9）：结算段之外连 RESULT / BOND_LEVEL_UP / EXP_GAIN 上也不轻点（裁定 R53），只 [SessionAction.Wait]。
 */
object SessionPolicy {
    /** 结算段在 UNKNOWN 上最多轻点几次（spec 决定 9），满了停机。 */
    const val BLANK_TAP_LIMIT = 3

    /** 非结算段 UNKNOWN 等多久停机（spec §五 / §八）。 */
    const val UNKNOWN_HALT_MS = 20_000L

    private val RECOGNISED: Set<MenuScene> = MenuScene.entries.toSet() - MenuScene.UNKNOWN

    fun decide(scene: MenuScene, s: SessionState, c: SessionConfig): Pair<SessionAction, SessionState> = when (scene) {
        // 裁定 R53：结算段之外只等不点——空白点位落在助战列表上是一条条目的名牌，点下去就是选了人。
        MenuScene.RESULT, MenuScene.BOND_LEVEL_UP, MenuScene.EXP_GAIN -> (if (s.inResult) SessionAction.TapBlank else SessionAction.Wait) to s
        MenuScene.BOND_CE_REWARD ->
            (if (s.inResult) SessionAction.Tap(MenuButton.BOND_CE_NEXT) else SessionAction.Wait) to s
        MenuScene.BOND_CE_DETAIL ->
            (if (s.inResult) SessionAction.Tap(MenuButton.BOND_CE_CLOSE) else SessionAction.Wait) to s
        MenuScene.DROPS -> SessionAction.Tap(MenuButton.DROPS_NEXT) to s
        MenuScene.EVENT_REWARD -> SessionAction.Tap(MenuButton.EVENT_REWARD_NEXT) to s
        MenuScene.FRIEND_REQUEST -> SessionAction.Tap(MenuButton.FRIEND_DECLINE) to s

        // 代币不足会取代连续出击弹窗。即使已点过连续出击，也只统计真正打完的局数。
        MenuScene.ENTRY_TOKEN_INSUFFICIENT ->
            SessionAction.Finish("关卡代币不足，已完成 ${s.runsDone}/${c.targetRuns} 局") to s

        MenuScene.CONTINUE_PROMPT ->
            if (s.runsDone >= c.targetRuns) SessionAction.Finish("已完成 ${s.runsDone} 局") to s
            else SessionAction.Tap(MenuButton.CONTINUE_SORTIE) to s.copy(inResult = false)

        MenuScene.AP_RECOVER -> {
            val refused = refillRefusal(s, c)
            if (refused != null) SessionAction.Halt(refused) to s
            else SessionAction.EatApple(checkNotNull(c.apple)) to s
        }

        // 裁定 R1：只给普通「决定」，黄金版式由 SessionLoop 按 `MenuDetector.isGoldConfirm` 换点位。
        // 同样过一遍预算：这弹窗本该只在 EatApple 之后出现，万一预算已满还是出来了，宁停不吃。
        MenuScene.APPLE_CONFIRM -> {
            val refused = refillRefusal(s, c)
            if (refused != null) SessionAction.Halt(refused) to s
            else SessionAction.Tap(MenuButton.APPLE_CONFIRM_OK) to s.copy(refills = s.refills + 1)
        }

        MenuScene.SUPPORT_LIST -> SessionAction.FindSupport to s
        // 刷新次数由 SupportScan 数（它决定要不要点「列表更新」），这里只负责把弹窗点掉。
        MenuScene.REFRESH_CONFIRM -> SessionAction.Tap(MenuButton.REFRESH_YES) to s

        MenuScene.UNKNOWN -> when {
            !s.inResult -> SessionAction.Wait to s
            s.blankTaps < BLANK_TAP_LIMIT -> SessionAction.TapBlank to s.copy(blankTaps = s.blankTaps + 1)
            else -> SessionAction.Halt("结算阶段未知画面，已轻点 $BLANK_TAP_LIMIT 次") to s
        }
    }

    /** 不该再补体力时给出停机报文，否则 `null`。 */
    private fun refillRefusal(s: SessionState, c: SessionConfig): String? = when {
        c.apple == null -> "行动力不足，未选择果实"
        s.refills >= c.refillLimit -> "行动力不足，补体力次数 ${s.refills}/${c.refillLimit} 已用完"
        else -> null
    }

    fun expectAfter(action: SessionAction, scene: MenuScene): MenuExpect = when (action) {
        is SessionAction.Tap -> when (action.button) {
            MenuButton.BOND_CE_NEXT -> MenuExpect(setOf(MenuScene.BOND_CE_DETAIL), 8_000L)
            // 关闭详情后继续结算。同一局也可能有下一张羁绊礼装。
            MenuButton.BOND_CE_CLOSE -> MenuExpect(
                setOf(
                    MenuScene.RESULT, MenuScene.BOND_LEVEL_UP, MenuScene.EXP_GAIN, MenuScene.DROPS, MenuScene.EVENT_REWARD,
                    MenuScene.FRIEND_REQUEST, MenuScene.BOND_CE_REWARD, MenuScene.CONTINUE_PROMPT,
                    MenuScene.ENTRY_TOKEN_INSUFFICIENT,
                ), 8_000L,
            )
            MenuButton.DROPS_NEXT -> MenuExpect(
                setOf(
                    MenuScene.CONTINUE_PROMPT, MenuScene.EVENT_REWARD, MenuScene.FRIEND_REQUEST,
                    MenuScene.BOND_CE_REWARD, MenuScene.ENTRY_TOKEN_INSUFFICIENT,
                ), 8_000L,
            )
            MenuButton.EVENT_REWARD_NEXT -> MenuExpect(
                setOf(MenuScene.FRIEND_REQUEST, MenuScene.CONTINUE_PROMPT, MenuScene.BOND_CE_REWARD, MenuScene.ENTRY_TOKEN_INSUFFICIENT),
                8_000L,
            )
            MenuButton.FRIEND_DECLINE -> MenuExpect(setOf(MenuScene.CONTINUE_PROMPT, MenuScene.ENTRY_TOKEN_INSUFFICIENT), 8_000L)
            MenuButton.CONTINUE_SORTIE -> MenuExpect(
                setOf(MenuScene.SUPPORT_LIST, MenuScene.AP_RECOVER, MenuScene.ENTRY_TOKEN_INSUFFICIENT), 10_000L,
            )
            MenuButton.APPLE_CONFIRM_OK, MenuButton.APPLE_CONFIRM_OK_GOLD -> MenuExpect(setOf(MenuScene.SUPPORT_LIST), 10_000L)
            MenuButton.REFRESH_YES -> MenuExpect(setOf(MenuScene.SUPPORT_LIST), 8_000L)
            // 策略本身不点「列表更新」（SupportScan 点）；spec 表里没有这一行，超时取弹窗类按钮的 8 s。
            MenuButton.REFRESH -> MenuExpect(setOf(MenuScene.REFRESH_CONFIRM), 8_000L)
        }

        // RESULT / BOND_LEVEL_UP / EXP_GAIN：「离开本场景 / 8 s」。UNKNOWN 上的轻点 spec 表里写「—」，取同一个 8 s。
        SessionAction.TapBlank -> MenuExpect(RECOGNISED - scene, 8_000L)

        is SessionAction.EatApple -> MenuExpect(setOf(MenuScene.APPLE_CONFIRM), 8_000L)

        // 点中助战后等的是战斗内 `Scene.SKILL_PHASE` / 30 s（读条），不是战斗外场景，所以集合为空。
        SessionAction.FindSupport -> MenuExpect(emptySet(), 30_000L)

        // UNKNOWN 上等的是任一认得出的场景；结算段外的 RESULT / BOND_LEVEL_UP / EXP_GAIN 上（裁定 R53）等的是换成别的场景，
        // 否则期待当场满足、SessionLoop 原地反复问策略，永远不到 20 s 停机。
        SessionAction.Wait -> MenuExpect(RECOGNISED - scene, UNKNOWN_HALT_MS)

        is SessionAction.Finish, is SessionAction.Halt ->
            throw IllegalArgumentException("$action 结束会话，之后没有期待")
    }
}
