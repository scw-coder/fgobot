package fgobot.app

import fgobot.script.AxisAction
import fgobot.script.Phase
import fgobot.script.PickType
import fgobot.script.QueueStep
import fgobot.script.expectationOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StuckGuardTest {

    private val skill = QueueStep.TapSkill(1, 2, hasTarget = false)      // 期待表 8000ms
    private val expand = QueueStep.TapMasterExpand()                     // 期待表 5000ms
    private val thirdCard = QueueStep.TapCard(AxisAction.Pick(type = PickType.ANY), ordinal = 3) // 10000ms
    private val firstCard = QueueStep.TapCard(AxisAction.Pick(type = PickType.ANY), ordinal = 1) // 0ms（!）
    private val boundary = QueueStep.TurnBoundary(turnNo = 1)            // 120000ms（R38）

    // ---- StuckGuard：计时基准 ------------------------------------------------

    @Test
    fun `同一步上停留时长按传入时钟累加`() {
        val guard = StuckGuard()
        assertEquals(0L, guard.elapsedAt(index = 0, nowMs = 1_000L))
        assertEquals(100L, guard.elapsedAt(index = 0, nowMs = 1_100L))
        assertEquals(8_000L, guard.elapsedAt(index = 0, nowMs = 9_000L))
    }

    /** 游标一推进就重新计时——否则第二步会继承第一步等过的时间，早早误停机。 */
    @Test
    fun `index 变化时重新计时`() {
        val guard = StuckGuard()
        guard.elapsedAt(index = 0, nowMs = 1_000L)
        assertEquals(7_000L, guard.elapsedAt(index = 0, nowMs = 8_000L))
        assertEquals(0L, guard.elapsedAt(index = 1, nowMs = 8_000L))
        assertEquals(100L, guard.elapsedAt(index = 1, nowMs = 8_100L))
    }

    /**
     * 第一次询问就得是 0，不能是 `nowMs - 0`。
     *
     * 这一条守的是"基准没初始化"这个具体错法：`System.nanoTime()/1e6` 是个几十万
     * 到几千万的大数，忘了在首次询问时打基准的话，第一帧算出来的停留时长就直接
     * 超过任何超时——启动即停机，而且症状看起来像"识别全错"。
     */
    @Test
    fun `首次询问的停留时长为零`() {
        assertEquals(0L, StuckGuard().elapsedAt(index = 0, nowMs = 987_654_321L))
    }

    @Test
    fun `reset 之后同一个 index 也重新计时`() {
        val guard = StuckGuard()
        guard.elapsedAt(index = 0, nowMs = 1_000L)
        assertEquals(5_000L, guard.elapsedAt(index = 0, nowMs = 6_000L))
        guard.reset()
        assertEquals(0L, guard.elapsedAt(index = 0, nowMs = 6_000L))
    }

    // ---- isStuckBeforeTap：判据 ---------------------------------------------

    @Test
    fun `READY 下停留达到期待表超时即判定卡死`() {
        assertFalse(isStuckBeforeTap(Phase.READY, skill, 7_999L))
        assertTrue(isStuckBeforeTap(Phase.READY, skill, 8_000L))
        assertTrue(isStuckBeforeTap(Phase.READY, skill, 20_000L))
    }

    /** 超时值要真的跟着这一步的期待表走，不是所有步共用一个常数。 */
    @Test
    fun `不同步用各自的超时值`() {
        assertFalse(isStuckBeforeTap(Phase.READY, thirdCard, 9_999L))
        assertTrue(isStuckBeforeTap(Phase.READY, thirdCard, 10_000L))
        // 交叉验证：第三张卡的 10s 上限下，8s 还不算卡死，而技能那一步 8s 就算了
        assertFalse(isStuckBeforeTap(Phase.READY, thirdCard, 8_000L))
        assertTrue(isStuckBeforeTap(Phase.READY, skill, 8_000L))
    }

    /**
     * 点击之后的超时归 `Engine.settle()`（它有 `elapsedSinceTapMs` 这个正确基准）。
     * 这里再判一次会两套时钟打架，还会把"点完没反应"误报成"场景不对"。
     */
    @Test
    fun `已经点过的相位一律不由本判据停机`() {
        assertFalse(isStuckBeforeTap(Phase.SETTLING, skill, Long.MAX_VALUE / 2))
        assertFalse(isStuckBeforeTap(Phase.AWAITING, skill, Long.MAX_VALUE / 2))
    }

    /**
     * **R27 的核心一条**：回合边界的宽限极大，而且完全从期待表流下来。
     *
     * 宝具演出 + 波次转场可以很长，所以 60 秒仍然不算卡死。判据里不该有任何针对
     * `TurnBoundary` 的特判——`coerceAtLeast` 只抬低于下限的那些格，回合边界的
     * 120 秒是原样穿过来的（`expectationOf` 改了这里就跟着改，反之亦然）。
     */
    @Test
    fun `回合边界的宽限来自期待表而不是特判`() {
        assertEquals(120_000L, expectationOf(boundary).timeoutMs)
        assertFalse(isStuckBeforeTap(Phase.READY, boundary, 60_000L))
        assertFalse(isStuckBeforeTap(Phase.READY, boundary, 119_999L))
    }

    /**
     * **R38**：回合边界不是无上限——卡满 120 秒要停机报警。
     *
     * 这一条守的是「点不动就停机报警」在回合边界上也成立。R38 之前
     * `expectationOf(TurnBoundary).timeoutMs` 是 `Long.MAX_VALUE`，
     * `stuckMs >= Long.MAX_VALUE` 恒 false，这条路径上一层兜底都没有：
     * `SceneDetector` 的兜底桶 `ANIMATING`（掉线弹窗 / 御主等级提升 / 好友申请 /
     * 系统吐司都落进来）只要出现在回合边界那一刻，引擎就永远等下去，
     * 不点、不停机、不报警、不落盘。
     *
     * 把上限改回 `Long.MAX_VALUE`（或任何 > 120000 的值）会让本条变红。
     */
    @Test
    fun `回合边界卡满上限之后照样停机`() {
        assertTrue("回合边界卡满 120 秒必须停机，否则是无声挂死", isStuckBeforeTap(Phase.READY, boundary, 120_000L))
        assertTrue(isStuckBeforeTap(Phase.READY, boundary, 300_000L))
        // 但仍然只在开工前这一侧判：点完之后的超时是 Engine.settle() 的活。
        assertFalse(isStuckBeforeTap(Phase.SETTLING, boundary, 300_000L))
        assertFalse(isStuckBeforeTap(Phase.AWAITING, boundary, 300_000L))
    }

    /**
     * 选卡前两张的 `timeoutMs` 是 **0**，直接拿来当开工前上限会当场误停机。
     *
     * 那个 0 是给 `Engine.settle()` 用的，而 `Expect.None` 在 `settle()` 里恒
     * `satisfied = true`、超时分支走不到，所以 0 在那边无害。搬到开工前这一侧
     * 就变成"游标一推进到第一张卡、`elapsed = 0 >= 0` 立刻成立"：选卡途中只要有
     * 任意一帧被识别成 `ANIMATING`（点卡时卡牌飞出正是如此）就误停机。
     * [PRE_TAP_TIMEOUT_FLOOR_MS] 就是为这一条存在的。
     */
    @Test
    fun `选卡前两张的零超时被下限抬起来`() {
        assertEquals(0L, expectationOf(firstCard).timeoutMs)
        assertFalse("刚推进到第一张卡就停机是误停机", isStuckBeforeTap(Phase.READY, firstCard, 0L))
        assertFalse(isStuckBeforeTap(Phase.READY, firstCard, 3_000L))
        assertFalse(isStuckBeforeTap(Phase.READY, firstCard, PRE_TAP_TIMEOUT_FLOOR_MS - 1))
        // 但真卡住了还是要停：下限是抬起来，不是关掉
        assertTrue(isStuckBeforeTap(Phase.READY, firstCard, PRE_TAP_TIMEOUT_FLOOR_MS))
    }

    @Test
    fun `开工前超时下限远高于一帧的量级`() {
        assertTrue("下限 $PRE_TAP_TIMEOUT_FLOOR_MS 太小，几帧误分类就会误停机", PRE_TAP_TIMEOUT_FLOOR_MS >= 3_000L)
    }

    /** 下限只抬低于它的，不该把 10s 的第三张卡压回 8s。 */
    @Test
    fun `下限不压低本来就更宽松的超时`() {
        assertFalse(isStuckBeforeTap(Phase.READY, thirdCard, PRE_TAP_TIMEOUT_FLOOR_MS))
        assertEquals(5_000L, expectationOf(expand).timeoutMs)
        assertFalse("展开菜单的开工前上限被下限抬到 8s", isStuckBeforeTap(Phase.READY, expand, 7_999L))
        assertTrue(isStuckBeforeTap(Phase.READY, expand, PRE_TAP_TIMEOUT_FLOOR_MS))
    }
}
