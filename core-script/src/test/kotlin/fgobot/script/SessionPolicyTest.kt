package fgobot.script

import fgobot.script.SessionAction.EatApple
import fgobot.script.SessionAction.FindSupport
import fgobot.script.SessionAction.Finish
import fgobot.script.SessionAction.Halt
import fgobot.script.SessionAction.Tap
import fgobot.script.SessionAction.TapBlank
import fgobot.script.SessionAction.Wait
import fgobot.vision.Apple
import fgobot.vision.MenuButton
import fgobot.vision.MenuScene
import fgobot.vision.MenuScene.BOND_LEVEL_UP
import fgobot.vision.MenuScene.BOND_CE_REWARD
import fgobot.vision.MenuScene.BOND_CE_DETAIL
import fgobot.vision.MenuScene.APPLE_CONFIRM
import fgobot.vision.MenuScene.AP_RECOVER
import fgobot.vision.MenuScene.CONTINUE_PROMPT
import fgobot.vision.MenuScene.DROPS
import fgobot.vision.MenuScene.ENTRY_TOKEN_INSUFFICIENT
import fgobot.vision.MenuScene.EVENT_REWARD
import fgobot.vision.MenuScene.EXP_GAIN
import fgobot.vision.MenuScene.FRIEND_REQUEST
import fgobot.vision.MenuScene.REFRESH_CONFIRM
import fgobot.vision.MenuScene.RESULT
import fgobot.vision.MenuScene.SUPPORT_LIST
import fgobot.vision.MenuScene.UNKNOWN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionPolicyTest {

    /** 按场景序列连续喂 [SessionPolicy.decide]，状态逐步传下去；返回动作序列与最后的状态。 */
    private fun play(
        scenes: List<MenuScene>,
        c: SessionConfig,
        s0: SessionState = SessionState(),
    ): Pair<List<SessionAction>, SessionState> {
        var s = s0
        val actions = scenes.map { scene ->
            val (a, next) = SessionPolicy.decide(scene, s, c)
            s = next
            a
        }
        return actions to s
    }

    private val threeRunsCopper = SessionConfig(targetRuns = 3, apple = Apple.COPPER, refillLimit = 2)

    @Test
    fun `正常一局`() {
        val (actions, s) = play(
            listOf(RESULT, EXP_GAIN, DROPS, CONTINUE_PROMPT, SUPPORT_LIST),
            threeRunsCopper,
        )
        assertEquals(
            listOf(TapBlank, TapBlank, Tap(MenuButton.DROPS_NEXT), Tap(MenuButton.CONTINUE_SORTIE), FindSupport),
            actions,
        )
        // 出了结算段；只有 UNKNOWN 才数轻点，翻页的两下不算；没吃果实
        assertEquals(SessionState(runsDone = 1, refills = 0, inResult = false, blankTaps = 0), s)
    }

    @Test
    fun `AP 不足吃一次`() {
        val (actions, s) = play(
            listOf(RESULT, EXP_GAIN, DROPS, CONTINUE_PROMPT, AP_RECOVER, APPLE_CONFIRM, SUPPORT_LIST),
            threeRunsCopper,
        )
        assertEquals(
            listOf(
                TapBlank, TapBlank, Tap(MenuButton.DROPS_NEXT), Tap(MenuButton.CONTINUE_SORTIE),
                EatApple(Apple.COPPER), Tap(MenuButton.APPLE_CONFIRM_OK), FindSupport,
            ),
            actions,
        )
        // 次数在确认弹窗上点「决定」时才 +1，选果实那一下不算
        assertEquals(1, s.refills)
    }

    /** 裁定 R1：策略只给普通「决定」，黄金版式的点位由 SessionLoop 按 isGoldConfirm 换。 */
    @Test
    fun `果实确认一律给普通决定`() {
        for (apple in Apple.entries) {
            val (a, _) = SessionPolicy.decide(
                APPLE_CONFIRM, SessionState(inResult = false), SessionConfig(2, apple, 5),
            )
            assertEquals(Tap(MenuButton.APPLE_CONFIRM_OK), a)
        }
    }

    @Test
    fun `未选果实停在补 AP 界面`() {
        val (a, s) = SessionPolicy.decide(
            AP_RECOVER, SessionState(inResult = false), SessionConfig(targetRuns = 3, apple = null, refillLimit = 5),
        )
        assertEquals(Halt("行动力不足，未选择果实"), a)
        assertEquals(SessionState(inResult = false), s)
    }

    @Test
    fun `补体力次数用完停机`() {
        val c = SessionConfig(targetRuns = 5, apple = Apple.SILVER, refillLimit = 2)
        val (a, s) = SessionPolicy.decide(AP_RECOVER, SessionState(runsDone = 3, refills = 2, inResult = false), c)
        assertEquals(Halt("行动力不足，补体力次数 2/2 已用完"), a)
        assertEquals(2, s.refills)

        // 上限 0（默认值）选了果实也一个不吃
        val (a0, _) = SessionPolicy.decide(
            AP_RECOVER, SessionState(inResult = false), SessionConfig(5, Apple.GOLD, refillLimit = 0),
        )
        assertEquals(Halt("行动力不足，补体力次数 0/0 已用完"), a0)

        // 差一次没用完时照吃
        val (a1, _) = SessionPolicy.decide(AP_RECOVER, SessionState(refills = 1, inResult = false), c)
        assertEquals(EatApple(Apple.SILVER), a1)
    }

    /**
     * 确认弹窗本该只在 EatApple 之后出现；万一预算已满时它还是出来了（误触、状态不同步），
     * 也不点「决定」——吃果实是真金白银，宁可停。
     */
    @Test
    fun `确认弹窗上预算已用完也不点`() {
        val (a, s) = SessionPolicy.decide(
            APPLE_CONFIRM, SessionState(refills = 2, inResult = false), SessionConfig(5, Apple.COPPER, 2),
        )
        assertEquals(Halt("行动力不足，补体力次数 2/2 已用完"), a)
        assertEquals(2, s.refills)

        val (b, _) = SessionPolicy.decide(
            APPLE_CONFIRM, SessionState(inResult = false), SessionConfig(5, apple = null, refillLimit = 9),
        )
        assertEquals(Halt("行动力不足，未选择果实"), b)
    }

    @Test
    fun `代币不足时按实际完成局数正常收尾且不消耗果实或空白轻点`() {
        for (inResult in listOf(true, false)) for (target in listOf(7, 8)) {
            val state = SessionState(runsDone = 7, refills = 1, inResult = inResult, blankTaps = 2)
            val config = SessionConfig(target, Apple.COPPER, 6)
            assertEquals(
                Finish("关卡代币不足，已完成 7/$target 局") to state,
                SessionPolicy.decide(ENTRY_TOKEN_INSUFFICIENT, state, config),
            )
        }
    }

    @Test
    fun `达到局数收尾不点`() {
        val (actions, _) = play(
            listOf(RESULT, EXP_GAIN, DROPS, CONTINUE_PROMPT),
            threeRunsCopper,
            SessionState(runsDone = 3),
        )
        assertEquals(Finish("已完成 3 局"), actions.last())
        assertTrue(actions.none { it == Tap(MenuButton.CONTINUE_SORTIE) })
    }

    @Test
    fun `局数含首局`() {
        val (a, _) = SessionPolicy.decide(CONTINUE_PROMPT, SessionState(), SessionConfig(1, Apple.GOLD, 3))
        assertEquals(Finish("已完成 1 局"), a)

        // targetRuns = 2：首局打完还差一局，点连续出击
        val (b, _) = SessionPolicy.decide(CONTINUE_PROMPT, SessionState(), SessionConfig(2, Apple.GOLD, 3))
        assertEquals(Tap(MenuButton.CONTINUE_SORTIE), b)
    }

    @Test
    fun `结算段轻点上限`() {
        val (actions, s) = play(List(5) { UNKNOWN }, threeRunsCopper)
        assertEquals(
            listOf(
                TapBlank, TapBlank, TapBlank,
                Halt("结算阶段未知画面，已轻点 3 次"), Halt("结算阶段未知画面，已轻点 3 次"),
            ),
            actions,
        )
        assertEquals(SessionPolicy.BLANK_TAP_LIMIT, s.blankTaps)
    }

    /** 额度是整个结算段共用的：中间穿插了认得出的页面也不清零（清零只在进下一局战斗时由 SessionLoop 做）。 */
    @Test
    fun `结算段轻点额度跨页面共用`() {
        val (actions, _) = play(listOf(UNKNOWN, RESULT, UNKNOWN, EXP_GAIN, UNKNOWN, DROPS, UNKNOWN), threeRunsCopper)
        assertEquals(
            listOf(
                TapBlank, TapBlank, TapBlank, TapBlank, TapBlank,
                Tap(MenuButton.DROPS_NEXT), Halt("结算阶段未知画面，已轻点 3 次"),
            ),
            actions,
        )
    }

    @Test
    fun `非结算段未知不轻点`() {
        for (taps in 0..4) {
            val s0 = SessionState(runsDone = 2, refills = 1, inResult = false, blankTaps = taps)
            val (a, s) = SessionPolicy.decide(UNKNOWN, s0, threeRunsCopper)
            assertEquals(Wait, a)
            assertEquals(s0, s)
        }
        // 点了连续出击就出了结算段，之后的未知画面只等不点
        val (actions, _) = play(listOf(DROPS, CONTINUE_PROMPT, UNKNOWN, UNKNOWN), threeRunsCopper)
        assertEquals(listOf(Wait, Wait), actions.drop(2))
    }

    @Test
    fun `活动报酬与好友申请被过掉`() {
        val (actions, _) = play(
            listOf(RESULT, EXP_GAIN, DROPS, EVENT_REWARD, FRIEND_REQUEST, CONTINUE_PROMPT),
            threeRunsCopper,
        )
        assertEquals(
            listOf(
                TapBlank, TapBlank, Tap(MenuButton.DROPS_NEXT),
                Tap(MenuButton.EVENT_REWARD_NEXT), Tap(MenuButton.FRIEND_DECLINE), Tap(MenuButton.CONTINUE_SORTIE),
            ),
            actions,
        )
    }

    @Test
    fun `列表更新弹窗点是`() {
        val (a, _) = SessionPolicy.decide(REFRESH_CONFIRM, SessionState(inResult = false), threeRunsCopper)
        assertEquals(Tap(MenuButton.REFRESH_YES), a)
    }

    /** 裁定 R53：结算段之外判成 RESULT / EXP_GAIN（误判、或画面真的回到了结算页）只等不点，状态不变。 */
    @Test
    fun `结算段之外的结算页只等不点`() {
        for (scene in listOf(RESULT, BOND_LEVEL_UP, EXP_GAIN)) for (taps in 0..4) {
            val s0 = SessionState(runsDone = 2, refills = 1, inResult = false, blankTaps = taps)
            assertEquals("$scene", Wait to s0, SessionPolicy.decide(scene, s0, threeRunsCopper))
            // 结算段里照旧翻页，且不计进 UNKNOWN 的轻点额度
            val s1 = s0.copy(inResult = true)
            assertEquals("$scene", TapBlank to s1, SessionPolicy.decide(scene, s1, threeRunsCopper))
        }
    }

    @Test
    fun `羁绊礼装只在结算段打开再关闭且不消耗未知轻点额度`() {
        val s = SessionState(blankTaps = SessionPolicy.BLANK_TAP_LIMIT)
        val action = Tap(MenuButton.BOND_CE_NEXT)
        assertEquals(action to s, SessionPolicy.decide(BOND_CE_REWARD, s, threeRunsCopper))
        val outside = s.copy(inResult = false)
        assertEquals(Wait to outside, SessionPolicy.decide(BOND_CE_REWARD, outside, threeRunsCopper))
        assertEquals(MenuExpect(setOf(BOND_CE_DETAIL), 8_000L), SessionPolicy.expectAfter(action, BOND_CE_REWARD))
        val close = Tap(MenuButton.BOND_CE_CLOSE)
        assertEquals(close to s, SessionPolicy.decide(BOND_CE_DETAIL, s, threeRunsCopper))
        assertEquals(Wait to outside, SessionPolicy.decide(BOND_CE_DETAIL, outside, threeRunsCopper))
        assertEquals(
            MenuExpect(setOf(RESULT, BOND_LEVEL_UP, EXP_GAIN, DROPS, EVENT_REWARD, FRIEND_REQUEST, BOND_CE_REWARD, CONTINUE_PROMPT, ENTRY_TOKEN_INSUFFICIENT), 8_000L),
            SessionPolicy.expectAfter(close, BOND_CE_DETAIL),
        )
    }

    private val allStates: List<SessionState> =
        listOf(1, 2, 99).flatMap { runs ->
            listOf(0, 1, 2, 98, 99, 100).flatMap { refills ->
                listOf(true, false).flatMap { inResult ->
                    (0..4).map { taps -> SessionState(runs, refills, inResult, taps) }
                }
            }
        }

    private val allConfigs: List<SessionConfig> =
        listOf(1, 2, 99).flatMap { target ->
            (Apple.entries + listOf<Apple?>(null)).flatMap { apple ->
                listOf(0, 1, 2, 50, 99).map { limit -> SessionConfig(target, apple, limit) }
            }
        }

    /** 圣晶石守卫：补 AP 列表上，策略给出的动作只可能是吃指定的果实或停机，没有任何 Tap。 */
    @Test
    fun `补 AP 界面只会吃果实或停机`() {
        for (c in allConfigs) for (s in allStates) {
            val (a, _) = SessionPolicy.decide(AP_RECOVER, s, c)
            when (a) {
                is EatApple -> {
                    assertEquals("$s $c", c.apple, a.apple)
                    assertTrue("$s $c", s.refills < c.refillLimit)
                }
                is Halt -> {}
                else -> throw AssertionError("AP_RECOVER 给出了 $a（$s $c）")
            }
        }
    }

    /** 白名单：每个场景只会点它自己的那个按钮；结算段以外不轻点。 */
    @Test
    fun `每个场景只点自己的按钮`() {
        val allowed = mapOf(
            BOND_CE_REWARD to MenuButton.BOND_CE_NEXT,
            BOND_CE_DETAIL to MenuButton.BOND_CE_CLOSE,
            DROPS to MenuButton.DROPS_NEXT,
            EVENT_REWARD to MenuButton.EVENT_REWARD_NEXT,
            FRIEND_REQUEST to MenuButton.FRIEND_DECLINE,
            CONTINUE_PROMPT to MenuButton.CONTINUE_SORTIE,
            APPLE_CONFIRM to MenuButton.APPLE_CONFIRM_OK,
            REFRESH_CONFIRM to MenuButton.REFRESH_YES,
        )
        for (scene in MenuScene.entries) for (c in allConfigs) for (s in allStates) {
            val (a, _) = SessionPolicy.decide(scene, s, c)
            if (a is Tap) assertEquals("$scene $s $c", allowed[scene], a.button)
            // 裁定 R53：空白轻点只在结算段里——结算段之外 RESULT / EXP_GAIN 上也不点（空白点位在助战列表上是条目名牌）
            if (a == TapBlank) {
                assertTrue("$scene $s $c", s.inResult && (scene == RESULT || scene == BOND_LEVEL_UP || scene == EXP_GAIN || scene == UNKNOWN))
            }
        }
    }

    private val recognised = MenuScene.entries.toSet() - UNKNOWN

    @Test
    fun `点按钮后的期待`() {
        fun exp(b: MenuButton, scene: MenuScene) = SessionPolicy.expectAfter(Tap(b), scene)
        assertEquals(MenuExpect(setOf(CONTINUE_PROMPT, EVENT_REWARD, FRIEND_REQUEST, BOND_CE_REWARD, ENTRY_TOKEN_INSUFFICIENT), 8_000L), exp(MenuButton.DROPS_NEXT, DROPS))
        assertEquals(MenuExpect(setOf(FRIEND_REQUEST, CONTINUE_PROMPT, BOND_CE_REWARD, ENTRY_TOKEN_INSUFFICIENT), 8_000L), exp(MenuButton.EVENT_REWARD_NEXT, EVENT_REWARD))
        assertEquals(MenuExpect(setOf(CONTINUE_PROMPT, ENTRY_TOKEN_INSUFFICIENT), 8_000L), exp(MenuButton.FRIEND_DECLINE, FRIEND_REQUEST))
        assertEquals(MenuExpect(setOf(SUPPORT_LIST, AP_RECOVER, ENTRY_TOKEN_INSUFFICIENT), 10_000L), exp(MenuButton.CONTINUE_SORTIE, CONTINUE_PROMPT))
        assertEquals(MenuExpect(setOf(SUPPORT_LIST), 10_000L), exp(MenuButton.APPLE_CONFIRM_OK, APPLE_CONFIRM))
        assertEquals(MenuExpect(setOf(SUPPORT_LIST), 10_000L), exp(MenuButton.APPLE_CONFIRM_OK_GOLD, APPLE_CONFIRM))
        assertEquals(MenuExpect(setOf(SUPPORT_LIST), 8_000L), exp(MenuButton.REFRESH_YES, REFRESH_CONFIRM))
        assertEquals(MenuExpect(setOf(REFRESH_CONFIRM), 8_000L), exp(MenuButton.REFRESH, SUPPORT_LIST))
    }

    @Test
    fun `其余动作的期待`() {
        // 「离开本场景」= 换成另一个认得出的场景；UNKNOWN（页间过场）不算离开
        assertEquals(MenuExpect(recognised - RESULT, 8_000L), SessionPolicy.expectAfter(TapBlank, RESULT))
        assertEquals(MenuExpect(recognised - BOND_LEVEL_UP, 8_000L), SessionPolicy.expectAfter(TapBlank, BOND_LEVEL_UP))
        assertEquals(MenuExpect(recognised - EXP_GAIN, 8_000L), SessionPolicy.expectAfter(TapBlank, EXP_GAIN))
        assertEquals(MenuExpect(recognised, 8_000L), SessionPolicy.expectAfter(TapBlank, UNKNOWN))
        for (apple in Apple.entries) {
            assertEquals(MenuExpect(setOf(APPLE_CONFIRM), 8_000L), SessionPolicy.expectAfter(EatApple(apple), AP_RECOVER))
        }
        // 点中助战后等的是战斗内 SKILL_PHASE，不是战斗外场景
        assertEquals(MenuExpect(emptySet(), 30_000L), SessionPolicy.expectAfter(FindSupport, SUPPORT_LIST))
        assertEquals(MenuExpect(recognised, SessionPolicy.UNKNOWN_HALT_MS), SessionPolicy.expectAfter(Wait, UNKNOWN))
        // 结算段外 RESULT 上的等待（裁定 R53）等的是换成别的场景，不然当场满足、原地空转
        assertEquals(MenuExpect(recognised - RESULT, SessionPolicy.UNKNOWN_HALT_MS), SessionPolicy.expectAfter(Wait, RESULT))
    }

    @Test
    fun `收尾与停机之后没有期待`() {
        assertThrows(IllegalArgumentException::class.java) {
            SessionPolicy.expectAfter(Finish("已完成 3 局"), CONTINUE_PROMPT)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SessionPolicy.expectAfter(Halt("行动力不足，未选择果实"), AP_RECOVER)
        }
    }
}
