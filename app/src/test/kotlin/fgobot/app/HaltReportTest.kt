package fgobot.app

import fgobot.script.AxisAction
import fgobot.script.HaltReason
import fgobot.script.PickRule
import fgobot.script.PickType
import fgobot.script.QueueStep
import fgobot.script.StepOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HaltReportTest {

    @Test
    fun `停机报告四要素齐全`() {
        val reason = HaltReason(
            stepIndex = 12,
            step = QueueStep.TapSkill(1, 3, hasTarget = true, origin = StepOrigin(2, 1)),
            origin = StepOrigin(turnNo = 2, actionIndex = 1),
            expected = "点击后进入 TARGET_SELECT",
            actual = "8000ms 内一直是 SKILL_PHASE",
        )
        val text = HaltReport.format(reason, axisName = "参考轴")

        // 总 spec §7.0: 明确指出是脚本的第几步、预期什么、实际是什么。
        // stepIndex 是 0-based 队列下标，面向人的文案 +1（R7/R29）。
        assertTrue("要有步号：$text", text.contains("第 13 步"))
        // turnNo 由 compileAxis 的 `ti + 1` 产出，已经是 1-based，**不再** +1。
        assertTrue("要能回溯到轴的哪一行：$text", text.contains("回合 2"))
        // actionIndex 来自 forEachIndexed 的 0-based 下标，要 +1。
        assertTrue("要能回溯到轴的哪一行：$text", text.contains("动作 2"))
        assertTrue("要有预期：$text", text.contains("进入 TARGET_SELECT"))
        assertTrue("要有实际：$text", text.contains("8000ms"))
        assertTrue("要有轴名：$text", text.contains("参考轴"))
        assertTrue("要说清是哪个动作：$text", text.contains("servant=1"))
        assertTrue("要说清是哪个动作：$text", text.contains("slot=3"))
        // 标签和值必须绑对：expected/actual 两个串都出现在报告里，光用 contains
        // 分别断言，把两个 appendLine 的内容互换也照样能过——那样报告会说
        //「预期 8000ms 内一直是 SKILL_PHASE」，方向完全颠倒却测不出来。
        assertTrue("预期标签绑错了值：$text", text.contains("预期  点击后进入 TARGET_SELECT"))
        assertTrue("实际标签绑错了值：$text", text.contains("实际  8000ms 内一直是 SKILL_PHASE"))
    }

    /**
     * 把「一律 +1」和「一律不 +1」两种错法分别钉死。
     *
     * 只断言"包含正确值"是不够的：`turnNo = 2` 时，"回合 2"和"回合 3"是两个不同
     * 的字符串，但如果换算错成 `turnNo + 1`，文本里出现的是"回合 3"，
     * `contains("回合 2")` 确实会红——这条能守住。反过来 `stepIndex` 如果漏了 +1
     * 变成"第 12 步"，`contains("第 13 步")` 也会红。这里额外断言**错误值不出现**，
     * 是为了防住"两个占位都打印、混在一句里"这类看起来能过的写法。
     */
    @Test
    fun `1-based 换算的基逐个对得上`() {
        val reason = HaltReason(
            stepIndex = 0,
            step = QueueStep.TapAttack(origin = StepOrigin(1, 3)),
            origin = StepOrigin(turnNo = 1, actionIndex = 3),
            expected = "点击后进入 CARD_SELECT",
            actual = "8000ms 内一直是 SKILL_PHASE",
        )
        val text = HaltReport.format(reason, "参考轴")

        assertTrue("stepIndex=0 应打印成第 1 步：$text", text.contains("第 1 步"))
        assertFalse("stepIndex 不该按 0-based 直接打印：$text", text.contains("第 0 步"))
        assertTrue("turnNo=1 原样打印：$text", text.contains("回合 1"))
        assertFalse("turnNo 已是 1-based，不该再 +1：$text", text.contains("回合 2"))
        assertTrue("actionIndex=3 应打印成动作 4：$text", text.contains("动作 4"))
        assertFalse("actionIndex 不该按 0-based 直接打印：$text", text.contains("动作 3"))
    }

    @Test
    fun `点到冷却技能的停机报告要点名这件事`() {
        val reason = HaltReason(
            stepIndex = 3,
            step = QueueStep.TapSkill(2, 1, hasTarget = false, origin = StepOrigin(1, 3)),
            origin = StepOrigin(1, 3),
            expected = "点击后离开 SKILL_PHASE",
            actual = "弹出技能确认弹窗且「决定」按钮置灰——点到了冷却中的技能",
        )
        val text = HaltReport.format(reason, "参考轴")
        assertTrue("要直说是点到冷却技能：$text", text.contains("冷却"))
    }

    // ---- formatLineupMismatch：开打前阵容核对不通过 -------------------------

    /**
     * 与「1-based 换算的基逐个对得上」同一套顾虑：不能只 `contains` 两个串各自的
     * 值，必须钉住"哪个标签绑哪个值"，否则把 expected/actual 互换传参也照样能过
     * ——那样报文会把"轴期待"和"场上是"整个说反。
     */
    @Test
    fun `阵容核对报文里留空的位置写成任意`() {
        val text = HaltReport.formatLineupMismatch(listOf("U－奥尔加玛丽", "U－奥尔加玛丽", ""), listOf("太公望", "U－奥尔加玛丽", "布狄卡"))
        assertTrue(text, text.contains("轴期待：U－奥尔加玛丽 / U－奥尔加玛丽 / 任意"))
    }

    @Test
    fun `阵容核对不通过的报文标签与值绑对`() {
        val text = HaltReport.formatLineupMismatch(
            expected = listOf("光之高扬斯卡娅", "光之高扬斯卡娅", "E－火玛丽"),
            actual = listOf("太公望", "太公望", "布狄卡"),
        )
        assertTrue("要有不停机点击的说明：$text", text.contains("未执行任何点击"))
        assertTrue(
            "轴期待标签绑错了值：$text",
            text.contains("轴期待：光之高扬斯卡娅 / 光之高扬斯卡娅 / E－火玛丽"),
        )
        assertTrue(
            "场上实际标签绑错了值：$text",
            text.contains("场上是：太公望 / 太公望 / 布狄卡"),
        )
        assertTrue("要提示核对预设轴：$text", text.contains("确认切换的是正确的预设轴"))
    }

    private fun describeOf(step: QueueStep): String = HaltReport.format(
        HaltReason(0, step, step.origin, "e", "a"), "轴"
    )

    @Test
    fun `从者技能要区分有无目标`() {
        assertTrue(describeOf(QueueStep.TapSkill(2, 1, hasTarget = true)).contains("需选目标"))
        assertTrue(describeOf(QueueStep.TapSkill(2, 1, hasTarget = false)).contains("无目标"))
    }

    @Test
    fun `御主技能三步各自可读`() {
        assertTrue(describeOf(QueueStep.TapMasterExpand()).contains("展开御主技能二级菜单"))
        val skill = describeOf(QueueStep.TapMasterSkill(slot = 2, hasTarget = true))
        assertTrue(skill, skill.contains("御主技能 slot=2"))
        assertTrue(skill, skill.contains("需选目标"))
        // 御主技能不该被写成从者技能——两者在轴里是不同的 op，混了就指错行
        assertFalse(skill, skill.contains("从者技能"))
    }

    @Test
    fun `选目标与攻击可读`() {
        assertTrue(describeOf(QueueStep.TapTarget(target = 3)).contains("选择目标 3"))
        assertTrue(describeOf(QueueStep.TapAttack()).contains("攻击"))
    }

    /** ordinal 由 `cardOrdinal += 1` 产出，已是 1-based——再 +1 会指到不存在的第 4 张。 */
    @Test
    fun `选卡步的张序原样打印且卡型可读`() {
        val noble = describeOf(QueueStep.TapCard(AxisAction.PickNoble(servant = 3), ordinal = 1))
        assertTrue(noble, noble.contains("第 1 张"))
        assertFalse("ordinal 已是 1-based，不该再 +1：$noble", noble.contains("第 2 张"))
        assertTrue(noble, noble.contains("宝具卡 servant=3"))

        val byType = describeOf(QueueStep.TapCard(AxisAction.Pick(type = PickType.BUSTER), ordinal = 2))
        assertTrue(byType, byType.contains("第 2 张"))
        assertTrue(byType, byType.contains("type=BUSTER"))

        val bySlot = describeOf(QueueStep.TapCard(AxisAction.Pick(slot = 4), ordinal = 3))
        assertTrue(bySlot, bySlot.contains("第 3 张"))
        assertTrue(bySlot, bySlot.contains("slot=4"))
    }

    @Test
    fun `选卡规则带从者时停机报告写清规则`() {
        val first = AxisAction.Pick(type = PickType.BUSTER, servant = 3, orElse = listOf(PickRule(PickType.ANY, 3)))
        val text = describeOf(QueueStep.TapCard(first, 1))
        assertTrue(text, text.contains("servant=3"))
        assertTrue(text, text.contains("否则"))
        assertTrue(text, text.contains("命令卡 type=BUSTER servant=3 否则[ANY servant=3]"))
    }

    /**
     * `pick` 是 `AxisAction`（五个 op 的密封接口），编译期挡不住把非选卡动作塞进
     * `TapCard`。真发生了要有可读输出、且**不能抛异常**——停机报告是排障的最后
     * 一根稻草，在报错路径上再炸一次会把原始故障整个盖掉。
     */
    @Test
    fun `非选卡动作被误编成选卡步时不抛异常且有提示`() {
        val text = describeOf(QueueStep.TapCard(AxisAction.Attack, ordinal = 1))
        assertTrue(text, text.contains("异常"))
    }

    @Test
    fun `回合边界可读`() {
        assertTrue(describeOf(QueueStep.TurnBoundary(turnNo = 2)).contains("回合 2 结束"))
    }

    // ---- formatCrash：执行循环抛异常时的报告 --------------------------------
    // 工作线程上的未捕获异常会被系统直接杀进程，报告是唯一能留下的线索。

    @Test
    fun `崩溃报告说清崩在哪一步与异常本身`() {
        val step = QueueStep.TapSkill(1, 2, hasTarget = false, origin = StepOrigin(3, 0))
        val text = HaltReport.formatCrash(
            error = IllegalStateException("点击派发失败：(0.5, 0.5)。无障碍服务可能未连接"),
            axisName = "参考轴",
            stepIndex = 7,
            step = step,
        )
        assertTrue("要有轴名：$text", text.contains("参考轴"))
        // 同一套 1-based 口径：stepIndex 与 actionIndex +1，turnNo 原样
        assertTrue("步号要 +1：$text", text.contains("第 8 步"))
        assertTrue("要能回溯到轴的哪一行：$text", text.contains("回合 3"))
        assertTrue("actionIndex 要 +1：$text", text.contains("动作 1"))
        assertTrue("动作要可读：$text", text.contains("servant=1"))
        assertTrue("要有异常类型：$text", text.contains("IllegalStateException"))
        assertTrue("要有异常 message：$text", text.contains("无障碍服务可能未连接"))
        assertTrue("要有栈：$text", text.contains("  栈    at "))
    }

    /** `Cursor` 还没建起来、或队列已经跑完时确实没有"当前这一步"，不能因此崩第二次。 */
    @Test
    fun `没有当前步时崩溃报告照样出得来`() {
        val text = HaltReport.formatCrash(RuntimeException("boom"), "参考轴", null, null)
        assertTrue(text, text.contains("队列之外"))
        assertTrue(text, text.contains("boom"))
    }

    /** message 为 null 的异常（`Vision` 抛的多半如此）不能让报告变成一句"null"。 */
    @Test
    fun `异常没有 message 时仍报得出类型与栈`() {
        val text = HaltReport.formatCrash(IndexOutOfBoundsException(), "参考轴", 0, QueueStep.TapAttack())
        assertTrue(text, text.contains("IndexOutOfBoundsException"))
        assertTrue(text, text.contains("  栈    at "))
    }

    /** 真正有用的往往是最底下那个异常，因果链要展开。 */
    @Test
    fun `崩溃报告展开因果链`() {
        val root = IllegalArgumentException("ROI 超出归一化范围")
        val text = HaltReport.formatCrash(RuntimeException("外层", root), "参考轴", 0, QueueStep.TapAttack())
        assertTrue("要展开 cause：$text", text.contains("ROI 超出归一化范围"))
    }

    @Test
    fun `换人三步各自可读`() {
        val open = describeOf(QueueStep.TapMasterSkill(slot = 3, hasTarget = false, opensOrderChange = true))
        assertTrue(open, open.contains("打开换人面板"))
        val out = describeOf(QueueStep.TapOrderCard(2))
        assertTrue(out, out.contains("换下的先发 2"))
        val bench = describeOf(QueueStep.TapOrderCard(4))
        assertTrue(bench, bench.contains("换上的候补 1"))
        assertFalse("候补编号要减 3，不能把第 4 张写成「候补 4」：$bench", bench.contains("候补 4"))
        val confirm = describeOf(QueueStep.TapOrderConfirm())
        assertTrue(confirm, confirm.contains("进行更替"))
    }

    /**
     * 停机时面板可能还开着，引擎不去关它（那又是一次没有期待的点击），报文要提醒（C spec 第八节）。
     *
     * 「打开面板」的那一下御主技能也算：点下去了、面板真开了、只是标题锚点没认出来
     * ——这一步同样会超时停机，而此刻面板开着。反向断言钉住另一侧：`opensOrderChange`
     * 为假的御主技能与普通步不能带这行提示，否则「提示」会退化成到处都印的噪声。
     */
    @Test
    fun `换人步停机的报文提醒面板可能仍打开`() {
        assertTrue(describeOf(QueueStep.TapOrderCard(1)).contains("换人面板可能仍打开"))
        assertTrue(describeOf(QueueStep.TapOrderConfirm()).contains("换人面板可能仍打开"))
        assertTrue(
            describeOf(QueueStep.TapMasterSkill(slot = 3, hasTarget = false, opensOrderChange = true))
                .contains("换人面板可能仍打开")
        )

        assertFalse(describeOf(QueueStep.TapAttack()).contains("换人面板"))
        assertFalse(
            "opensOrderChange 默认 false 的御主技能不该带面板提示",
            describeOf(QueueStep.TapMasterSkill(slot = 3, hasTarget = false)).contains("换人面板")
        )
        assertFalse(
            "带目标的普通御主技能不该带面板提示",
            describeOf(QueueStep.TapMasterSkill(slot = 1, hasTarget = true)).contains("换人面板")
        )
    }

    // ---- 子项目 E：取参考图与先看牌 ------------------------------------------

    private fun actionLine(step: QueueStep): String =
        describeOf(step).lines().first { it.startsWith("  动作  ") }.removePrefix("  动作  ")

    @Test
    fun `取参考图与先看牌五种步的描述非空且各不相同`() {
        val lines = listOf(
            QueueStep.TapPortrait(3),
            QueueStep.CaptureReference(3),
            QueueStep.TapCloseDetail(),
            QueueStep.PeekCheck(listOf(AxisAction.Pick(type = PickType.BUSTER, servant = 3))),
            QueueStep.TapBack(),
        ).map(::actionLine)
        lines.forEach { assertTrue("描述不能为空：$lines", it.isNotBlank()) }
        assertEquals("五句描述要各不相同：$lines", 5, lines.toSet().size)
        assertTrue(lines[0], lines[0].contains("3 号"))
        assertTrue(lines[1], lines[1].contains("3 号"))
        assertFalse("头像要跟着位置变：${lines[0]}", actionLine(QueueStep.TapPortrait(1)).contains("3 号"))
    }

    /**
     * 停在开状态窗、截参考图、关状态窗这三步时，状态窗可能还开着（引擎不去关它，那又是一次没有期待的点击），
     * 报文要提醒；其余步不能带这行，否则「提示」退化成到处都印的噪声。
     */
    @Test
    fun `状态窗步停机提醒状态窗可能仍打开`() {
        assertTrue(describeOf(QueueStep.TapCloseDetail()).contains("  提示  从者状态窗可能仍打开，请手动关闭"))
        assertTrue(describeOf(QueueStep.TapPortrait(2)).contains("从者状态窗可能仍打开"))
        assertTrue(describeOf(QueueStep.CaptureReference(2)).contains("从者状态窗可能仍打开"))

        assertFalse(describeOf(QueueStep.TapBack()).contains("状态窗"))
        assertFalse(describeOf(QueueStep.PeekCheck(emptyList())).contains("状态窗"))
        assertFalse(describeOf(QueueStep.TapAttack()).contains("状态窗"))
    }

    /**
     * 子项目 E（E spec E5）：加速步也会停机——一直停在目标框等弹出界面上（卡死守卫），或点完迟迟回不到
     * 静止的技能界面（期待超时）。报文要说得出是「加速那一下」，且不带面板 / 状态窗提示（它不开任何界面）。
     */
    @Test
    fun `加速点击步可读且不带额外提示`() {
        val line = actionLine(QueueStep.TapSpeedUp())
        assertTrue(line, line.contains("加速"))
        assertFalse(describeOf(QueueStep.TapSpeedUp()).contains("提示"))
        // 跟着加速的选目标描述不变
        assertEquals(actionLine(QueueStep.TapTarget(3)), actionLine(QueueStep.TapTarget(3, followedBySpeedUp = true)))
    }

    /**
     * 会话（子项目 A）：停机报文前缀「第 N 局：」只加在首行——悬浮窗只显示首行，要一眼看出是第几局；
     * 其余行（期待 / 实际 / 栈）原样保留，落盘的报告与单局时逐字相同。
     */
    @Test
    fun `withRun 只改首行`() {
        val report = HaltReport.formatLineupMismatch(listOf("A", "B", "C"), listOf("D", "E", "F"))
        val out = HaltReport.withRun(report, 3)
        val (first, rest) = out.lines().let { it.first() to it.drop(1) }
        assertEquals("第 3 局：" + report.lines().first(), first)
        assertEquals(report.lines().drop(1), rest)
        assertEquals("第 1 局：战斗外未知画面", HaltReport.withRun("战斗外未知画面", 1))
    }
}
