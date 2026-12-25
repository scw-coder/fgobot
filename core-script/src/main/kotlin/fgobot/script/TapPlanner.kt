package fgobot.script

import fgobot.vision.CardSnapshot
import fgobot.vision.Roi
import fgobot.vision.Rois

/** 归一化点击坐标。 */
data class TapPoint(val nx: Float, val ny: Float)

/** 宝具占行动顺序，不占下排的命令卡位。 */
data class PlannedCard(val point: TapPoint, val commandSlot: Int?)

/**
 * `QueueStep` → 该点哪里。
 *
 * **这是 `:core-script` 里唯一在生产代码里 import `Rois` 的地方。**（`TapPlannerTest`
 * 也 import 了 `Rois`，那是 brief 示例测试里为了算期望值而引入的，测试代码不受
 * 这条约束限制。）`Rois.kt` 的类注释写着
 * 「任何模块都不得自行定义坐标常量——分散的坐标是换设备时最难排查的故障源」；
 * 把「坐标从哪来」收敛到一个文件，是同一条原则往上再走一层。
 */
object TapPlanner {

    private fun center(r: Roi) = TapPoint(r.x + r.w / 2, r.y + r.h / 2)

    /**
     * @param snapshot 选卡快照，只有 [QueueStep.TapCard] 用得上；其余步骤传 null 即可
     * @param picked 本回合已经点过的命令卡卡位（1..5）。引擎自己记，不问画面（spec §5.4）
     * @return `null` 表示这一步不需要点击（[QueueStep.TurnBoundary]、[QueueStep.CaptureReference]、
     *   [QueueStep.PeekCheck]——三者都在 `Engine.decide` 里单独摘出，不会走到 `tryTap`）
     *
     * ### `AxisAction.Pick` 分支怎么落到具体卡位
     *
     * 按卡位点直接用 `pick.slot`；按卡型/通配符挑卡则交给 `CardResolver`
     * 把「点一张 BUSTER」「随便点一张」翻译成具体卡位（1..5），找不到时
     * `CardResolver` 会抛 `CardNotFoundException`，`TapPlanner` 不吞掉它。
     */
    fun plan(step: QueueStep, snapshot: CardSnapshot?, picked: Set<Int>): TapPoint? = when (step) {
        is QueueStep.TapSkill -> center(Rois.servantSkill(step.servant, step.slot))
        is QueueStep.TapMasterExpand -> center(Rois.MASTER_BUTTON)
        is QueueStep.TapMasterSkill -> center(Rois.masterSkill(step.slot))
        is QueueStep.TapTarget -> center(Rois.targetBox(step.target))
        is QueueStep.TapAttack -> center(Rois.ANCHOR_ATTACK)
        is QueueStep.TapOrderCard -> center(Rois.orderCard(step.card))
        is QueueStep.TapOrderConfirm -> center(Rois.ORDER_CONFIRM_BUTTON)
        is QueueStep.TurnBoundary -> null
        // 子项目 E
        is QueueStep.TapPortrait -> center(Rois.servantPortrait(step.servant))
        is QueueStep.TapCloseDetail -> center(Rois.DETAIL_CLOSE)
        is QueueStep.TapBack -> center(Rois.ANCHOR_BACK)
        is QueueStep.CaptureReference, is QueueStep.PeekCheck -> null
        // 技能加速（E spec E6）：点早、点晚落在技能界面上都不打开任何界面的空地，见 Rois.SPEED_UP_TAP
        is QueueStep.TapSpeedUp -> center(Rois.SPEED_UP_TAP)
        is QueueStep.TapCard -> {
            val snap = checkNotNull(snapshot) { "点卡之前必须先有选卡快照（引擎的 NeedCards 环节）" }
            planCard(step, snap, picked).point
        }
    }

    internal fun planCard(step: QueueStep.TapCard, snapshot: CardSnapshot, picked: Set<Int>): PlannedCard =
        when (val pick = step.pick) {
            is AxisAction.PickNoble -> PlannedCard(center(Rois.nobleCard(pick.servant)), null)
            is AxisAction.Pick -> {
                val slot = CardResolver.resolve(pick, snapshot, picked)
                PlannedCard(center(Rois.commandCard(slot)), slot)
            }
            else -> error("TapCard 只能携带 Pick 或 PickNoble，实际是 $pick")
        }
}
