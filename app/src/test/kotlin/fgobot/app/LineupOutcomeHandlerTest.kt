package fgobot.app

import fgobot.script.Axis
import fgobot.script.AxisAction
import fgobot.script.QueueStep
import fgobot.script.TurnSpec
import fgobot.vision.Frame
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LineupOutcomeHandlerTest {

    private val dummyFrame = Frame(1, 1, intArrayOf(0))
    private val dummyAxis = Axis("t", emptyList(), emptyList())

    private class Recorder {
        var haltReport: String? = null
        var haltFrame: Frame? = null
        var haltCalls = 0
        var toastText: String? = null
        var toastCalls = 0
    }

    private fun handlerWith(recorder: Recorder, running: AtomicBoolean = AtomicBoolean(true)) =
        LineupOutcomeHandler(
            running = running,
            onHalt = { report, frame -> recorder.haltCalls++; recorder.haltReport = report; recorder.haltFrame = frame },
            onToast = { text -> recorder.toastCalls++; recorder.toastText = text },
        ) to running

    @Test
    fun `Halted 真的置 running 为 false 并调用 onHalt`() {
        val recorder = Recorder()
        val (handler, running) = handlerWith(recorder)
        val outcome = LineupGate.Outcome.Halted("阵容与轴对不上，未执行任何点击。")

        val result = handler.handle(outcome, dummyAxis, dummyFrame)

        assertFalse("running 必须被置为 false，否则主循环不会停", running.get())
        assertEquals("onHalt 必须恰好被调用一次", 1, recorder.haltCalls)
        assertEquals(outcome.report, recorder.haltReport)
        assertSame(dummyFrame, recorder.haltFrame)
        assertEquals("onToast 不该在停机路径上被调", 0, recorder.toastCalls)
        assertTrue("实际 $result", result is LineupOutcomeHandler.Result.Halted)
        assertEquals(outcome.report, (result as LineupOutcomeHandler.Result.Halted).logMessage)
    }

    @Test
    fun `Rewritten 产出新轴与重新编译的游标，不触碰 running 或回调`() {
        val recorder = Recorder()
        val (handler, running) = handlerWith(recorder)
        val rewritten = dummyAxis.copy(name = "重写后的轴")

        val result = handler.handle(LineupGate.Outcome.Rewritten(rewritten), dummyAxis, dummyFrame)

        assertTrue("running 不该被停机路径之外的分支改动", running.get())
        assertEquals(0, recorder.haltCalls)
        assertEquals(0, recorder.toastCalls)
        assertTrue("实际 $result", result is LineupOutcomeHandler.Result.Continue)
        val c = result as LineupOutcomeHandler.Result.Continue
        assertSame(rewritten, c.axis)
        assertEquals("Cursor 必须非空——核对通过要重新编译", true, c.cursor != null)
    }

    /**
     * 子项目 E：核对通过后按重写过的轴**重新编译**游标，这次编译同样要带上「技能加速」开关。
     * 漏传的话 `compileAxis` 取默认的 false——开关开着、阵容又核对通过（绝大多数局走的就是这条路）时
     * 整局一个加速步都没有，不报错、不停机，只是悄悄变慢，日志里连「未见标记」都不会有。
     */
    @Test
    fun `开加速时重编译的游标含加速步`() {
        val rewritten = Axis(
            "t",
            emptyList(),
            listOf(TurnSpec(listOf(AxisAction.Skill(servant = 1, slot = 1), AxisAction.Attack))),
        )

        fun recompiled(speedUp: Boolean): List<QueueStep> {
            val handler = LineupOutcomeHandler(AtomicBoolean(true), { _, _ -> }, {}, speedUp = speedUp)
            val result = handler.handle(LineupGate.Outcome.Rewritten(rewritten), dummyAxis, dummyFrame)
            return (result as LineupOutcomeHandler.Result.Continue).cursor!!.steps
        }

        assertTrue("开着加速，重编译出的游标里要有加速步", recompiled(speedUp = true).any { it is QueueStep.TapSpeedUp })
        assertFalse("关着加速，一个加速步都不该有", recompiled(speedUp = false).any { it is QueueStep.TapSpeedUp })
    }

    @Test
    fun `Unresolved 真的调用 onToast 而不是 onStatus，且不停机`() {
        val recorder = Recorder()
        val (handler, running) = handlerWith(recorder)

        val result = handler.handle(LineupGate.Outcome.Unresolved(listOf(2)), dummyAxis, dummyFrame)

        assertTrue("Unresolvable 不该停机", running.get())
        assertEquals(0, recorder.haltCalls)
        assertEquals("onToast 必须恰好被调用一次", 1, recorder.toastCalls)
        assertEquals("名字认不出，按槽位跑", recorder.toastText)
        assertTrue("实际 $result", result is LineupOutcomeHandler.Result.Continue)
        val c = result as LineupOutcomeHandler.Result.Continue
        assertSame("轴不变", dummyAxis, c.axis)
        assertNull("游标不变", c.cursor)
    }

    @Test
    fun `Skip 什么副作用都不产生`() {
        val recorder = Recorder()
        val (handler, running) = handlerWith(recorder)

        val result = handler.handle(LineupGate.Outcome.Skip, dummyAxis, dummyFrame)

        assertTrue(running.get())
        assertEquals(0, recorder.haltCalls)
        assertEquals(0, recorder.toastCalls)
        assertTrue("实际 $result", result is LineupOutcomeHandler.Result.Continue)
        val c = result as LineupOutcomeHandler.Result.Continue
        assertNull(c.cursor)
        assertNull("Skip 不该有日志", c.logMessage)
    }
}
