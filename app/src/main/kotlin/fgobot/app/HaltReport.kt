package fgobot.app

import fgobot.script.AxisAction
import fgobot.script.CardResolver
import fgobot.script.HaltReason
import fgobot.script.QueueStep

object HaltReport {

    fun format(reason: HaltReason, axisName: String): String = buildString {
        appendLine("停机：第 ${reason.stepIndex + 1} 步失败（轴「$axisName」）")
        appendLine("  动作  ${describe(reason.step)}")
        appendLine("        对应轴里 回合 ${reason.origin.turnNo} 的 动作 ${reason.origin.actionIndex + 1}")
        appendLine("  预期  ${reason.expected}")
        appendLine("  实际  ${reason.actual}")
        // 打开面板的那一下御主技能同样算在内：面板已经开了、只是标题锚点没认出来时
        // 这一步也会超时停机，此刻面板照样开着。代价：同一步因技能冷却弹窗停机时
        // （BattleLoop 的 SkillConfirmDialog 路径）面板其实没开，这行提示是误报——
        // 按步类型印区分不了这两种停机，验收清单第 3 项已注明，接受。
        val step = reason.step
        val mayLeavePanelOpen = step is QueueStep.TapOrderCard ||
            step is QueueStep.TapOrderConfirm ||
            (step is QueueStep.TapMasterSkill && step.opensOrderChange)
        if (mayLeavePanelOpen) {
            // 引擎不去关面板——那又是一次没有期待的点击（C spec 第八节）
            appendLine("  提示  换人面板可能仍打开，请手动关闭")
        }
        // 子项目 E：同理，停在取参考图这三步上时状态窗可能开着（点了头像窗开了但没认出来、
        // 截不到参考图、点 × 没关上）。代价同上：点头像那一步若是窗根本没开就超时，这行是误报。
        val mayLeaveDetailOpen = step is QueueStep.TapPortrait ||
            step is QueueStep.CaptureReference ||
            step is QueueStep.TapCloseDetail
        if (mayLeaveDetailOpen) {
            appendLine("  提示  从者状态窗可能仍打开，请手动关闭")
        }
    }

    fun formatLineupMismatch(expected: List<String>, actual: List<String>): String = buildString {
        appendLine("阵容与轴对不上，未执行任何点击。")
        appendLine("  轴期待：${expected.joinToString(" / ") { it.ifBlank { "任意" } }}")
        appendLine("  场上是：${actual.joinToString(" / ")}")
        appendLine("请确认切换的是正确的预设轴。")
    }

    fun formatCrash(
        error: Throwable,
        axisName: String,
        stepIndex: Int?,
        step: QueueStep?,
    ): String = buildString {
        appendLine("停机：执行循环抛出异常（轴「$axisName」）")
        if (stepIndex != null && step != null) {
            appendLine("  位置  第 ${stepIndex + 1} 步 ${describe(step)}")
            appendLine("        对应轴里 回合 ${step.origin.turnNo} 的 动作 ${step.origin.actionIndex + 1}")
        } else {
            appendLine("  位置  队列之外（尚未开始，或已经跑完）")
        }
        appendLine("  异常  ${error.javaClass.name}: ${error.message}")
        // 因果链只打每一层的头一行：真正有用的是"最底下那个异常是什么"，
        // 整条链的栈全打出来会把报告撑到没人看。深度封顶防自引用的 cause 死循环。
        var cause = error.cause
        var depth = 0
        while (cause != null && depth < MAX_CAUSE_DEPTH) {
            appendLine("  起因  ${cause.javaClass.name}: ${cause.message}")
            cause = cause.cause
            depth++
        }
        error.stackTrace.take(STACK_FRAMES).forEach { appendLine("  栈    at $it") }
    }

    /**
     * 会话（子项目 A，spec §八）的停机报文：首行前加「第 N 局：」，其余行原样。
     *
     * 只动首行，因为悬浮窗只显示首行（`OverlayService` 的 `onHalt`）——第几局要在那一行里一眼看到；
     * 落盘的整份报告除了这个前缀，与单局跑轴时逐字相同（战斗内停机仍是 [format] 那一套四要素）。
     */
    fun withRun(report: String, run: Int): String = "第 $run 局：$report"

    /** 栈顶保留几帧。够定位到抛出点及其调用方，又不至于把报告撑满一屏。 */
    private const val STACK_FRAMES = 8

    /** 因果链最多展开几层，防 `cause` 自引用时死循环。 */
    private const val MAX_CAUSE_DEPTH = 5

    /**
     * [step] 是**非空**的（`HaltReason.step: QueueStep`）。
     *
     * 早期版本这里收 `QueueStep?` 并有一条 `null -> "（队列已结束）"` 分支，
     * 随 `HaltReason.step` 收紧为非空后那条分支变成了死代码；更要紧的是留着
     * 可空签名会反过来诱使调用方直接把 `cursor.current`（可空）灌进来兜 null，
     * 绕过 `HaltReason` 好不容易收紧的类型约束（R30）。所以这里跟着收非空。
     */
    private fun describe(step: QueueStep): String = when (step) {
        is QueueStep.TapSkill ->
            "从者技能 servant=${step.servant} slot=${step.slot}" +
                if (step.hasTarget) "（需选目标）" else "（无目标）"
        is QueueStep.TapMasterExpand -> "展开御主技能二级菜单"
        is QueueStep.TapMasterSkill ->
            "御主技能 slot=${step.slot}" + when {
                step.opensOrderChange -> "（打开换人面板）"
                step.hasTarget -> "（需选目标）"
                else -> "（无目标）"
            }
        is QueueStep.TapTarget -> "选择目标 ${step.target}"
        is QueueStep.TapAttack -> "点「攻击」"
        is QueueStep.TapOrderCard ->
            if (step.card <= 3) "换人：点换下的先发 ${step.card}" else "换人：点换上的候补 ${step.card - 3}"
        is QueueStep.TapOrderConfirm -> "换人：点「进行更替」"
        // ordinal 由 compileAxis 的 `cardOrdinal += 1` 产出，已经是 1-based，不再 +1。
        is QueueStep.TapCard -> "第 ${step.ordinal} 张：" + when (val p = step.pick) {
            is AxisAction.PickNoble -> "宝具卡 servant=${p.servant}"
            // 规则文本与先看牌的落空说明共用 CardResolver.describe：两处写出来的规则是同一个样子
            is AxisAction.Pick -> "命令卡 " + CardResolver.describe(p)
            // 剩下三个 op 不会被 compileAxis 编成 TapCard。**不写 `else`**：
            // `AxisAction` 是密封接口，穷尽列出来能让"以后加了第六个 op"在编译期
            // 就被发现；写 `else` 会把这项检查关掉，变成运行时才冒出一行怪文案。
            // 真出现了也不抛异常——停机报告是排障的最后一根稻草，宁可打一行
            // 「不该出现」也不要在报错路径上再抛一个异常把原始故障盖掉。
            AxisAction.Attack, is AxisAction.Skill, is AxisAction.MasterSkill, is AxisAction.OrderChange,
            AxisAction.PeekCards ->
                "$p（异常：非选卡动作被编成了选卡步）"
        }
        is QueueStep.TurnBoundary -> "回合 ${step.turnNo} 结束，等待下一回合"
        // 子项目 E。先看牌的「攻击」复用 TapAttack 的「点「攻击」」，origin 那一行指回 peekCards
        is QueueStep.TapPortrait -> "取参考图：点 ${step.servant} 号从者头像打开状态窗"
        is QueueStep.CaptureReference -> "取参考图：截 ${step.servant} 号从者状态窗里的宝具卡图"
        is QueueStep.TapCloseDetail -> "取参考图：点 × 关闭从者状态窗"
        is QueueStep.PeekCheck -> "先看牌：按本回合的选卡规则试选一遍"
        is QueueStep.TapBack -> "先看牌：点「返回」回技能界面"
        // 子项目 E 技能加速。停在这一步多半是两种：一直停在弹出界面上不敢点（卡死守卫），或点完迟迟回不到
        // 静止的技能界面（期待超时）。它不开任何界面，所以不带「提示」行
        is QueueStep.TapSpeedUp -> "技能加速：在技能动画中点一下空地"
    }
}
