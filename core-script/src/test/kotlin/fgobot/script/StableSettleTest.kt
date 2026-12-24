package fgobot.script

import fgobot.vision.Rois
import fgobot.vision.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StableSettleTest {

    private val FRAME = 100L

    private fun referenceAxis(): Axis = AxisParser.parse(
        checkNotNull(javaClass.classLoader.getResourceAsStream("reference-axis.json"))
            .bufferedReader().readText()
    )

    /** 参考轴回合 1 的第 3 步（0-based index 2）就是 `TapTarget`。 */
    private fun afterTapTarget(): Pair<List<QueueStep>, Cursor> {
        val steps = compileAxis(referenceAxis())
        assertTrue("index 2 应当是 TapTarget，实际是 ${steps[2]}", steps[2] is QueueStep.TapTarget)
        val cursor = Cursor(steps, index = 2)
        val tap = Engine.decide(Scene.TARGET_SELECT, 0, cursor, 5000L, FRAME) as Decision.Tap
        return steps to tap.next
    }

    @Test
    fun `TapTarget 的期待是进入 SKILL_PHASE 且画面稳定`() {
        val steps = compileAxis(referenceAxis())
        val e = expectationOf(steps[2])
        assertEquals(Expect.EnterSceneStable(Scene.SKILL_PHASE, MIN_STABLE_FRAMES), e.expect)
        assertEquals(8000L, e.timeoutMs)
    }

    /**
     * **D1 的回归测试。** 场景已经是 `SKILL_PHASE`（演出起手那一帧就是），
     * 但画面还在动——必须原地等，绝不能推进、更不能把下一枪点出去。
     */
    @Test
    fun `演出起手场景已是 SKILL_PHASE 但画面在动时原地等待`() {
        val (_, cursor) = afterTapTarget()
        val d = Engine.decide(Scene.SKILL_PHASE, 0, cursor, 5000L, FRAME)
        // 断整个 Decision.Wait 而不是只断类型：游标一旦被推进就立刻暴露。
        // 只断 `d is Decision.Wait` 抓不住「已推进但这一帧恰好等了」那条路径。
        assertEquals(Decision.Wait(cursor.copy(phase = Phase.AWAITING)), d)
    }

    /** 边界：差一帧也不行。守住 `>=` 被改成 `>` 或阈值被改小。 */
    @Test
    fun `稳定帧数差一帧仍原地等待`() {
        val (_, cursor) = afterTapTarget()
        val d = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES - 1, cursor, 5000L, FRAME)
        assertEquals(Decision.Wait(cursor.copy(phase = Phase.AWAITING)), d)
    }

    /** 稳定够帧数就推进——并且同一帧内直接把下一枪（从者2技能3）点出去。 */
    @Test
    fun `稳定够帧数后推进并点出下一枪`() {
        val (_, cursor) = afterTapTarget()
        val d = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
        assertTrue("应当点出下一枪，实际是 $d", d is Decision.Tap)
        val r = Rois.servantSkill(2, 3)
        assertEquals(TapPoint(r.x + r.w / 2, r.y + r.h / 2), (d as Decision.Tap).point)
    }

    @Test
    fun `无目标技能的期待不看画面稳定性`() {
        val steps = compileAxis(referenceAxis())
        assertEquals(Expect.LeaveScene(Scene.SKILL_PHASE), expectationOf(steps[0]).expect)
        var cursor = Cursor(steps, index = 0)
        cursor = (Engine.decide(Scene.SKILL_PHASE, 0, cursor, 5000L, FRAME) as Decision.Tap).next
        // 画面在动（streak=0），但场景已离开 SKILL_PHASE -> 期待满足，游标必须推进
        val d = Engine.decide(Scene.ANIMATING, 0, cursor, 5000L, FRAME)
        assertEquals(1, (d as Decision.Wait).next.index)
    }

    /**
     * 超时报文要说清是**画面没静下来**，不是场景不对——两者的处置完全不同：
     * 前者调稳定性阈值，后者查轴写错了没。只说「一直是 SKILL_PHASE」会把人引向后者。
     */
    @Test
    fun `稳定性没满足而超时时报文要说清画面在动`() {
        val (steps, cursor) = afterTapTarget()
        val d = Engine.decide(Scene.SKILL_PHASE, 0, cursor, 8001L, FRAME)
        assertTrue("超时应当停机，实际是 $d", d is Decision.Halt)
        val r = (d as Decision.Halt).reason
        assertEquals(2, r.stepIndex)
        assertEquals(steps[2].origin, r.origin)
        assertEquals("点击后进入 SKILL_PHASE 且画面连续稳定 $MIN_STABLE_FRAMES 帧", r.expected)
        assertTrue("要说清画面在动，实际是「${r.actual}」", r.actual.contains("画面一直在动"))
    }

    /** 场景压根不对时的报文仍是老样子，不能被上面那条改写掉。 */
    @Test
    fun `场景不对而超时时报文仍说场景`() {
        val (_, cursor) = afterTapTarget()
        val d = Engine.decide(Scene.CARD_SELECT, 0, cursor, 8001L, FRAME)
        val r = (d as Decision.Halt).reason
        assertEquals("8000ms 内一直是 CARD_SELECT", r.actual)
    }

    @Test
    fun `点攻击的期待是进入选卡且画面稳定`() {
        val steps = compileAxis(referenceAxis())
        val i = steps.indexOfFirst { it is QueueStep.TapAttack }
        assertTrue("参考轴里应当有 TapAttack", i >= 0)
        val e = expectationOf(steps[i])
        assertEquals(Expect.EnterSceneStable(Scene.CARD_SELECT, MIN_STABLE_FRAMES), e.expect)
        assertEquals(8000L, e.timeoutMs)
    }

    /** 发牌动画期间不得推进去读卡——牌还在飞。 */
    @Test
    fun `选卡界面刚出现但画面在动时不读卡`() {
        val steps = compileAxis(referenceAxis())
        val i = steps.indexOfFirst { it is QueueStep.TapAttack }
        var cursor = Cursor(steps, index = i)
        cursor = (Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, FRAME) as Decision.Tap).next
        val d = Engine.decide(Scene.CARD_SELECT, 0, cursor, 5000L, FRAME)
        assertEquals(Decision.Wait(cursor.copy(phase = Phase.AWAITING)), d)
    }

    /** 静下来之后才推进到选卡，并要卡面快照。 */
    @Test
    fun `选卡界面稳定后才推进并索要卡面`() {
        val steps = compileAxis(referenceAxis())
        val i = steps.indexOfFirst { it is QueueStep.TapAttack }
        var cursor = Cursor(steps, index = i)
        cursor = (Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, FRAME) as Decision.Tap).next
        val d = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
        assertTrue("稳定后应当索要卡面快照，实际是 $d", d is Decision.NeedCards)
    }

    @Test
    fun `MIN_STABLE_FRAMES 钉值`() {
        // 值由钉值测试守、关系由上面的行为测试守（R16）。
        assertEquals(3, MIN_STABLE_FRAMES)
    }
}
