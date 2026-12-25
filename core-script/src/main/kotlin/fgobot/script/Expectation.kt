package fgobot.script

import fgobot.vision.BattleConfig
import fgobot.vision.Scene

/**
 * 引擎自己判不了、要主循环拿像素补的判据（C spec 决定 4）。
 *
 * `Engine` 是不碰像素的纯函数，只认 `Scene`；但有些「点完之后应当发生的事」
 * 在场景上没有区别（御主二级菜单展开前后都是 SKILL_PHASE；换人面板上选了一张卡
 * 前后都是 ORDER_CHANGE）。这些期待在 `Engine.settle` 里恒为不满足，由
 * `app` 的 `advanceOnProbe` 在 AWAITING 相位调识别层补判。
 */
sealed interface Probe {
    /** 御主技能二级菜单已展开（`MasterMenuState.isExpanded`）。 */
    data object MasterMenuExpanded : Probe

    /** 换人面板第 [card] 张卡（1..3 先发、4..6 候补）上方出现「选取」标记（`OrderChangePanel.isCardSelected`）。 */
    data class OrderCardSelected(val card: Int) : Probe

    /** 换人面板「进行更替」按钮已由灰变亮（`OrderChangePanel.isConfirmEnabled`）。 */
    data object OrderConfirmEnabled : Probe
}

/** 一步点击之后，画面应当发生什么。 */
sealed interface Expect {
    data class LeaveScene(val scene: Scene) : Expect
    data class EnterScene(val scene: Scene) : Expect

    data class EnterSceneStable(val scene: Scene, val minStableFrames: Int) : Expect

    /**
     * 场景之外的像素判据，见 [Probe]。引擎恒判不满足，主循环在 AWAITING 相位补判。
     * 不叫 `Probe` 是为了不与 [fgobot.script.Probe] 撞名。
     */
    data class Probed(val probe: Probe) : Expect

    /** 无期待，静置后直接推进。目前只有选卡的前两张（spec §5.3）。 */
    data object None : Expect
}

data class Expectation(val expect: Expect, val timeoutMs: Long)

val SETTLE_MIN_MS get() = BattleConfig.current.timing.settleMs

val MIN_STABLE_FRAMES get() = BattleConfig.current.vision.stableFrames

private val actionTimeoutMs get() = BattleConfig.current.timing.actionTimeoutMs

fun expectationOf(step: QueueStep): Expectation = when (step) {
    is QueueStep.TapSkill ->
        if (step.hasTarget) Expectation(Expect.EnterScene(Scene.TARGET_SELECT), actionTimeoutMs)
        else Expectation(Expect.LeaveScene(Scene.SKILL_PHASE), actionTimeoutMs)

    is QueueStep.TapMasterSkill -> when {
        // 子项目 C：这一下打开的是换人面板，场景会从 SKILL_PHASE 变成 ORDER_CHANGE
        step.opensOrderChange -> Expectation(Expect.EnterScene(Scene.ORDER_CHANGE), actionTimeoutMs)
        step.hasTarget -> Expectation(Expect.EnterScene(Scene.TARGET_SELECT), actionTimeoutMs)
        else -> Expectation(Expect.LeaveScene(Scene.SKILL_PHASE), actionTimeoutMs)
    }

    is QueueStep.TapMasterExpand -> Expectation(Expect.Probed(Probe.MasterMenuExpanded), 5000L)
    is QueueStep.TapTarget ->
        if (step.followedBySpeedUp) Expectation(Expect.LeaveScene(Scene.TARGET_SELECT), actionTimeoutMs)
        else Expectation(Expect.EnterSceneStable(Scene.SKILL_PHASE, MIN_STABLE_FRAMES), actionTimeoutMs)
    is QueueStep.TapAttack ->
        Expectation(Expect.EnterSceneStable(Scene.CARD_SELECT, MIN_STABLE_FRAMES), actionTimeoutMs)

    // 前两张没有独立期待：点中一张卡的唯一视觉反馈是它飞出去并打上「行动一」
    // 徽标，而 spec §5.4 已论证不做这个判定（每帧重读卡回到 117ms，且徽标那
    // 一帧抓在飞行途中）。三张合起来只有一个期待。某张点空了会在第三张的超时
    // 上暴露——能发现，只是报不出是哪一张。**这是已知代价，不是缺陷。**
    is QueueStep.TapCard ->
        if (step.ordinal < 3) Expectation(Expect.None, 0L)
        else Expectation(Expect.LeaveScene(Scene.CARD_SELECT), BattleConfig.current.timing.cardExitTimeoutMs)

    // 子项目 C。换下卡看该卡上方的「选取」标记；换上卡看「进行更替」亮没亮——
    // 按钮变亮蕴含两张都选中，也是下一步点击的前置条件（C spec 决定 2）。
    is QueueStep.TapOrderCard ->
        if (step.card <= 3) Expectation(Expect.Probed(Probe.OrderCardSelected(step.card)), 5000L)
        else Expectation(Expect.Probed(Probe.OrderConfirmEnabled), 5000L)

    is QueueStep.TapOrderConfirm ->
        Expectation(Expect.EnterSceneStable(Scene.SKILL_PHASE, MIN_STABLE_FRAMES), 10_000L)

    is QueueStep.TurnBoundary -> Expectation(Expect.EnterScene(Scene.SKILL_PHASE), 120_000L)

    // ---- 子项目 E（E spec E2、E4）。超时默认 8000，与上面绝大多数条目同值，同样不要为了跑得快调小 ----

    is QueueStep.TapPortrait ->
        Expectation(Expect.EnterSceneStable(Scene.SERVANT_DETAIL, MIN_STABLE_FRAMES), actionTimeoutMs)

    // 不点击、在 Engine.decide 里单独摘出，期待本身用不上；8000 只给主循环的卡死守卫
    // （isStuckBeforeTap：READY 下场景迟迟不对）当上限。
    is QueueStep.CaptureReference -> Expectation(Expect.None, actionTimeoutMs)

    is QueueStep.TapCloseDetail ->
        Expectation(Expect.EnterSceneStable(Scene.SKILL_PHASE, MIN_STABLE_FRAMES), actionTimeoutMs)

    // 同 CaptureReference：不点击、单独摘出，8000 只给卡死守卫用。
    is QueueStep.PeekCheck -> Expectation(Expect.None, actionTimeoutMs)

    // 点「返回」之后回技能界面且画面静下来，才接着放技能（或在先看牌落空时停机）。
    is QueueStep.TapBack ->
        Expectation(Expect.EnterSceneStable(Scene.SKILL_PHASE, MIN_STABLE_FRAMES), actionTimeoutMs)

    is QueueStep.TapSpeedUp ->
        Expectation(Expect.EnterSceneStable(Scene.SKILL_PHASE, MIN_STABLE_FRAMES), actionTimeoutMs)
}
