package fgobot.app

import fgobot.script.Axis
import fgobot.script.ResolveResult
import fgobot.vision.Frame
import fgobot.vision.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LineupGate] —— 开打前阵容核对的"只跑一次"门禁与三种结果的分流。
 *
 * 这段逻辑本该写在 [BattleLoop.runLoop] 的 while 循环体里，但那里碰 Android、
 * 真实线程与 `ScreenCapturer`，测不动（同一顾虑见 [FrameProcessor] 的类注释、
 * R31）。抽成这个只收 [Frame]/[Scene]/[Axis] 的小对象后，"守卫是否真的只跑
 * 一次"（对应 Task 7 变异表 M4）和"阵容对不上是否真的映到停机分支而不是只打
 * 日志"（对应 M5）都能在这里离线断言。
 */
class LineupGateTest {

    private val dummyFrame = Frame(1, 1, intArrayOf(0))
    private val dummyAxis = Axis("t", emptyList(), emptyList())

    @Test
    fun `不是 SKILL_PHASE 时不核对（六个非 SKILL_PHASE 场景逐一验证）`() {
        for (scene in Scene.entries) {
            if (scene == Scene.SKILL_PHASE) continue
            var calls = 0
            val gate = LineupGate { _, _ -> calls++; ResolveResult.Resolved(dummyAxis) }
            val outcome = gate.onFrame(dummyFrame, scene, dummyAxis)
            assertEquals("场景 $scene 不该核对", LineupGate.Outcome.Skip, outcome)
            assertEquals("场景 $scene 不该付一次核对的代价", 0, calls)
        }
    }

    @Test
    fun `Resolved 结果被包成 Rewritten`() {
        val resolved = dummyAxis.copy(name = "重写后的轴")
        val gate = LineupGate { _, _ -> ResolveResult.Resolved(resolved) }
        val outcome = gate.onFrame(dummyFrame, Scene.SKILL_PHASE, dummyAxis)
        assertTrue("实际 $outcome", outcome is LineupGate.Outcome.Rewritten)
        assertSame(resolved, (outcome as LineupGate.Outcome.Rewritten).axis)
    }

    @Test
    fun `Mismatch 结果被包成 Halted 且报文与 HaltReport 一致`() {
        val expected = listOf("光之高扬斯卡娅", "光之高扬斯卡娅", "E－火玛丽")
        val actual = listOf("太公望", "太公望", "布狄卡")
        val gate = LineupGate { _, _ -> ResolveResult.Mismatch(expected, actual) }
        val outcome = gate.onFrame(dummyFrame, Scene.SKILL_PHASE, dummyAxis)
        assertTrue("实际 $outcome", outcome is LineupGate.Outcome.Halted)
        assertEquals(
            HaltReport.formatLineupMismatch(expected, actual),
            (outcome as LineupGate.Outcome.Halted).report,
        )
    }

    @Test
    fun `Unresolvable 结果被包成 Unresolved 并带上槽号`() {
        val gate = LineupGate { _, _ -> ResolveResult.Unresolvable(listOf(2)) }
        val outcome = gate.onFrame(dummyFrame, Scene.SKILL_PHASE, dummyAxis)
        assertTrue("实际 $outcome", outcome is LineupGate.Outcome.Unresolved)
        assertEquals(listOf(2), (outcome as LineupGate.Outcome.Unresolved).unknownSlots)
    }

    @Test
    fun `核对过一次之后同一实例不再重跑`() {
        var calls = 0
        val gate = LineupGate { _, _ -> calls++; ResolveResult.Resolved(dummyAxis) }

        val first = gate.onFrame(dummyFrame, Scene.SKILL_PHASE, dummyAxis)
        assertTrue(first is LineupGate.Outcome.Rewritten)
        assertEquals(1, calls)

        val second = gate.onFrame(dummyFrame, Scene.SKILL_PHASE, dummyAxis)
        assertEquals(LineupGate.Outcome.Skip, second)
        assertEquals("核对过一次后不该再付一次核对的代价，更不该真的重新判定", 1, calls)
    }

    /**
     * C spec 决定 7：换人之后场上三人与轴声明必然对不上，预检**不得**重跑。
     * 序列：开打（核对一次）→ 面板打开 → 动画 → 回到 SKILL_PHASE 若干帧。
     */
    @Test
    fun `换人前核对过一次，换人之后回到 SKILL_PHASE 也不重跑`() {
        var calls = 0
        val gate = LineupGate { _, _ -> calls++; ResolveResult.Resolved(dummyAxis) }
        gate.onFrame(dummyFrame, Scene.SKILL_PHASE, dummyAxis)
        listOf(Scene.ORDER_CHANGE, Scene.ORDER_CHANGE, Scene.SKILL_PHASE, Scene.ANIMATING, Scene.ANIMATING,
            Scene.SKILL_PHASE, Scene.SKILL_PHASE, Scene.SKILL_PHASE).forEach { scene ->
            assertEquals(LineupGate.Outcome.Skip, gate.onFrame(dummyFrame, scene, dummyAxis))
        }
        assertEquals("换人前后合计只准核对一次", 1, calls)
    }
}
