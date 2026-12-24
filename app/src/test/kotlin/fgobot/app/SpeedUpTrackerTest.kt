package fgobot.app

import fgobot.script.Cursor
import fgobot.script.Phase
import fgobot.script.QueueStep
import fgobot.script.StepOrigin
import fgobot.vision.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeedUpTrackerTest {

    /**
     * 回合 2 的动作 4、动作 5 各是一条无目标技能，各跟一步加速——下标 1 和 3。
     * origin 的 actionIndex 是 0-based，日志里要 +1（与停机报告同一口径）。
     */
    private val steps = listOf<QueueStep>(
        QueueStep.TapSkill(servant = 1, slot = 2, hasTarget = false, origin = StepOrigin(2, 3)),
        QueueStep.TapSpeedUp(StepOrigin(2, 3)),
        QueueStep.TapSkill(servant = 2, slot = 1, hasTarget = false, origin = StepOrigin(2, 4)),
        QueueStep.TapSpeedUp(StepOrigin(2, 4)),
        QueueStep.TapAttack(StepOrigin(2, 5)),
    )

    private fun at(index: Int, phase: Phase) = Cursor(steps = steps, index = index, phase = phase)

    private var probeCalls = 0
    private fun probe(visible: Boolean): () -> Boolean = { probeCalls++; visible }

    @Test
    fun `漏掉标记不在技能阶段继续搜索且下一步重新计数`() {
        var now = 100L
        val tracker = SpeedUpTracker { now }
        val waiting = at(1, Phase.AWAITING)
        tracker.onFrame(at(0, Phase.AWAITING), at(1, Phase.SETTLING), Scene.ANIMATING, probe(true))
        assertEquals("派发当帧不查", 0, probeCalls)
        repeat(2) {
            now += 380L
            tracker.onFrame(waiting, waiting, Scene.ANIMATING, probe(false))
        }
        repeat(65) {
            tracker.onFrame(waiting, waiting, Scene.SKILL_PHASE, probe(true))
            now += 100L
        }
        assertEquals(2, probeCalls)
        assertEquals("加速 回合2 动作4：未见标记",
            tracker.onFrame(waiting, at(2, Phase.SETTLING), Scene.SKILL_PHASE, probe(true)))
        tracker.onFrame(at(2, Phase.AWAITING), at(3, Phase.SETTLING), Scene.ANIMATING, probe(false))
        tracker.onFrame(at(3, Phase.SETTLING), at(3, Phase.AWAITING), Scene.ANIMATING, probe(true))
        assertEquals(3, probeCalls)
    }

    @Test
    fun `每步只查首秒且至多三次`() {
        var now = 0L
        val tracker = SpeedUpTracker { now }
        val waiting = at(1, Phase.AWAITING)
        repeat(8) {
            tracker.onFrame(waiting, waiting, Scene.ANIMATING, probe(false))
            now += 100L
        }
        assertEquals(3, probeCalls)
        tracker.onFrame(at(2, Phase.AWAITING), at(3, Phase.SETTLING), Scene.ANIMATING, probe(false))
        now += 1_000L
        tracker.onFrame(at(3, Phase.SETTLING), at(3, Phase.AWAITING), Scene.ANIMATING, probe(true))
        assertEquals(3, probeCalls)
    }

    @Test
    fun `见到标记记为生效`() {
        val t = SpeedUpTracker()
        assertNull(t.onFrame(at(1, Phase.SETTLING), at(1, Phase.SETTLING), Scene.ANIMATING, probe(false)))
        assertNull(t.onFrame(at(1, Phase.AWAITING), at(1, Phase.AWAITING), Scene.ANIMATING, probe(true)))
        assertEquals("加速 回合2 动作4：生效", t.onFrame(at(1, Phase.AWAITING), at(2, Phase.READY), Scene.ANIMATING, probe(false)))
        assertEquals("技能加速 1 次，见到标记 1 次", t.summary())
    }

    @Test
    fun `始终没见到记为未见标记`() {
        val t = SpeedUpTracker()
        assertNull(t.onFrame(at(1, Phase.SETTLING), at(1, Phase.SETTLING), Scene.ANIMATING, probe(false)))
        assertNull(t.onFrame(at(1, Phase.AWAITING), at(1, Phase.AWAITING), Scene.ANIMATING, probe(false)))
        assertEquals("加速 回合2 动作4：未见标记", t.onFrame(at(1, Phase.AWAITING), at(2, Phase.READY), Scene.ANIMATING, probe(false)))
        assertEquals("技能加速 1 次，见到标记 0 次", t.summary())
    }

    /** 加速不生效时演出要 3.2~3.6 s 才放完；见到之后还每帧判，就是白付这段时间里每帧的探针钱。 */
    @Test
    fun `见到后不再调探针`() {
        val t = SpeedUpTracker()
        t.onFrame(at(1, Phase.SETTLING), at(1, Phase.AWAITING), Scene.ANIMATING, probe(true))
        assertEquals(1, probeCalls)
        t.onFrame(at(1, Phase.AWAITING), at(1, Phase.AWAITING), Scene.ANIMATING, probe(true))
        t.onFrame(at(1, Phase.AWAITING), at(1, Phase.AWAITING), Scene.ANIMATING, probe(true))
        assertEquals("见到之后这一步不该再判", 1, probeCalls)
        assertEquals("加速 回合2 动作4：生效", t.onFrame(at(1, Phase.AWAITING), at(2, Phase.READY), Scene.ANIMATING, probe(true)))
        assertEquals("越过这一步的那一帧也不该再判", 1, probeCalls)
    }

    @Test
    fun `不在加速步上不调探针`() {
        val t = SpeedUpTracker()
        assertNull(t.onFrame(at(0, Phase.SETTLING), at(0, Phase.AWAITING), Scene.ANIMATING, probe(true)))
        assertNull("越过的是技能那一步，不是加速步，不记", t.onFrame(at(0, Phase.AWAITING), at(1, Phase.READY), Scene.ANIMATING, probe(true)))
        assertEquals(0, probeCalls)
        assertEquals("技能加速 0 次，见到标记 0 次", t.summary())
    }

    /**
     * 加速步 READY 的那一帧正是点它的那一帧——那一帧是在点击**之前**截的，标记不可能是这一下点出来的。
     * 判它只会白付钱，或者把上一次加速残留的标记算到这一次头上。
     */
    @Test
    fun `加速步还没点时不调探针`() {
        val t = SpeedUpTracker()
        assertNull(t.onFrame(at(1, Phase.READY), at(1, Phase.SETTLING), Scene.ANIMATING, probe(true)))
        assertEquals(0, probeCalls)
    }

    /** 「见到了」是**这一步**的状态：上一步见到了，下一步要重新判，否则生效率被抬成 100%。 */
    @Test
    fun `每个加速步各判各的`() {
        val t = SpeedUpTracker()
        t.onFrame(at(1, Phase.SETTLING), at(1, Phase.SETTLING), Scene.ANIMATING, probe(true))
        assertEquals("加速 回合2 动作4：生效", t.onFrame(at(1, Phase.AWAITING), at(2, Phase.READY), Scene.ANIMATING, probe(true)))

        t.onFrame(at(3, Phase.SETTLING), at(3, Phase.SETTLING), Scene.ANIMATING, probe(false))
        assertEquals("第二个加速步要重新判", 2, probeCalls)
        assertEquals("加速 回合2 动作5：未见标记", t.onFrame(at(3, Phase.AWAITING), at(4, Phase.READY), Scene.ANIMATING, probe(false)))
        assertEquals("技能加速 2 次，见到标记 1 次", t.summary())
    }
}
