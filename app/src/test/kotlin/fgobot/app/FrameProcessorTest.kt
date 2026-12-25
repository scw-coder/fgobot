package fgobot.app

import fgobot.script.AxisAction
import fgobot.script.AxisParser
import fgobot.script.Cursor
import fgobot.script.Engine
import fgobot.script.PickType
import fgobot.script.Phase
import fgobot.script.Probe
import fgobot.script.MIN_STABLE_FRAMES
import fgobot.script.QueueStep
import fgobot.script.StepOrigin
import fgobot.script.TapPoint
import fgobot.script.compileAxis
import fgobot.vision.Card
import fgobot.vision.CardSnapshot
import fgobot.vision.CardType
import fgobot.vision.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameProcessorTest {

    /** 手动推进的时钟。起始值刻意非 0，防止"用 0 当没点过的哨兵"这种写法蒙混过关。 */
    private class FakeClock(var nowMs: Long = 1_000L) {
        fun read(): Long = nowMs
        fun advance(ms: Long) { nowMs += ms }
    }

    private val STILL = 0.5
    private val MOVING = 50.0

    private val taps = mutableListOf<TapPoint>()
    private val clock = FakeClock()

    /** 各探针被调用的次数，用来验证惰性（贵的像素判定不该白跑）。 */
    private var confirmPresentCalls = 0
    private var readCardsCalls = 0
    private var masterMenuCalls = 0

    private var confirmPresent = false
    private var confirmOkDisabled = false
    private var masterMenuExpanded = false
    private var cardSelected = false
    private var confirmEnabled = false
    private var probeCalls = 0
    /** 最近一次探针收到的 [Probe]，用来验证分派对了。 */
    private var lastProbe: Probe? = null
    /** 取参考图的结果，以及每次被调用时收到的从者位置。 */
    private var referenceCaptured = false
    private val captureCalls = mutableListOf<Int>()

    private fun probes() = FrameProbes(
        skillConfirmPresent = { confirmPresentCalls++; confirmPresent },
        skillConfirmOkDisabled = { confirmOkDisabled },
        probe = { p ->
            lastProbe = p
            when (p) {
                Probe.MasterMenuExpanded -> { masterMenuCalls++; masterMenuExpanded }
                is Probe.OrderCardSelected -> { probeCalls++; cardSelected }
                Probe.OrderConfirmEnabled -> { probeCalls++; confirmEnabled }
            }
        },
        readCards = { readCardsCalls++; snapshot() },
        captureReference = { servant -> captureCalls += servant; referenceCaptured },
    )

    private fun processor() = FrameProcessor(
        framePeriodMs = 100L,
        clockMs = clock::read,
        dispatchTap = { taps += it },
    )

    private fun nobleThenAny() = Cursor(listOf(
        QueueStep.TapCard(AxisAction.PickNoble(3), 1),
        QueueStep.TapCard(AxisAction.Pick(type = PickType.ANY), 2),
        QueueStep.TapCard(AxisAction.Pick(type = PickType.ANY), 3),
        QueueStep.TurnBoundary(1),
    ))

    @Test fun plannedCardsContinueThroughAnimationWithoutRereading() {
        val p = processor()
        var cursor = nobleThenAny()
        fun step(ms: Long, scene: Scene) {
            clock.advance(ms)
            cursor = continueOf(p.onFrame(scene, MOVING, cursor, probes()))
        }
        step(0, Scene.CARD_SELECT)
        step(10, Scene.ANIMATING)
        assertTrue(taps.isEmpty())
        step(87, Scene.CARD_SELECT)
        val planned = cursor.pendingCards.map { it.point }
        assertEquals(2, planned.size)
        step(305, Scene.CARD_SELECT)
        step(295, Scene.ANIMATING)
        assertEquals(2, taps.size)
        step(110, Scene.ANIMATING)
        assertEquals(planned, taps.drop(1))
        assertTrue(cursor.pendingCards.isEmpty())
        assertEquals(3, taps.size)
        assertEquals(setOf(1, 2), cursor.picked)
        assertEquals(1, readCardsCalls)
        step(300, Scene.ANIMATING)
        assertEquals(3, taps.size)
    }

    @Test fun expiredOrInterruptedHandCannotOverrideScene() {
        for (other in listOf(Scene.ANIMATING, Scene.UNKNOWN, Scene.WAVE_TRANSITION, Scene.TARGET_SELECT)) {
            taps.clear()
            val p = processor()
            var c = continueOf(p.onFrame(Scene.CARD_SELECT, STILL, nobleThenAny(), probes()))
            c = continueOf(p.onFrame(Scene.CARD_SELECT, STILL, c, probes()))
            clock.advance(if (other == Scene.ANIMATING) 651 else 150)
            c = continueOf(p.onFrame(other, STILL, c, probes()))
            clock.advance(200)
            c = continueOf(p.onFrame(Scene.ANIMATING, STILL, c, probes()))
            assertEquals(1, taps.size)
            p.onFrame(Scene.CARD_SELECT, STILL, c, probes())
            assertEquals(2, taps.size)
        }
    }

    @Test fun bothPlannedCardsCanRunWithoutBackButton() {
        val p = processor()
        var c = continueOf(p.onFrame(Scene.CARD_SELECT, STILL, nobleThenAny(), probes()))
        c = continueOf(p.onFrame(Scene.CARD_SELECT, STILL, c, probes()))
        repeat(2) {
            clock.advance(300)
            c = continueOf(p.onFrame(Scene.ANIMATING, MOVING, c, probes()))
        }
        assertEquals(3, taps.size)
        assertEquals(1, readCardsCalls)
        assertEquals(setOf(1, 2), c.picked)
    }

    @Test fun lastRuleFailureStopsBeforeFirstTap() {
        val steps = nobleThenAny().steps.toMutableList()
        steps[2] = QueueStep.TapCard(AxisAction.Pick(type = PickType.ARTS), 3)
        val outcome = processor().onFrame(Scene.CARD_SELECT, STILL, Cursor(steps, snapshot = snapshot()), probes())
        assertTrue(outcome is FrameOutcome.Failed)
        assertEquals(2, (outcome as FrameOutcome.Failed).reason.stepIndex)
        assertTrue(taps.isEmpty())
    }

    private fun snapshot() = CardSnapshot(
        commandCards = (1..5).map {
            Card(it, CardType.BUSTER, Card.OWNER_UNKNOWN, isNoble = false, confidence = 0.9f)
        },
        nobleCards = (1..3).map {
            Card(it, CardType.BUSTER, owner = it, isNoble = true, confidence = 0.9f)
        },
    )

    /**
     * 第一步是 `skill servant=3 slot=2`（无目标）：要求场景 `SKILL_PHASE`，
     * 期待「离开 SKILL_PHASE」，超时 8000ms。
     *
     * 轴写在这里而不是读 `reference.json`：那份轴在 assets 里，不在单测的 classpath 上，
     * 而这里要的只是"一条合法的、第一步要求 SKILL_PHASE 的轴"。
     */
    private fun simpleCursor(): Cursor = Cursor(
        compileAxis(
            AxisParser.parse(
                """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
                   "turns":[{"actions":[{"op":"skill","servant":3,"slot":2},{"op":"attack"},
                     {"op":"pick","slot":1},{"op":"pick","slot":2},{"op":"pick","slot":3}]}]}"""
            )
        )
    )

    /**
     * 把游标开到「展开按钮已点、静置已过、正在核对期待」这一刻的前一帧。
     *
     * 不直接手摆一个 `Phase.AWAITING` 的游标：那样 `lastTapAtMs` 还是 null，
     * 喂给 `Engine.settle()` 的"距上次点击多久"是那个极大值，`TapMasterExpand`
     * 的 5000ms 期待会当场判超时——手摆出来的状态在这条链路上根本不合法。
     * 一路驱动过来才是真实时序。
     */
    private fun driveToMasterMenuAwaiting(p: FrameProcessor): Cursor {
        val ready = Cursor(
            steps = listOf(
                QueueStep.TapMasterExpand(),
                QueueStep.TapMasterSkill(slot = 1, hasTarget = false),
            )
        )
        val afterTap = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, ready, probes()))
        assertEquals("应当点了展开按钮", 1, taps.size)
        assertEquals(Phase.SETTLING, afterTap.phase)
        clock.advance(400)   // 静置窗口 max(300, 2x100) = 300ms，过了
        return afterTap
    }

    private fun continueOf(outcome: FrameOutcome): Cursor {
        assertTrue("期望继续下一帧，实际 $outcome", outcome is FrameOutcome.Continue)
        return (outcome as FrameOutcome.Continue).next
    }

    // ---- D1：帧间稳定性真的被接上了 ------------------------------------------
    //
    // 判据本体（FrameStability）与决策（Engine 的 EnterSceneStable）各自都有测试，
    // 但「主循环有没有真的把每帧的差异数成 streak 喂进去」是**接线**——正是这个
    // 文件存在的理由（三条纯函数测得很足，接线却一条变异都没抓住）。

    /** 把游标开到「目标已点、静置已过、正在等画面静下来」这一刻。 */
    private fun driveToAfterTapTarget(p: FrameProcessor): Cursor {
        val ready = Cursor(
            steps = listOf(
                QueueStep.TapTarget(3),
                QueueStep.TapSkill(servant = 2, slot = 3, hasTarget = false),
            )
        )
        val after = continueOf(p.onFrame(Scene.TARGET_SELECT, MOVING, ready, probes()))
        assertEquals("应当点了目标", 1, taps.size)
        assertEquals(Phase.SETTLING, after.phase)
        clock.advance(400)   // 静置窗口 max(300, 2x100) = 300ms，过了
        return after
    }

    @Test
    fun `选完目标后画面在动时不点下一枪`() {
        val p = processor()
        var cursor = driveToAfterTapTarget(p)
        repeat(5) { cursor = continueOf(p.onFrame(Scene.SKILL_PHASE, MOVING, cursor, probes())) }
        assertEquals("画面一直在动，绝不能点第二枪", 1, taps.size)
        assertEquals("游标必须原地不动", 0, cursor.index)
    }

    /** 连续稳定够 MIN_STABLE_FRAMES 帧才放行——早一帧都不行。 */
    @Test
    fun `连续稳定够帧数后才点出下一枪`() {
        val p = processor()
        var cursor = driveToAfterTapTarget(p)
        repeat(MIN_STABLE_FRAMES - 1) {
            cursor = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))
            assertEquals("只稳定了不到 $MIN_STABLE_FRAMES 帧，不能点", 1, taps.size)
        }
        continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))
        assertEquals("稳定够帧数，应当点出第二枪", 2, taps.size)
    }

    /**
     * 中途动一下，连续帧数必须**归零重数**，不是接着往上加。
     * 写成 `streak++` 而不清零的实现会在这里露馅——而上面两条测试都抓不住它。
     */
    @Test
    fun `稳定被打断后要从头重新数`() {
        val p = processor()
        var cursor = driveToAfterTapTarget(p)
        cursor = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))    // streak 1
        cursor = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))    // streak 2
        cursor = continueOf(p.onFrame(Scene.SKILL_PHASE, MOVING, cursor, probes()))   // 归零
        cursor = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))    // streak 1
        cursor = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))    // streak 2
        assertEquals("归零后只重新数到 2，还不能点", 1, taps.size)
        continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))             // streak 3
        assertEquals("重新数够 3 帧，这时才能点", 2, taps.size)
    }

    // ---- F3-1：卡死判定真的被接上了 -----------------------------------------

    /** 场景一直不对，跑满开工前上限就必须停机。删掉 `isStuckBeforeTap` 的调用 → 红。 */
    @Test
    fun `场景一直不对超过上限就停机`() {
        val p = processor()
        var cursor = simpleCursor()

        repeat(20) {
            cursor = continueOf(p.onFrame(Scene.CARD_SELECT, STILL, cursor, probes()))
            clock.advance(100)
        }
        assertTrue("上限之前不该发出任何点击", taps.isEmpty())

        clock.advance(PRE_TAP_TIMEOUT_FLOOR_MS)
        val out = p.onFrame(Scene.CARD_SELECT, STILL, cursor, probes())
        assertTrue("跑满上限必须停机，实际 $out", out is FrameOutcome.Failed)
        val reason = (out as FrameOutcome.Failed).reason
        assertTrue("要说在等 SKILL_PHASE：${reason.expected}", reason.expected.contains("SKILL_PHASE"))
        assertTrue("要说卡在 CARD_SELECT：${reason.actual}", reason.actual.contains("CARD_SELECT"))
    }

    /**
     * **F3-3：计时基准必须是「游标上次推进的时刻」，不是「上次点击的时刻」。**
     *
     * R27 点名要盯的那个错法。首次点击之前，喂给 `Engine.settle()` 的"距上次点击多久"
     * 是一个极大值（表示"静置早就过完了"）；一旦拿它当"卡了多久"，**第一帧**就会算出
     * 远超任何上限的停留时长——「启动时恰好不在技能阶段」这种完全正常的情况会被
     * 立刻误判成卡死。把基准换成 `lastTapAt`，这条立刻变红。
     */
    @Test
    fun `启动时场景不对不会在第一帧就被误判成卡死`() {
        val out = processor().onFrame(Scene.CARD_SELECT, STILL, simpleCursor(), probes())
        assertTrue("第一帧就停机说明计时基准取错了（用成了上次点击）：$out", out is FrameOutcome.Continue)
        assertTrue(taps.isEmpty())
    }

    /**
     * 游标一推进就重新计时：新的一步不该继承上一步等过的时间。
     *
     * 先在第 0 步上耗掉 7.9 秒（不到上限），再让它点出去并推进，然后在新的一步上
     * 只过 100ms——若基准没跟着游标重打，累计 8.4 秒会直接判卡死。
     */
    @Test
    fun `游标推进后卡死计时重新开始`() {
        val p = processor()
        var cursor = simpleCursor()

        cursor = continueOf(p.onFrame(Scene.CARD_SELECT, STILL, cursor, probes()))   // 打基准
        clock.advance(PRE_TAP_TIMEOUT_FLOOR_MS - 100)
        cursor = continueOf(p.onFrame(Scene.CARD_SELECT, STILL, cursor, probes()))   // 7.9s，还没到

        cursor = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))   // 场景回正，点
        assertEquals(1, taps.size)
        clock.advance(400)
        cursor = continueOf(p.onFrame(Scene.ANIMATING, STILL, cursor, probes()))     // 静置过、期待满足
        assertEquals("这一帧应当把游标推到第 1 步", 1, cursor.index)

        clock.advance(100)
        val out = p.onFrame(Scene.ANIMATING, STILL, cursor, probes())
        assertTrue("计时没跟着游标重打基准：$out", out is FrameOutcome.Continue)
    }

    /**
     * 回合边界的宽限极大（spec §5.3：120 秒）。一次合法的过场——三个宝具演出
     * 加一次波次转场——全程都是 `ANIMATING`，接线之后必须仍然一路等下去。
     */
    @Test
    fun `回合边界等到一整轮宝具演出结束也不停机`() {
        val p = processor()
        var cursor = Cursor(steps = listOf(QueueStep.TurnBoundary(turnNo = 1)))
        cursor = continueOf(p.onFrame(Scene.ANIMATING, STILL, cursor, probes()))   // 打基准
        clock.advance(119_999)
        val out = p.onFrame(Scene.ANIMATING, STILL, cursor, probes())
        assertTrue("回合边界的宽限被谁调窄了：$out", out is FrameOutcome.Continue)
    }

    /**
     * **R38**：宽限再大也不是无上限——卡满 120 秒要报警，并且报文要说得出在等什么。
     *
     * `SceneDetector.detect()` 的末行 `return Scene.ANIMATING` 是兜底桶：掉线弹窗、
     * 御主等级提升、好友申请、系统吐司全落进来。它出现在回合边界那一刻，若没有上限
     * 就是**无声挂死**——不点、不停机、不报警、不落盘，悬浮窗停在最后一条状态上。
     * 这条同时守住了报文：`Engine.requiredScene(TurnBoundary)` 是 `null`，
     * 报文得从期待表取到 `SKILL_PHASE`，不能打印一个 "null"。
     */
    @Test
    fun `回合边界卡满上限报警并说清在等技能阶段`() {
        val p = processor()
        var cursor = Cursor(steps = listOf(QueueStep.TurnBoundary(turnNo = 1)))
        cursor = continueOf(p.onFrame(Scene.ANIMATING, STILL, cursor, probes()))   // 打基准
        clock.advance(120_000)
        val out = p.onFrame(Scene.ANIMATING, STILL, cursor, probes())
        val failed = out as? FrameOutcome.Failed
            ?: throw AssertionError("回合边界卡满 120 秒必须报警，实际：$out")
        assertTrue("报文要说在等技能阶段：${failed.reason.expected}", failed.reason.expected.contains("SKILL_PHASE"))
        assertTrue("报文要说停了多久：${failed.reason.actual}", failed.reason.actual.contains("120000ms"))
        assertFalse("报文里不许出现 null：${failed.reason.actual}", failed.reason.actual.contains("null"))
    }

    @Test
    fun `加速步卡在目标框上停机时说出能点它的场景`() {
        val p = processor()
        var cursor = Cursor(steps = listOf(QueueStep.TapSpeedUp(StepOrigin(1, 0)), QueueStep.TapAttack()))
        cursor = continueOf(p.onFrame(Scene.TARGET_SELECT, STILL, cursor, probes()))   // 打基准
        clock.advance(PRE_TAP_TIMEOUT_FLOOR_MS)
        val out = p.onFrame(Scene.TARGET_SELECT, STILL, cursor, probes())

        val r = (out as? FrameOutcome.Failed)?.reason
            ?: throw AssertionError("加速步卡满上限必须停机，实际 $out")
        assertTrue("白名单本身不能是空的", Engine.SPEED_UP_SCENES.isNotEmpty())
        for (s in Engine.SPEED_UP_SCENES) {
            assertTrue("要说出能点它的场景 $s：${r.expected}", r.expected.contains(s.name))
            assertTrue("actual 里要说没等到 $s：${r.actual}", r.actual.contains(s.name))
        }
        assertFalse("不能再是含糊的「可执行的场景」：${r.expected}", r.expected.contains("可执行的场景"))
        assertFalse("目标框不在白名单里，不能说成在等它：${r.expected}", r.expected.contains("TARGET_SELECT"))
        assertTrue("要说当前卡在目标框：${r.actual}", r.actual.contains("8000ms 内场景一直是 TARGET_SELECT"))
        assertTrue("卡在目标框上要点出最常见的成因：${r.actual}", r.actual.contains("写成了无目标"))
        assertTrue("加速步卡在目标框上一枪都不能点", taps.isEmpty())
    }

    // ---- F3-2：御主菜单判据真的被接上了 -------------------------------------

    /**
     * 删掉 `advanceOnProbe` 的调用，这条会停在原地不推进 → 红。
     *
     * 御主菜单展开前后都是 `SKILL_PHASE`，`Engine` 的 `Expect.Probed(Probe.MasterMenuExpanded)`
     * 恒不满足——这一步能不能跨过去**完全**取决于主循环有没有把像素判据接上。
     */
    @Test
    fun `御主菜单展开后游标被推过这一步`() {
        val p = processor()
        masterMenuExpanded = true
        val cursor = driveToMasterMenuAwaiting(p)
        val next = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))
        assertEquals("菜单已展开就该跨过这一步", 1, next.index)
        assertEquals(Phase.READY, next.phase)
        assertEquals("这一帧该真的去做一次 NCC", 1, masterMenuCalls)
    }

    @Test
    fun `御主菜单没展开就原地等`() {
        val p = processor()
        masterMenuExpanded = false
        val cursor = driveToMasterMenuAwaiting(p)
        val next = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))
        assertEquals("没展开就不该跨过去", 0, next.index)
        assertEquals("也不该再点第二下", 1, taps.size)
    }

    // ---- 点击与静置：lastTapAt 真的被记下来了 -------------------------------

    /**
     * 点完必须记下点击时刻，否则静置窗口永远以为"早就过完了"。
     *
     * 漏记的话 `elapsedSinceTapMs` 一直是那个极大值，下一帧的期待核对会直接判超时，
     * 这条会红在 `Failed` 上。
     */
    @Test
    fun `点击之后静置窗口内不核对期待`() {
        val p = processor()
        var cursor = simpleCursor()
        cursor = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))
        assertEquals(1, taps.size)
        assertEquals(Phase.SETTLING, cursor.phase)

        // 静置窗口 = max(300, 2×帧周期) = 300ms。才过 100ms，画面没变也不该有结论。
        clock.advance(100)
        val next = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))
        assertEquals("静置期内相位不该变", Phase.SETTLING, next.phase)
        assertEquals("静置期内不该再点第二下", 1, taps.size)
    }

    @Test
    fun `静置过后期待满足则推进`() {
        val p = processor()
        var cursor = simpleCursor()
        cursor = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))
        clock.advance(400)
        // 第一步是无目标技能，期待「离开 SKILL_PHASE」
        assertEquals(1, continueOf(p.onFrame(Scene.ANIMATING, STILL, cursor, probes())).index)
    }

    // ---- 选卡：readCards 被接上，且不白跑 ------------------------------------

    @Test
    fun `需要卡时读一次快照并挂到游标上`() {
        val p = processor()
        val cardStep = Cursor(steps = listOf(QueueStep.TapCard(AxisAction.Pick(slot = 2), ordinal = 1)))

        val next = continueOf(p.onFrame(Scene.CARD_SELECT, STILL, cardStep, probes()))
        assertEquals("引擎要卡时必须真的去读", 1, readCardsCalls)
        assertNotNull("读到的快照要挂回游标", next.snapshot)
        assertTrue("读卡那一帧不点", taps.isEmpty())

        continueOf(p.onFrame(Scene.CARD_SELECT, STILL, next, probes()))
        assertEquals("带着快照的下一帧才真的点", 1, taps.size)
        assertEquals("快照不该被重复读", 1, readCardsCalls)
    }

    /** 贵的探针只在真正需要时才调：读五张卡 52ms、NCC 一次也不便宜（spec §2.2）。 */
    @Test
    fun `引擎不要卡时不读卡，不是展开菜单那一步不做 NCC`() {
        processor().onFrame(Scene.CARD_SELECT, STILL, simpleCursor(), probes())
        assertEquals("场景不对的帧不该付读卡的 52ms", 0, readCardsCalls)
        assertEquals("不是展开菜单那一步就不该做 NCC", 0, masterMenuCalls)
    }

    // ---- 技能确认弹窗 --------------------------------------------------------

    @Test
    fun `点到冷却技能时停机并点名这件事`() {
        confirmPresent = true
        confirmOkDisabled = true
        val out = processor().onFrame(Scene.SKILL_PHASE, STILL, simpleCursor(), probes())
        assertTrue("$out", out is FrameOutcome.Failed)
        val reason = (out as FrameOutcome.Failed).reason
        assertTrue(reason.actual, reason.actual.contains("冷却"))
        assertTrue("停机的那一帧绝不能再点", taps.isEmpty())
    }

    /** 弹窗在但「决定」可用：2a 不处理这条路径，当作未知场景等它消失——**绝不能点**。 */
    @Test
    fun `弹窗可确认时当作未知场景不点`() {
        confirmPresent = true
        confirmOkDisabled = false
        val out = processor().onFrame(Scene.SKILL_PHASE, STILL, simpleCursor(), probes())
        assertTrue("弹窗挡着的时候点下去就是盲点：$out", out is FrameOutcome.Continue)
        assertTrue(taps.isEmpty())
    }

    @Test
    fun `非技能阶段不去做弹窗判定`() {
        processor().onFrame(Scene.CARD_SELECT, STILL, simpleCursor(), probes())
        assertEquals("弹窗判据只在 SKILL_PHASE 下才有意义", 0, confirmPresentCalls)
    }

    // ---- F2：正常收尾与故障报警分成两条路（spec §5.6） -----------------------

    @Test
    fun `中途战斗结束是正常收尾不是故障`() {
        val out = processor().onFrame(Scene.BATTLE_END, STILL, simpleCursor(), probes())
        assertTrue("BATTLE_END 必须走正常收尾：$out", out is FrameOutcome.Finished)
        // spec §5.6 要求报「战斗结束，轴执行到第 N 回合第 M 步」
        val msg = (out as FrameOutcome.Finished).message
        assertTrue(msg, msg.contains("战斗结束"))
        assertTrue(msg, msg.contains("回合"))
        assertTrue(msg, msg.contains("步"))
    }

    /**
     * **裁定 R37**：轴用尽是 spec §5.6 的「停机**报警**——轴和副本对不上」，
     * 不是正常收尾（表里那条说"正常停机"的行已按 R37 删掉）。
     *
     * 推理链（三个环都在 `FrameProcessor.axisExhausted` 的 KDoc 里附了出处）：
     * `compileAxis` 每回合末尾无条件追加 `TurnBoundary` + `AxisParser` 拒绝空轴
     * + 跨过 `TurnBoundary` 的唯一条件是 `scene == SKILL_PHASE`
     * ⇒ `Cursor.finished` 必然意味着"轴用尽 **且** 画面已回到技能阶段"，
     * 也就是战斗还在继续。圆满跑完的情形走的是 `BATTLE_END`，压根不经过这里。
     */
    @Test
    fun `轴用尽但战斗仍在继续是报警不是正常收尾`() {
        val steps = simpleCursor().steps
        assertTrue("这条测试要求队列不止一步，否则分不开 lastIndex 和 0", steps.size > 1)
        val out = processor().onFrame(Scene.SKILL_PHASE, STILL, Cursor(steps, index = steps.size), probes())

        assertTrue("轴用尽必须报警：$out", out is FrameOutcome.Failed)
        val reason = (out as FrameOutcome.Failed).reason
        assertTrue("要直说是轴和副本对不上：${reason.actual}", reason.actual.contains("轴和副本对不上"))
        assertTrue("要说清战斗还在继续：${reason.actual}", reason.actual.contains("战斗还在继续"))
        assertTrue("要说清轴本身已经跑完：${reason.actual}", reason.actual.contains("轴已执行完毕"))
        assertEquals("要指向队列的最后一步", steps.lastIndex, reason.stepIndex)
        assertEquals("动作要是那最后一步本身", steps.last(), reason.step)
        assertEquals("origin 要跟着最后一步走", steps.last().origin, reason.origin)
    }

    /**
     * 另一条到达"轴用尽"的路：最后一步在这一帧里刚满足期待、游标恰好走到尽头，
     * `Engine` 返回 `Decision.Done`。两条路必须给出同一个结论。
     */
    @Test
    fun `Engine 返回 Done 时同样是报警`() {
        val p = processor()
        var cursor = Cursor(steps = listOf(QueueStep.TapAttack()))
        // 一路驱动过来，不手摆 Phase.SETTLING：那样 lastTapAtMs 还是 null，
        // 喂给 settle() 的「距上次点击多久」是那个极大值，而 TapAttack 现在要等
        // 画面稳定 MIN_STABLE_FRAMES 帧，第一帧不再当场满足——极大值会立刻触发
        // 8000ms 超时。手摆出来的状态在这条链路上不合法（与 driveToMasterMenuAwaiting
        // 记的是同一个坑）。
        cursor = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))
        assertEquals("应当先把攻击点出去", 1, taps.size)
        clock.advance(400)   // 静置窗口 max(300, 2x100) = 300ms，过了
        cursor = continueOf(p.onFrame(Scene.CARD_SELECT, MOVING, cursor, probes()))
        // 之后连续稳定，但差一帧都不该收尾。
        repeat(MIN_STABLE_FRAMES - 1) {
            val mid = p.onFrame(Scene.CARD_SELECT, STILL, cursor, probes())
            assertTrue("稳定帧数还不够，不该收尾：$mid", mid is FrameOutcome.Continue)
            cursor = (mid as FrameOutcome.Continue).next
        }
        val out = p.onFrame(Scene.CARD_SELECT, STILL, cursor, probes())
        assertTrue("Done 也必须报警：$out", out is FrameOutcome.Failed)
        assertTrue((out as FrameOutcome.Failed).reason.actual.contains("轴和副本对不上"))
    }

    /**
     * 「轴用尽」与「战斗结束」现在语义相反，报文必须能把两者分开——只断言
     * "进了某个 outcome 类型"是不够的（那是"类型版"假测试：把两支的文案对调
     * 也照样能过）。这条把两边的**内容**摆在一起比。
     */
    @Test
    fun `轴用尽与战斗结束的报文互不混淆`() {
        val steps = simpleCursor().steps
        val exhausted = processor().onFrame(
            Scene.SKILL_PHASE, STILL, Cursor(steps, index = steps.size), probes()
        ) as FrameOutcome.Failed
        val ended = processor().onFrame(Scene.BATTLE_END, STILL, simpleCursor(), probes()) as FrameOutcome.Finished

        assertTrue("轴用尽的报文不该说战斗结束了：${exhausted.reason.actual}",
            !exhausted.reason.actual.contains("战斗结束"))
        assertTrue("战斗结束的报文不该说轴和副本对不上：${ended.message}",
            !ended.message.contains("轴和副本对不上"))
        assertTrue(ended.message.contains("战斗结束"))
        assertTrue(exhausted.reason.actual.contains("轴和副本对不上"))
    }

    /**
     * 空队列只可能来自手工构造的 `Cursor`——`AxisParser` 拒绝空轴、`compileAxis`
     * 每回合至少产出一条 `TurnBoundary`。没有"最后一步"可指，就谈不上"轴和副本
     * 对不上"，如实说"无事可做"，不硬凑一份指不到任何一行的停机报告。
     */
    @Test
    fun `空队列如实说无事可做而不是硬凑报警`() {
        val out = processor().onFrame(Scene.SKILL_PHASE, STILL, Cursor(steps = emptyList()), probes())
        assertTrue("$out", out is FrameOutcome.Finished)
        assertTrue((out as FrameOutcome.Finished).message.contains("无事可做"))
    }

    /** 真故障必须走 `Failed`：连续 30 帧无法识别（spec §7）。 */
    @Test
    fun `连续无法识别是故障不是正常收尾`() {
        val p = processor()
        var cursor = simpleCursor()
        var last: FrameOutcome = FrameOutcome.Continue(cursor)
        repeat(30) {
            last = p.onFrame(Scene.UNKNOWN, STILL, cursor, probes())
            if (last is FrameOutcome.Continue) cursor = (last as FrameOutcome.Continue).next
            clock.advance(100)
        }
        assertTrue("连续 30 帧 UNKNOWN 必须报警：$last", last is FrameOutcome.Failed)
    }

    /** 期待超时是**故障**（spec §5.6「任一步期待超时」一行），不能跟正常收尾混为一谈。 */
    @Test
    fun `点完之后画面迟迟不变是故障`() {
        val p = processor()
        var cursor = simpleCursor()
        cursor = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes()))
        clock.advance(8_000)
        val out = p.onFrame(Scene.SKILL_PHASE, STILL, cursor, probes())
        assertTrue("点完 8 秒画面没变必须报警：$out", out is FrameOutcome.Failed)
    }

    // ---- 子项目 C：换人面板上的探针分派 ----------------------------------------

    /** 把游标开到「换下卡已点、静置已过」那一帧的前一刻。 */
    private fun driveToOrderCardAwaiting(p: FrameProcessor, card: Int): Cursor {
        val ready = Cursor(
            steps = listOf(
                QueueStep.TapOrderCard(card),
                QueueStep.TapOrderConfirm(),
            )
        )
        val afterTap = continueOf(p.onFrame(Scene.ORDER_CHANGE, STILL, ready, probes()))
        assertEquals("应当点了那张卡", 1, taps.size)
        assertEquals(Phase.SETTLING, afterTap.phase)
        clock.advance(400)
        return afterTap
    }

    @Test
    fun `换下卡出现选取标记后游标被推过这一步，且探针收到正确的卡号`() {
        val p = processor()
        cardSelected = true
        val cursor = driveToOrderCardAwaiting(p, card = 2)
        val next = continueOf(p.onFrame(Scene.ORDER_CHANGE, STILL, cursor, probes()))
        assertEquals(1, next.index)
        assertEquals(Phase.READY, next.phase)
        assertEquals(Probe.OrderCardSelected(2), lastProbe)
        assertEquals(1, probeCalls)
    }

    @Test
    fun `换上卡那一步问的是按钮亮没亮`() {
        val p = processor()
        confirmEnabled = true
        val cursor = driveToOrderCardAwaiting(p, card = 5)
        val next = continueOf(p.onFrame(Scene.ORDER_CHANGE, STILL, cursor, probes()))
        assertEquals(1, next.index)
        assertEquals(Probe.OrderConfirmEnabled, lastProbe)
    }

    @Test
    fun `标记没出现就原地等，不点第二下`() {
        val p = processor()
        cardSelected = false
        val cursor = driveToOrderCardAwaiting(p, card = 1)
        val next = continueOf(p.onFrame(Scene.ORDER_CHANGE, STILL, cursor, probes()))
        assertEquals(0, next.index)
        assertEquals(1, taps.size)
    }

    /** 面板还没出现（场景仍是 SKILL_PHASE）时，换下卡那一步不点也不问探针。 */
    @Test
    fun `面板未出现时既不点卡也不问探针`() {
        val p = processor()
        val ready = Cursor(steps = listOf(QueueStep.TapOrderCard(1)))
        val next = continueOf(p.onFrame(Scene.SKILL_PHASE, STILL, ready, probes()))
        assertEquals(0, taps.size)
        assertEquals(0, next.index)
        assertEquals(0, probeCalls)
    }

    // ---- 子项目 E：取参考图（E spec E2、E8） ---------------------------------

    /** 点头像 → 截参考图 → 点窗外关窗。游标直接摆在「截参考图」那一步：它不点击，READY 就是刚走到它时的相位。 */
    private fun atCaptureReference() = Cursor(
        steps = listOf(QueueStep.TapPortrait(3), QueueStep.CaptureReference(3), QueueStep.TapCloseDetail()),
        index = 1,
    )

    @Test
    fun `取不到参考图就停机`() {
        referenceCaptured = false
        val out = processor().onFrame(Scene.SERVANT_DETAIL, STILL, atCaptureReference(), probes())
        assertEquals("要真的去截，而且截的是 3 号", listOf(3), captureCalls)
        assertTrue("$out", out is FrameOutcome.Failed)
        val r = (out as FrameOutcome.Failed).reason
        assertEquals("停机步是取参考图那一步", 1, r.stepIndex)
        assertEquals(QueueStep.CaptureReference(3), r.step)
        assertTrue(r.expected, r.expected.contains("截到 3 号从者的参考图"))
        assertEquals(
            "状态窗里的宝具卡图取不到（卡图区几乎没有纹理，可能还在加载，或被聊天软件等悬浮窗挡住）",
            r.actual,
        )
        assertTrue("取参考图不点击", taps.isEmpty())
    }

    @Test
    fun `取到参考图继续`() {
        referenceCaptured = true
        val next = continueOf(processor().onFrame(Scene.SERVANT_DETAIL, STILL, atCaptureReference(), probes()))
        assertEquals(listOf(3), captureCalls)
        assertEquals("游标越过取参考图那一步，停在关窗步骤", 2, next.index)
        assertEquals(QueueStep.TapCloseDetail(), next.current)
        assertTrue("截参考图那一帧不点", taps.isEmpty())
    }
}
