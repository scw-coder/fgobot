package fgobot.script

import fgobot.vision.Rois
import fgobot.vision.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderChangeSequenceTest {

    private val FRAME = 100L

    /**
     * 静置（`max(300, 2×帧周期)` = 300ms）早就过完，又远未超时——这条链路上最短的
     * 超时是三个探针步的 5000ms，取 1000ms 稳稳落在两者之间。
     */
    private val ELAPSED = 1000L

    private fun axis() = AxisParser.parse(
        """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
           "turns":[{"actions":[{"op":"orderChange","field":1,"bench":1},{"op":"skill","servant":1,"slot":1},
             {"op":"attack"},{"op":"pick","slot":1},{"op":"pick","slot":2},{"op":"pick","slot":3}]}]}"""
    )

    private fun center(r: fgobot.vision.Roi) = TapPoint(r.x + r.w / 2, r.y + r.h / 2)

    /** 主循环 advanceOnProbe 做的事：探针为真时把 AWAITING 的游标推一步。这里手工模拟。 */
    private fun probeSatisfied(c: Cursor): Cursor {
        assertEquals(Phase.AWAITING, c.phase)
        assertTrue(expectationOf(c.current!!).expect is Expect.Probed)
        return c.copy(index = c.index + 1, phase = Phase.READY)
    }

    private fun tap(scene: Scene, c: Cursor, expected: TapPoint): Cursor {
        val d = Engine.decide(scene, 0, c, ELAPSED, FRAME)
        assertTrue("应当点击，实际 $d", d is Decision.Tap)
        assertEquals(expected, (d as Decision.Tap).point)
        return d.next
    }

    private fun waitOnly(scene: Scene, streak: Int, c: Cursor): Cursor {
        val d = Engine.decide(scene, streak, c, ELAPSED, FRAME)
        assertEquals("场景 $scene 静止 $streak 帧时必须原地等", Decision.Wait(c.copy(phase = Phase.AWAITING)), d)
        return (d as Decision.Wait).next
    }

    /** 把游标驱动到「进行更替」刚点完的那一刻。 */
    private fun afterConfirmTap(): Cursor {
        var c = Cursor(compileAxis(axis()))
        c = tap(Scene.SKILL_PHASE, c, center(Rois.MASTER_BUTTON))                 // 展开御主菜单
        c = waitOnly(Scene.SKILL_PHASE, 3, c)                                      // Probed：引擎只会等
        c = probeSatisfied(c)                                                      // 主循环补判：菜单已展开
        c = tap(Scene.SKILL_PHASE, c, center(Rois.masterSkill(3)))                 // 御主技能 3
        // 面板出现：EnterScene(ORDER_CHANGE) 满足，同一帧内直接点换下卡（先发 1）
        c = tap(Scene.ORDER_CHANGE, c, center(Rois.orderCard(1)))
        c = waitOnly(Scene.ORDER_CHANGE, 3, c)
        c = probeSatisfied(c)                                                      // 选取标记出现
        c = tap(Scene.ORDER_CHANGE, c, center(Rois.orderCard(4)))                  // 候补 1
        c = waitOnly(Scene.ORDER_CHANGE, 3, c)
        c = probeSatisfied(c)                                                      // 按钮变亮
        c = tap(Scene.ORDER_CHANGE, c, center(Rois.ORDER_CONFIRM_BUTTON))          // 进行更替
        assertEquals(Phase.SETTLING, c.phase)
        return c
    }

    @Test
    fun `真机序列回放：危险窗口与动画尾段都不发下一枪`() {
        var c = afterConfirmTap()
        c = waitOnly(Scene.SKILL_PHASE, 0, c)                       // +150ms：post_00，diff 65.94
        repeat(16) { c = waitOnly(Scene.ANIMATING, 0, c) }          // 换人动画
        repeat(3) { c = waitOnly(Scene.SKILL_PHASE, 0, c) }         // 攻击按钮回来了，画面仍在动
        c = waitOnly(Scene.SKILL_PHASE, 1, c)
        c = waitOnly(Scene.SKILL_PHASE, 2, c)
        // 第三个静止帧：推进并在同一帧点出从者 1 技能 1
        val d = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, c, ELAPSED, FRAME)
        assertTrue("稳定够帧数后应当点下一枪，实际 $d", d is Decision.Tap)
        assertEquals(center(Rois.servantSkill(1, 1)), (d as Decision.Tap).point)
    }

    @Test
    fun `进行更替之后画面一直在动则按 10 秒超时停机`() {
        val c = afterConfirmTap().copy(phase = Phase.AWAITING)
        val still = Engine.decide(Scene.SKILL_PHASE, 0, c, 9_999L, FRAME)
        assertTrue(still is Decision.Wait)
        val halt = Engine.decide(Scene.SKILL_PHASE, 0, c, 10_000L, FRAME)
        assertTrue("应当停机，实际 $halt", halt is Decision.Halt)
        assertTrue((halt as Decision.Halt).reason.actual.contains("画面一直在动"))
    }

    /** C1 守卫：面板还没出现（场景仍是 SKILL_PHASE）时，换下卡那一步绝不能点。 */
    @Test
    fun `面板未出现时不点面板上的卡`() {
        val c = Cursor(compileAxis(axis()), index = 2)   // TapOrderCard(1)，READY
        val d = Engine.decide(Scene.SKILL_PHASE, 3, c, ELAPSED, FRAME)
        assertEquals(Decision.Wait(c), d)
    }
}
