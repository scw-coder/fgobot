package fgobot.script

/** 这一步来自轴里的第几回合第几个动作。停机报告要靠它说清「改哪一行」（spec §5.2）。 */
data class StepOrigin(val turnNo: Int, val actionIndex: Int)

/**
 * 扁平动作队列的一步。
 *
 * ### 为什么是扁平队列而不是协程
 *
 * 队列下标**就是**步号，总 spec §7.0 要求的「报出第几步失败」因此是白拿的。
 * 协程阻塞式（`skill(1,2)` 内部挂起直到场景变化）读起来更自然，但进度藏在
 * 协程栈里：既报不出步号，也没法离线喂场景序列驱动——§7.0 的核心要求会变成
 * 一个难题。这是选队列的决定性理由（spec §5.2）。
 *
 * 每个实现都是 data class 而非 data object（哪怕没有自己的字段），因为它们
 * 都要带 [origin]。
 */
sealed interface QueueStep {
    val origin: StepOrigin

    /** 测试用：抹掉 origin 好做整体相等断言。生产代码不该调它。 */
    fun stripOrigin(): QueueStep

    data class TapSkill(
        val servant: Int,
        val slot: Int,
        val hasTarget: Boolean,
        override val origin: StepOrigin = NO_ORIGIN,
    ) : QueueStep {
        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    data class TapMasterExpand(override val origin: StepOrigin = NO_ORIGIN) : QueueStep {
        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    /**
     * 点展开后的御主技能图标。[opensOrderChange] 为真表示这一下打开的是换人面板
     * （子项目 C），期待变成进入 `ORDER_CHANGE` 而不是离开 `SKILL_PHASE` / 进入目标框。
     */
    data class TapMasterSkill(
        val slot: Int,
        val hasTarget: Boolean,
        val opensOrderChange: Boolean = false,
        override val origin: StepOrigin = NO_ORIGIN,
    ) : QueueStep {
        // 期待表里这两支是互斥的（`opensOrderChange` 排在 `hasTarget` 前面判），
        // 同时为真会让 `hasTarget` 被静默吞掉。拦在构造处，别让一个自相矛盾的步进队列。
        init { require(!(opensOrderChange && hasTarget)) { "打开换人面板的御主技能不带目标" } }

        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    /**
     * 点目标选择框里的第 [target] 个从者。
     *
     * [followedBySpeedUp]（子项目 E，E spec E5）：紧跟着一步 [TapSpeedUp]。只有 `compileAxis(axis, speedUp = true)`
     * 会置真；它只改这一步的期待（见 `expectationOf`），不改点哪里。默认值放在 [origin] 前面，
     * 位置参数 `TapTarget(target, origin)` 因此写不出来，调用点一律具名 `origin = …`。
     */
    data class TapTarget(
        val target: Int,
        val followedBySpeedUp: Boolean = false,
        override val origin: StepOrigin = NO_ORIGIN,
    ) : QueueStep {
        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    data class TapAttack(override val origin: StepOrigin = NO_ORIGIN) : QueueStep {
        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    /**
     * 点一张卡。[ordinal] 是它在本回合三张里的序号（1/2/3）。
     *
     * [ordinal] 不是可有可无的元数据——spec §5.3 规定只有第三张有期待，
     * 前两张点完只静置后推进，期待表要靠它区分。
     */
    data class TapCard(
        val pick: AxisAction,
        val ordinal: Int,
        override val origin: StepOrigin = NO_ORIGIN,
    ) : QueueStep {
        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    /**
     * 换人面板上点第 [card] 张卡：1..3 先发（换下谁）、4..6 候补（换上谁）。
     * 两种点击共用一种步，是因为六张卡在面板上就是同一排、同一套几何（`Rois.orderCard`）。
     */
    data class TapOrderCard(
        val card: Int,
        override val origin: StepOrigin = NO_ORIGIN,
    ) : QueueStep {
        // `Probe.OrderCardSelected(card)` 自己不查范围（期待里越界只会变成一条永不满足的
        // 探针、白等到超时）。`Rois.orderCardCx` 查，但那要等到真的去算坐标才炸，
        // 报文里只剩一句 ROI 的抱怨；拦在产生这个卡号的步上，异常带得出是哪一步。
        init { require(card in 1..6) { "换人面板的卡号必须在 1..6，实际 $card" } }

        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    /** 换人面板上点「进行更替」。之后要等换人动画放完（见 `expectationOf`）。 */
    data class TapOrderConfirm(override val origin: StepOrigin = NO_ORIGIN) : QueueStep {
        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    data class TurnBoundary(
        val turnNo: Int,
        override val origin: StepOrigin = NO_ORIGIN,
    ) : QueueStep {
        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    // ---- 子项目 E：取参考图（E spec E2）与先看牌（E4） ----------------------------
    //
    // 取参考图是三步：点头像打开状态窗 → 截参考图 → 点 × 关掉。先看牌也是三步：点攻击（复用
    // [TapAttack]）→ 先看检查 → 点返回。中间那步（[CaptureReference] / [PeekCheck]）**不点击**，
    // 在 `Engine.decide` 里像 [TurnBoundary] 一样单独摘出，理由见那里。

    /** 技能界面点第 [servant] 个从者（场上位置 1..3）的头像，打开状态窗。 */
    data class TapPortrait(val servant: Int, override val origin: StepOrigin = NO_ORIGIN) : QueueStep {
        // 与 TapOrderCard 同理：拦在产生这个位置的步上，异常带得出是哪一步
        init { require(servant in 1..3) { "头像位置必须在 1..3，实际 $servant" } }

        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    /**
     * 在已打开的状态窗上截第 [servant] 个从者的参考图。**不点击**：引擎交还主循环
     * （`Decision.NeedReference`），由主循环拿这一帧去截。
     */
    data class CaptureReference(val servant: Int, override val origin: StepOrigin = NO_ORIGIN) : QueueStep {
        init { require(servant in 1..3) { "参考图位置必须在 1..3，实际 $servant" } }

        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    /** 点状态窗右上角的 × 关掉它，回技能界面。 */
    data class TapCloseDetail(override val origin: StepOrigin = NO_ORIGIN) : QueueStep {
        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    /**
     * 先看检查：在选卡界面读一手牌，按 [picks]（本回合 `attack` 之后那三条选卡动作，原样）
     * 用 `CardResolver.simulate` 试选一遍。**不点击**。
     */
    data class PeekCheck(val picks: List<AxisAction>, override val origin: StepOrigin = NO_ORIGIN) : QueueStep {
        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    /** 先看牌之后点选卡界面的「返回」回技能界面。 */
    data class TapBack(override val origin: StepOrigin = NO_ORIGIN) : QueueStep {
        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    // ---- 子项目 E：技能加速（E spec E5、E6） ----------------------------------------

    data class TapSpeedUp(override val origin: StepOrigin = NO_ORIGIN) : QueueStep {
        override fun stripOrigin() = copy(origin = NO_ORIGIN)
    }

    companion object {
        val NO_ORIGIN = StepOrigin(turnNo = 0, actionIndex = -1)
    }
}

/**
 * 轴里所有 `Pick.servant` 与 `PickRule.servant` 的位置，升序去重。
 *
 * 只看选卡规则：`Skill.servant`、`PickNoble.servant` 等不涉及「这张命令卡是谁的」，
 * 不需要参考图。为空就是老轴——一个状态窗都不开（Review Focus 4）。
 *
 * 在 core-script 而不在 app（裁定 R2）：[compileAxis] 要用它决定插不插取参考图的步。
 * 收的是**已经过 `resolveByName` 重写**的轴时，给出的就是场上位置（Review Focus 2）。
 */
fun referencedServants(axis: Axis): List<Int> =
    axis.turns.asSequence()
        .flatMap { it.actions }
        .filterIsInstance<AxisAction.Pick>()
        .flatMap { pick -> pick.rules.mapNotNull { it.servant } }
        .distinct()
        .sorted()
        .toList()

/** 取第 [servant] 个从者的参考图：点头像 → 截参考图 → 点 ×（E spec E2）。 */
private fun captureReferenceSteps(servant: Int, origin: StepOrigin): List<QueueStep> = listOf(
    QueueStep.TapPortrait(servant, origin),
    QueueStep.CaptureReference(servant, origin),
    QueueStep.TapCloseDetail(origin),
)

/**
 * 轴 → 扁平队列。
 *
 * `skill` 展开成一或两条，`masterSkill` 展开成两或三条（先展开二级菜单），
 * `orderChange` 展开成五条（展开菜单、点技能、换下卡、换上卡、确认）。
 * 展开发生在这里而不是轴的书写形式里：写轴的人想的是「这个技能给谁」，
 * 不是「点完技能再点个人」。
 *
 * 子项目 E 多出两处展开：
 * - **取参考图**（E spec E2）：[referencedServants] 非空时，第 1 回合第一个动作之前对每个被指名的
 *   位置各取一次（三步，origin 记成回合 1 动作 1）；`orderChange` 换下的是被指名的位置时，
 *   那个位置的参考图作废，五步之后紧跟着重取（origin 记成那条 `orderChange`）。
 * - **`peekCards`**（E4）：展开成 [QueueStep.TapAttack]、[QueueStep.PeekCheck]、[QueueStep.TapBack]，
 *   `PeekCheck` 带上本回合 `attack` 之后那三条选卡动作。
 *
 * [speedUp]（子项目 E，E spec E5；App 设置里的「技能加速」开关）为真时，每条 `skill` / `masterSkill`
 * 展开出来的最后一步后面插一步 [QueueStep.TapSpeedUp]（origin 同那条动作），即：
 * - `TapSkill(hasTarget = false)` 之后；
 * - `TapTarget` 之后——同时置 [QueueStep.TapTarget.followedBySpeedUp]，把「回到技能界面且静止」那条等待
 *   交给加速步（见 `expectationOf`）；
 * - `TapMasterSkill(hasTarget = false, opensOrderChange = false)` 之后。
 *
 * `orderChange` 五步之后（换人动画不加速）、攻击之后、取参考图与先看牌那几步之后都不插。
 * 为假（默认）时编出来的队列与没有这个参数时**逐步相同**（Review Focus 3），一个加速步都没有、
 * `followedBySpeedUp` 全为假——出问题时关掉开关就回到旧行为对比。
 */
fun compileAxis(axis: Axis, speedUp: Boolean = false): List<QueueStep> {
    val referenced = referencedServants(axis)
    val out = mutableListOf<QueueStep>()
    axis.turns.forEachIndexed { ti, turn ->
        val turnNo = ti + 1
        var cardOrdinal = 0
        if (ti == 0) referenced.forEach { out += captureReferenceSteps(it, StepOrigin(1, 0)) }
        // AxisParser 已保证恰好一个 attack、其后恰好三条 pick / pickNoble
        val turnPicks = turn.actions.drop(turn.actions.indexOfFirst { it is AxisAction.Attack } + 1)
        turn.actions.forEachIndexed { ai, action ->
            val origin = StepOrigin(turnNo, ai)
            when (action) {
                is AxisAction.Skill -> {
                    out += QueueStep.TapSkill(action.servant, action.slot, action.target != null, origin)
                    action.target?.let { out += QueueStep.TapTarget(it, followedBySpeedUp = speedUp, origin = origin) }
                    if (speedUp) out += QueueStep.TapSpeedUp(origin)
                }
                is AxisAction.MasterSkill -> {
                    out += QueueStep.TapMasterExpand(origin)
                    out += QueueStep.TapMasterSkill(
                        slot = action.slot, hasTarget = action.target != null, origin = origin,
                    )
                    action.target?.let { out += QueueStep.TapTarget(it, followedBySpeedUp = speedUp, origin = origin) }
                    if (speedUp) out += QueueStep.TapSpeedUp(origin)
                }
                // 子项目 C：一条换人展开成五步，五步共用同一个 origin
                is AxisAction.OrderChange -> {
                    out += QueueStep.TapMasterExpand(origin)
                    out += QueueStep.TapMasterSkill(
                        slot = action.slot, hasTarget = false, opensOrderChange = true, origin = origin,
                    )
                    // **换下卡（先发）必须先于换上卡（候补）点**：候补那一步的期待是
                    // 「进行更替已亮」，而按钮变亮蕴含两张都已选中（C spec 决定 2）。
                    // 顺序颠倒的话，先点的候补那一步会拿一个「还差一张」的按钮去等，
                    // 恒不满足、白等到超时。
                    out += QueueStep.TapOrderCard(action.field, origin)
                    out += QueueStep.TapOrderCard(3 + action.bench, origin)
                    out += QueueStep.TapOrderConfirm(origin)
                    // E spec E2：换上来的是另一个人，这个位置原来的参考图作废
                    //
                    // ⚠ 本回合排在这条前面的 peekCards 已经拿旧参考图、旧手牌试选过了，那次先看牌没有意义
                    // （正式选卡用这里重取的参考图重新读牌）。不在 AxisParser 拦（裁定 R14），见 AxisAction.PeekCards。
                    if (action.field in referenced) out += captureReferenceSteps(action.field, origin)
                }
                AxisAction.Attack -> out += QueueStep.TapAttack(origin)
                AxisAction.PeekCards -> {
                    out += QueueStep.TapAttack(origin)
                    out += QueueStep.PeekCheck(turnPicks, origin)
                    out += QueueStep.TapBack(origin)
                }
                is AxisAction.PickNoble, is AxisAction.Pick -> {
                    cardOrdinal += 1
                    out += QueueStep.TapCard(action, cardOrdinal, origin)
                }
            }
        }
        out += QueueStep.TurnBoundary(turnNo, StepOrigin(turnNo, turn.actions.lastIndex))
    }
    return out
}
