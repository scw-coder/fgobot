package fgobot.script

import fgobot.vision.BattleConfig
import fgobot.vision.CardSnapshot
import fgobot.vision.Scene
import kotlin.math.max

/** 引擎在队列里的位置与随身状态。**不可变**，每次推进返回新实例。 */
data class Cursor(
    val steps: List<QueueStep>,
    val index: Int = 0,
    val phase: Phase = Phase.READY,
    /** 本回合的选卡快照。进入下一回合时清空。 */
    val snapshot: CardSnapshot? = null,
    /** 本回合已点过的命令卡卡位。引擎自己记，不问画面（spec §5.4）。 */
    val picked: Set<Int> = emptySet(),
    val turnNo: Int = 1,
    /** 连续 UNKNOWN 帧数。一帧可识别就清零。 */
    val unknownStreak: Int = 0,

    val pendingHalt: HaltReason? = null,
    /** 本手牌已排好但未派发的点击。只在连续选卡时有效。 */
    val pendingCards: List<PlannedCard> = emptyList(),
) {
    val current: QueueStep? get() = steps.getOrNull(index)
    val finished: Boolean get() = index >= steps.size
}

enum class Phase {
    /** 还没点，等场景合适就点。 */
    READY,
    /** 刚点完，静置中，不核对期待。 */
    SETTLING,
    /** 静置过了，正在核对期待。 */
    AWAITING,
}

data class HaltReason(
    val stepIndex: Int,
    val step: QueueStep,
    val origin: StepOrigin,
    val expected: String,
    val actual: String,
)

sealed interface Decision {
    /** 发出一次点击，并把游标推到 [next]。 */
    data class Tap(val point: TapPoint, val next: Cursor) : Decision
    /** 需要这一帧的选卡快照。主循环读完后 `next.copy(snapshot = …)` 再喂回来。 */
    data class NeedCards(val next: Cursor) : Decision
    /**
     * 这一帧是第 [servant] 个从者已打开、已静止的状态窗，请主循环截参考图（子项目 E，E spec E2）。
     * [next] 已越过 [QueueStep.CaptureReference]；截到了就用它继续，截不到由主循环停机。
     * 参考图本身存在主循环（app）里，不进游标——与 [NeedCards] 同一种「要像素就交还」的机制。
     */
    data class NeedReference(val servant: Int, val next: Cursor) : Decision
    /** 什么都不做，等下一帧。 */
    data class Wait(val next: Cursor) : Decision
    data class Halt(val reason: HaltReason) : Decision
    data object Done : Decision
}

object Engine {

    /** 总 spec §7：连续 30 帧无法识别即报错（约 3 秒）。 */
    const val UNKNOWN_LIMIT = 30

    val SPEED_UP_SCENES: Set<Scene> = setOf(Scene.SKILL_PHASE, Scene.ANIMATING, Scene.WAVE_TRANSITION)

    /**
     * @param stableStreak 到这一帧为止，画面**连续**被判为静止的帧数（0 表示这一帧在动）。
     *   由调用方数好再传进来——`Engine` 不碰像素。判据见 `fgobot.vision.FrameStability`。
     */
    fun decide(
        scene: Scene,
        stableStreak: Int,
        cursor: Cursor,
        elapsedSinceTapMs: Long,
        framePeriodMs: Long,
    ): Decision {
        if (cursor.finished) return Decision.Done

        val firstStep = cursor.current!!

        // 战斗提前结束是正常收尾，不是失败（spec §5.6）。放在最前面判，
        // 因为它优先于任何期待——轴还没跑完但敌人已经全灭是常事。
        if (scene == Scene.BATTLE_END) {
            return Decision.Halt(
                HaltReason(
                    cursor.index, firstStep, firstStep.origin,
                    expected = describeExpect(expectationOf(firstStep).expect),
                    // +1：面向人的文案一律 1-based（R7），index 本身是内部 0-based 下标。
                    actual = "战斗结束（BATTLE_END），轴执行到第 ${cursor.turnNo} 回合第 ${cursor.index + 1} 步",
                )
            )
        }

        if (scene == Scene.UNKNOWN) {
            val streak = cursor.unknownStreak + 1
            return if (streak >= UNKNOWN_LIMIT) {
                Decision.Halt(
                    HaltReason(
                        cursor.index, firstStep, firstStep.origin,
                        expected = describeExpect(expectationOf(firstStep).expect),
                        actual = withPendingPeek("连续 $UNKNOWN_LIMIT 帧无法识别场景。可能有未知弹窗遮挡", cursor),
                    )
                )
            } else {
                Decision.Wait(cursor.copy(unknownStreak = streak, pendingCards = emptyList()))
            }
        }

        // 同一帧里可能要连续跨过好几个「期待已经满足、只是还没来得及推进」的步骤——
        // 典型例子是选卡后两张：它们的期待是 Expect.None，一旦静置过了就永远
        // "已满足"，调用方却只喂了这一帧的场景一次。如果每确认一步就老老实实
        // 交还控制权（返回 Wait），调用方得再喂好几遍同一帧才能把这几步问完，
        // 而离线驱动测试（spec §10）每次只递进一个场景，等不到"同一帧再问一遍"。
        // 所以这里用循环:把能在本帧内确定下来的步骤都走掉，直到遇到一个真正
        // 必须交还控制权的点——要真点一下、要真读一次卡、还没到点、或者停机——
        // 才返回。循环必然终止：每次继续都让 c.index 严格增大，步数有限。
        var c = if (cursor.unknownStreak == 0) cursor else cursor.copy(unknownStreak = 0)
        if (c.pendingCards.isNotEmpty() && scene != Scene.CARD_SELECT && scene != Scene.ANIMATING) {
            c = c.copy(pendingCards = emptyList())
        }
        while (true) {
            if (c.finished) return Decision.Done
            val step = c.current!!

            // TurnBoundary 不点击，只等场景回到 SKILL_PHASE。单独摘出来（而不是
            // 塞进 tryTap）是因为它没有物理点击、TapPlanner.plan 对它返回 null，
            // 语义上跟"点一下再等确认"完全不是一回事。
            //
            // 这里的推进条件 `scene == Scene.SKILL_PHASE` 跟 expectationOf(TurnBoundary)
            // 给出的 EnterScene(SKILL_PHASE) 是同一份知识，但**刻意不复用**
            // expectationOf/settle()：TurnBoundary 不经过 tryTap，没有"点击→静置"
            // 这一步，直接比对场景就够，硬套 settle() 反而要为它编造一个假的
            // SETTLING/AWAITING 相位转换。两处独立硬编码，谁改都要记得改另一处。
            //
            // 满足条件之后 return（不是 continue）：这是有意收窄的爆炸半径
            // （C2，spec §4.3）。一帧如果被误分类，最多让引擎以为"该跨回合了"，
            // 绝不能在同一帧内紧接着又把下一回合第一步也点掉——第三张卡的期待是
            // LeaveScene(CARD_SELECT)，任何非 CARD_SELECT 场景都算满足，包含误判
            // 出来的 SKILL_PHASE；如果这里继续用 continue，选卡期间一帧误判就可能
            // 直接点穿到下一回合的技能。多花的这一帧（约 100ms）换来的是"一帧最多
            // 跨过一个回合边界，绝不会在同一帧里再发点击"，在"不追求速度、
            // 允许容差"的前提下这个代价可以忽略。
            //
            // 引擎这一层对 TurnBoundary **没有任何超时**：不满足就 Wait，一直 Wait。
            // 早先这里写着"真的卡死由主循环的时钟兜底"——那是**假的**：主循环的
            // `isStuckBeforeTap` 用的正是 expectationOf(step).timeoutMs，而
            // TurnBoundary 那一格当时是 Long.MAX_VALUE，恒不成立，等于把它排除在外。
            // 一个不存在的兜底承诺比没有注释更危险，所以如实写在这里。
            //
            // 现在的真实兜底在**期待表**里：R38 把 TurnBoundary 的 timeoutMs 从
            // Long.MAX_VALUE 改成 120_000L（理由见 Expectation.kt），主循环据此
            // 在回合边界上卡满 120 秒才停机。豁免与上限都完全从期待表流下来，
            // 这一层仍然一行时钟都没有。
            if (step is QueueStep.TurnBoundary) {
                if (scene == Scene.SKILL_PHASE) {
                    return Decision.Wait(
                        c.copy(
                            index = c.index + 1,
                            turnNo = step.turnNo + 1,
                            snapshot = null,       // 新回合重新读卡
                            picked = emptySet(),
                            pendingCards = emptyList(),
                            phase = Phase.READY,
                        )
                    )
                }
                return Decision.Wait(c)
            }

            // 子项目 E 的两种不点击的步，与上面 TurnBoundary 同理单独摘出：没有物理点击、
            // TapPlanner.plan 返回 null，不经 tryTap（真走进去会被那里的 error 炸掉）。
            // 守卫用 requiredScene(step)，与卡死报文（stuckReason）说的「在等哪个场景」是同一份知识。
            //
            // CaptureReference：要的是这一帧的像素，交还主循环（return，不是 continue）。场景必须严格
            // 是 SERVANT_DETAIL——CardOwnerMatcher.captureReference 的纹理门挡不住非状态窗画面
            // （Task 3：38 张非状态窗 fixture 里 14 张过门槛），这里是唯一挡住「截错画面」的地方。
            // 走到这里时 TapPortrait 的期待（SERVANT_DETAIL 且静止 3 帧）刚在同一帧满足，画面已经是
            // 加载完、静下来的状态窗；加载中那段被判成 SKILL_PHASE（R10），根本走不到这里。
            if (step is QueueStep.CaptureReference) {
                if (scene != requiredScene(step)) return Decision.Wait(c)
                return Decision.NeedReference(step.servant, c.copy(index = c.index + 1, phase = Phase.READY))
            }

            // PeekCheck：没有快照先要卡（与 TapCard 同一套 NeedCards）；有了就试选一遍、推进一步，
            // 落空时只挂 pendingHalt 不当场停——下一步 TapBack 要先把「返回」点掉（E spec E4），
            // 停机由 settle() 在 TapBack 的期待满足时发出。continue 而不是 return：同一帧接着判
            // TapBack，场景仍是 CARD_SELECT，它在这一帧就会被点出去。
            if (step is QueueStep.PeekCheck) {
                if (scene != requiredScene(step)) return Decision.Wait(c)
                val snap = c.snapshot ?: return Decision.NeedCards(c)
                val miss = CardResolver.simulate(step.picks, snap)
                c = c.copy(
                    index = c.index + 1,
                    phase = Phase.READY,
                    pendingHalt = miss?.let {
                        HaltReason(
                            c.index, step, step.origin,
                            expected = "先看牌：本回合的选卡规则都选得出",
                            actual = "$it；已点「返回」，技能未放，交由手动操作",
                        )
                    },
                )
                continue
            }

            when (c.phase) {
                Phase.READY -> {
                    // 除技能加速外，只有已规划的第二、三张卡可在短暂的动画帧上继续。
                    // 其他场景（含未知弹窗）会清空计划，恢复选卡界面后再规划剩余点击。
                    if (step is QueueStep.TapSpeedUp && scene !in SPEED_UP_SCENES) return Decision.Wait(c)
                    val required = requiredScene(step)
                    if (required != null && scene != required) {
                        val continuing = scene == Scene.ANIMATING && step is QueueStep.TapCard &&
                            step.ordinal in 2..3 && c.pendingCards.isNotEmpty() && c.snapshot != null &&
                            elapsedSinceTapMs in 1L..BattleConfig.current.timing.cardPlanWindowMs
                        if (!continuing) return Decision.Wait(c)
                    }
                    return tryTap(c, step)
                }
                Phase.SETTLING, Phase.AWAITING ->
                    when (val r = settle(scene, stableStreak, c, step, elapsedSinceTapMs, framePeriodMs)) {
                        is StepResult.Advance -> { c = r.next; continue }
                        is StepResult.Terminal -> return r.decision
                    }
            }
        }
    }

    fun requiredScene(step: QueueStep): Scene? = when (step) {
        is QueueStep.TapSkill,
        is QueueStep.TapMasterExpand,
        is QueueStep.TapMasterSkill,
        is QueueStep.TapAttack -> Scene.SKILL_PHASE
        is QueueStep.TapTarget -> Scene.TARGET_SELECT
        is QueueStep.TapCard -> Scene.CARD_SELECT
        // 子项目 C：面板上的三次点击只能在面板打开时点，C1 守卫由此自动覆盖它们
        is QueueStep.TapOrderCard,
        is QueueStep.TapOrderConfirm -> Scene.ORDER_CHANGE
        is QueueStep.TurnBoundary -> null
        // 子项目 E：头像在技能界面点；截参考图、关窗只能在状态窗打开时执行；先看检查、点返回只能在选卡界面上
        is QueueStep.TapPortrait -> Scene.SKILL_PHASE
        is QueueStep.CaptureReference,
        is QueueStep.TapCloseDetail -> Scene.SERVANT_DETAIL
        is QueueStep.PeekCheck,
        is QueueStep.TapBack -> Scene.CARD_SELECT
        // 子项目 E 技能加速：点击，但不认某一个场景，守卫是 decide() 里的 SPEED_UP_SCENES 白名单
        is QueueStep.TapSpeedUp -> null
    }

    /** [settle] 的结果:要么静置/期待已经满足、可以把游标推到下一步继续判断，要么必须把控制权交还调用方。 */
    private sealed interface StepResult {
        data class Advance(val next: Cursor) : StepResult
        data class Terminal(val decision: Decision) : StepResult
    }

    private fun tryTap(c: Cursor, step: QueueStep): Decision {
        if (step !is QueueStep.TapCard) {
            val point = checkNotNull(TapPlanner.plan(step, c.snapshot, c.picked)) { "无点击坐标：$step" }
            return Decision.Tap(point, c.copy(phase = Phase.SETTLING))
        }

        val snapshot = c.snapshot ?: return Decision.NeedCards(c)
        val plan = c.pendingCards.ifEmpty {
            // 正式选卡先排完这一组。后面的规则落空时，首张也不点，保留完整的手牌。
            val cards = mutableListOf<PlannedCard>()
            var reserved = c.picked
            for (ordinal in step.ordinal..3) {
                val index = c.index + cards.size
                val card = c.steps.getOrNull(index) as? QueueStep.TapCard ?: break
                if (card.ordinal != ordinal) break
                val tap = try {
                    TapPlanner.planCard(card, snapshot, reserved)
                } catch (e: CardNotFoundException) {
                    return Decision.Halt(HaltReason(
                        index, card, card.origin, expected = "找到轴指定的卡", actual = e.message ?: "找不到卡"
                    ))
                }
                cards += tap
                tap.commandSlot?.let { reserved = reserved + it }
            }
            cards
        }
        val tap = plan.first()
        return Decision.Tap(tap.point, c.copy(
            phase = Phase.SETTLING,
            picked = tap.commandSlot?.let { c.picked + it } ?: c.picked,
            pendingCards = plan.drop(1),
        ))
    }

    private fun settle(
        scene: Scene,
        stableStreak: Int,
        c: Cursor,
        step: QueueStep,
        elapsedSinceTapMs: Long,
        framePeriodMs: Long,
    ): StepResult {
        val minimum = if (step is QueueStep.TapCard && step.ordinal < 3) {
            BattleConfig.current.timing.cardIntervalMs
        } else SETTLE_MIN_MS
        val settleMs = max(minimum, framePeriodMs * 2)
        if (c.phase == Phase.SETTLING && elapsedSinceTapMs < settleMs) {
            return StepResult.Terminal(Decision.Wait(c))
        }

        val (expect, timeoutMs) = expectationOf(step)
        val satisfied = when (expect) {
            is Expect.LeaveScene -> scene != expect.scene
            is Expect.EnterScene -> scene == expect.scene
            is Expect.EnterSceneStable ->
                scene == expect.scene && stableStreak >= expect.minStableFrames
            Expect.None -> true
            // 像素判据由主循环在 AWAITING 相位补判（app 的 advanceOnProbe）；
            // 引擎这一层只知道"没满足就继续等"。
            is Expect.Probed -> false
        }

        if (satisfied) {
            if (step is QueueStep.TapBack) {
                c.pendingHalt?.let { return StepResult.Terminal(Decision.Halt(it)) }
                return StepResult.Advance(
                    c.copy(index = c.index + 1, phase = Phase.READY, snapshot = null, picked = emptySet(), pendingCards = emptyList())
                )
            }
            return StepResult.Advance(c.copy(index = c.index + 1, phase = Phase.READY))
        }

        if (elapsedSinceTapMs >= timeoutMs) {
            return StepResult.Terminal(
                Decision.Halt(
                    HaltReason(
                        c.index, step, step.origin,
                        expected = describeExpect(expect),
                        // 场景对了但画面一直在动，跟场景压根不对，是两种完全不同的故障：
                        // 前者要调稳定性阈值，后者要查轴是不是写错了。只说"一直是
                        // SKILL_PHASE"会把人引向后者，白查一轮。
                        actual = withPendingPeek(
                            if (expect is Expect.EnterSceneStable && scene == expect.scene) {
                                "${timeoutMs}ms 内场景是 $scene 但画面一直在动" +
                                    "（只连续静止 $stableStreak 帧，需要 ${expect.minStableFrames} 帧）"
                            } else {
                                "${timeoutMs}ms 内一直是 $scene"
                            },
                            c,
                        ),
                    )
                )
            )
        }

        return StepResult.Terminal(Decision.Wait(c.copy(phase = Phase.AWAITING)))
    }

    private fun withPendingPeek(actual: String, c: Cursor): String =
        c.pendingHalt?.let { "$actual；先看牌已落空：${it.actual}" } ?: actual

    private fun describeExpect(e: Expect): String = when (e) {
        is Expect.LeaveScene -> "点击后离开 ${e.scene}"
        is Expect.EnterScene -> "点击后进入 ${e.scene}"
        is Expect.EnterSceneStable -> "点击后进入 ${e.scene} 且画面连续稳定 ${e.minStableFrames} 帧"
        is Expect.Probed -> "点击后" + when (val p = e.probe) {
            Probe.MasterMenuExpanded -> "御主二级菜单展开"
            is Probe.OrderCardSelected -> "换人面板第 ${p.card} 张卡出现「选取」标记"
            Probe.OrderConfirmEnabled -> "「进行更替」按钮变亮"
        }
        Expect.None -> "无期待"
    }
}
