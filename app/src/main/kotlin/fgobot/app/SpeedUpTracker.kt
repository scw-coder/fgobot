package fgobot.app

import fgobot.script.Cursor
import fgobot.script.Phase
import fgobot.script.QueueStep
import fgobot.vision.Scene

internal class SpeedUpTracker(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 }) {

    /** 正在判的那个加速步的队列下标；-1 表示眼下没有。 */
    private var trackedIndex = -1
    private var seen = false
    private var probes = 0
    private var startedMs = 0L

    private var total = 0
    private var seenTotal = 0

    /**
     * 每帧在 `processor.onFrame` 之后调，只在它返回 `Continue` 时调。
     *
     * @param before 交给 `processor.onFrame` 的游标（这一帧开始时）。
     * @param after `Continue` 带回来的新游标。
     * @param indicatorVisible 演出帧左上角有没有「▶▶▶」。回到技能界面后不再付这笔搜索成本。
     * @return 某个加速步刚被越过时返回一行日志，否则 null。
     */
    fun onFrame(before: Cursor, after: Cursor, scene: Scene, indicatorVisible: () -> Boolean): String? {
        // Engine 可以在确认上一步的同一帧点击加速。用派发完成时刻起算，不能把这帧当作点击后的样本。
        if (after.current is QueueStep.TapSpeedUp && after.phase == Phase.SETTLING &&
            (before.index != after.index || before.phase == Phase.READY)
        ) {
            start(after.index)
            return null
        }
        val step = before.current as? QueueStep.TapSpeedUp ?: return null
        // 穷尽的 when、不写 else：Phase 加第四态时编译器会提醒这里也要想一想（同 Engine.decide 的做法）
        val tapped = when (before.phase) {
            Phase.READY -> false
            Phase.SETTLING, Phase.AWAITING -> true
        }
        if (!tapped) return null

        if (before.index != trackedIndex) start(before.index)
        if (!seen && scene == Scene.ANIMATING && probes < 3 && clockMs() - startedMs < 1_000L) {
            probes++
            seen = indicatorVisible()
        }
        if (after.index == before.index) return null

        total++
        if (seen) seenTotal++
        trackedIndex = -1
        // actionIndex 是 0-based，+1 与停机报告「回合 N 动作 M」同一口径（HaltReport）
        val where = "回合${step.origin.turnNo} 动作${step.origin.actionIndex + 1}"
        return "加速 $where：" + if (seen) "生效" else "未见标记"
    }

    private fun start(index: Int) {
        trackedIndex = index
        startedMs = clockMs()
        seen = false
        probes = 0
    }

    /** 收尾时打一行，生效率就是两个数之比。 */
    fun summary(): String = "技能加速 $total 次，见到标记 $seenTotal 次"
}
