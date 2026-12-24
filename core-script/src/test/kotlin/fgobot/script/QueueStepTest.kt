package fgobot.script

import fgobot.vision.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueStepTest {

    private fun referenceAxis(): Axis = AxisParser.parse(
        checkNotNull(javaClass.classLoader.getResourceAsStream("reference-axis.json"))
            .bufferedReader().readText()
    )

    /** spec §5.1 给出了回合 1 编译后的确切队列，逐条核对。 */
    @Test
    fun `参考轴回合一编译成十条`() {
        val q = compileAxis(referenceAxis()).map { it.stripOrigin() }
        assertEquals(
            listOf(
                QueueStep.TapSkill(servant = 3, slot = 2, hasTarget = false),
                QueueStep.TapSkill(servant = 1, slot = 3, hasTarget = true),
                QueueStep.TapTarget(3),
                QueueStep.TapSkill(servant = 2, slot = 3, hasTarget = true),
                QueueStep.TapTarget(3),
                QueueStep.TapAttack(),
                QueueStep.TapCard(AxisAction.PickNoble(3), ordinal = 1),
                QueueStep.TapCard(AxisAction.Pick(PickType.ANY, null), ordinal = 2),
                QueueStep.TapCard(AxisAction.Pick(PickType.ANY, null), ordinal = 3),
                QueueStep.TurnBoundary(1),
            ),
            q.take(10),
        )
    }

    /** 三个回合各自以 TurnBoundary 收尾，回合号递增。 */
    @Test
    fun `每个回合以回合边界收尾`() {
        val boundaries = compileAxis(referenceAxis()).filterIsInstance<QueueStep.TurnBoundary>()
        assertEquals(listOf(1, 2, 3), boundaries.map { it.turnNo })
    }

    @Test
    fun `御主技能无目标展开成两条`() {
        val axis = AxisParser.parse(
            """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
               "turns":[{"actions":[{"op":"masterSkill","slot":2},{"op":"attack"},
                 {"op":"pick","slot":1},{"op":"pick","slot":2},{"op":"pick","slot":3}]}]}"""
        )
        val q = compileAxis(axis).map { it.stripOrigin() }
        assertEquals(QueueStep.TapMasterExpand(), q[0])
        assertEquals(QueueStep.TapMasterSkill(slot = 2, hasTarget = false), q[1])
        assertEquals(QueueStep.TapAttack(), q[2])
    }

    /** masterSkill 带 target 展开成三条——spec §5.1 修正过的一处，别漏。 */
    @Test
    fun `御主技能带目标展开成三条`() {
        val axis = AxisParser.parse(
            """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
               "turns":[{"actions":[{"op":"masterSkill","slot":2,"target":1},{"op":"attack"},
                 {"op":"pick","slot":1},{"op":"pick","slot":2},{"op":"pick","slot":3}]}]}"""
        )
        val q = compileAxis(axis).map { it.stripOrigin() }
        assertEquals(QueueStep.TapMasterExpand(), q[0])
        assertEquals(QueueStep.TapMasterSkill(slot = 2, hasTarget = true), q[1])
        assertEquals(QueueStep.TapTarget(1), q[2])
    }

    /** 步号要能回溯到轴里的第几回合第几个动作，否则停机报告说不清（spec §5.2）。 */
    @Test
    fun `每一步都带回溯到轴的来源`() {
        val q = compileAxis(referenceAxis())
        assertEquals(StepOrigin(turnNo = 1, actionIndex = 0), q[0].origin)
        assertEquals(StepOrigin(turnNo = 1, actionIndex = 1), q[1].origin)
        // TapTarget 属于它所展开自的那个 skill 动作，actionIndex 相同
        assertEquals(StepOrigin(turnNo = 1, actionIndex = 1), q[2].origin)
    }

    /**
     * 补测（B 项自查发现）：前一条测试只抽查了 skill 展开出的三步，
     * TapMasterExpand/TapMasterSkill/TapAttack/TapCard/TurnBoundary 各自的
     * origin 传参完全没有测试覆盖——把它们的 origin 实参换成 NO_ORIGIN
     * 或把 TurnBoundary 的 actionIndex 写死成 0，全部照绿。这里用参考轴
     * 回合三（含 masterSkill）逐步核对，把这个洞堵上。
     */
    @Test
    fun `回合三每种步类型的来源都正确`() {
        val q = compileAxis(referenceAxis())
        val turn3 = q.filter { it.origin.turnNo == 3 }
        assertEquals(
            listOf(
                QueueStep.TapSkill(servant = 3, slot = 2, hasTarget = false, origin = StepOrigin(3, 0)),
                QueueStep.TapSkill(servant = 3, slot = 1, hasTarget = false, origin = StepOrigin(3, 1)),
                QueueStep.TapMasterExpand(StepOrigin(3, 2)),
                QueueStep.TapMasterSkill(slot = 1, hasTarget = false, origin = StepOrigin(3, 2)),
                QueueStep.TapAttack(StepOrigin(3, 3)),
                QueueStep.TapCard(AxisAction.PickNoble(3), ordinal = 1, origin = StepOrigin(3, 4)),
                QueueStep.TapCard(AxisAction.Pick(PickType.BUSTER, null), ordinal = 2, origin = StepOrigin(3, 5)),
                QueueStep.TapCard(AxisAction.Pick(PickType.BUSTER, null), ordinal = 3, origin = StepOrigin(3, 6)),
                QueueStep.TurnBoundary(3, StepOrigin(3, 6)),
            ),
            turn3,
        )
    }

    @Test
    fun `技能无目标期待离开技能阶段`() {
        val e = expectationOf(QueueStep.TapSkill(1, 1, hasTarget = false))
        assertEquals(Expect.LeaveScene(Scene.SKILL_PHASE), e.expect)
        assertEquals(8000L, e.timeoutMs)
    }

    @Test
    fun `技能有目标期待进入目标选择`() {
        val e = expectationOf(QueueStep.TapSkill(1, 1, hasTarget = true))
        assertEquals(Expect.EnterScene(Scene.TARGET_SELECT), e.expect)
        assertEquals(8000L, e.timeoutMs)
    }

    @Test
    fun `攻击期待进入选卡且画面稳定`() {
        val e = expectationOf(QueueStep.TapAttack())
        assertEquals(Expect.EnterSceneStable(Scene.CARD_SELECT, MIN_STABLE_FRAMES), e.expect)
        assertEquals(8000L, e.timeoutMs)
    }

    /**
     * 补测（B 项自查发现）：expectationOf 里 TapMasterSkill 是独立的 when 分支，
     * 和 TapSkill 的逻辑长得一样但是两段不同代码——之前完全没有测试覆盖，把
     * `if (step.hasTarget)` 改成 `if (false)` 照绿。御主技能和从者技能分开测。
     */
    @Test
    fun `御主技能无目标期待离开技能阶段`() {
        val e = expectationOf(QueueStep.TapMasterSkill(slot = 1, hasTarget = false))
        assertEquals(Expect.LeaveScene(Scene.SKILL_PHASE), e.expect)
        assertEquals(8000L, e.timeoutMs)
    }

    @Test
    fun `御主技能有目标期待进入目标选择`() {
        val e = expectationOf(QueueStep.TapMasterSkill(slot = 1, hasTarget = true))
        assertEquals(Expect.EnterScene(Scene.TARGET_SELECT), e.expect)
        assertEquals(8000L, e.timeoutMs)
    }

    @Test
    fun `点目标期待进入技能阶段且画面稳定`() {
        val e = expectationOf(QueueStep.TapTarget(3))
        assertEquals(Expect.EnterSceneStable(Scene.SKILL_PHASE, MIN_STABLE_FRAMES), e.expect)
        assertEquals(8000L, e.timeoutMs)
    }

    /**
     * spec §5.3：前两张卡没有独立期待，只有第三张有。
     * 这是 §5.4 架构决定的已知代价，不是缺陷——不要"修复"它。
     */
    @Test
    fun `前两张卡没有独立期待第三张才有`() {
        val any = AxisAction.Pick(PickType.ANY, null)
        val first = expectationOf(QueueStep.TapCard(any, 1))
        val second = expectationOf(QueueStep.TapCard(any, 2))
        assertEquals(Expect.None, first.expect)
        assertEquals(0L, first.timeoutMs)
        assertEquals(Expect.None, second.expect)
        assertEquals(0L, second.timeoutMs)
        val third = expectationOf(QueueStep.TapCard(any, 3))
        assertEquals(Expect.LeaveScene(Scene.CARD_SELECT), third.expect)
        assertEquals(10000L, third.timeoutMs)
    }

    /**
     * 回合边界的上限是 120 秒（裁定 R38，spec §5.3）。
     *
     * 钉死字面量而不是 `assertTrue(e.timeoutMs > 60_000)`：这个值是一次**权衡**
     * （宽到正常宝具演出 + 波次转场碰不到，又不是无上限），任何改动都该在这里
     * 显式重新做一次决定。R38 之前这一格是 `Long.MAX_VALUE`，而"无上限"意味着
     * 回合边界上的兜底桶 `ANIMATING`（掉线弹窗之类）会让主循环无声挂死——
     * 所以下面那条断言同时也是"不许改回 Long.MAX_VALUE"的守卫。
     */
    @Test
    fun `回合边界的超时上限是 120 秒`() {
        val e = expectationOf(QueueStep.TurnBoundary(1))
        assertEquals(Expect.EnterScene(Scene.SKILL_PHASE), e.expect)
        assertEquals(120_000L, e.timeoutMs)
    }

    @Test
    fun `回合边界上限远大于三个宝具加波次转场`() {
        val timeout = expectationOf(QueueStep.TurnBoundary(1)).timeoutMs
        assertTrue("回合边界上限 $timeout ms 不够跑完三个宝具 + 一次波次转场", timeout >= 90_000L)
    }

    @Test
    fun `御主展开期待菜单已展开`() {
        val e = expectationOf(QueueStep.TapMasterExpand())
        assertEquals(Expect.Probed(Probe.MasterMenuExpanded), e.expect)
        assertEquals(5000L, e.timeoutMs)
    }

    // ---- 子项目 C：换人各步的期待（C spec 第七节） ----------------------------

    @Test
    fun `打开换人面板的御主技能期待进入 ORDER_CHANGE`() {
        val e = expectationOf(QueueStep.TapMasterSkill(slot = 3, hasTarget = false, opensOrderChange = true))
        assertEquals(Expect.EnterScene(Scene.ORDER_CHANGE), e.expect)
        assertEquals(8000L, e.timeoutMs)
    }

    @Test
    fun `点换下卡期待该卡出现选取标记`() {
        val e = expectationOf(QueueStep.TapOrderCard(3))
        assertEquals(Expect.Probed(Probe.OrderCardSelected(3)), e.expect)
        assertEquals(5000L, e.timeoutMs)
    }

    /** 换上卡那一步看的是按钮亮没亮——它蕴含「两张都选中」，也是下一步的前置（C spec 决定 2）。 */
    @Test
    fun `点换上卡期待进行更替变亮`() {
        val e = expectationOf(QueueStep.TapOrderCard(4))
        assertEquals(Expect.Probed(Probe.OrderConfirmEnabled), e.expect)
        assertEquals(5000L, e.timeoutMs)
    }

    @Test
    fun `进行更替之后期待 SKILL_PHASE 且画面稳定`() {
        val e = expectationOf(QueueStep.TapOrderConfirm())
        assertEquals(Expect.EnterSceneStable(Scene.SKILL_PHASE, MIN_STABLE_FRAMES), e.expect)
        assertEquals(10_000L, e.timeoutMs)
    }

    @Test
    fun `opensOrderChange 默认关闭时御主技能期待不变`() {
        assertEquals(Expect.LeaveScene(Scene.SKILL_PHASE), expectationOf(QueueStep.TapMasterSkill(1, false)).expect)
        assertEquals(Expect.EnterScene(Scene.TARGET_SELECT), expectationOf(QueueStep.TapMasterSkill(1, true)).expect)
    }

    /**
     * 卡号只能是 1..6——面板上就这么六张。越界的卡号会一路变成
     * `Probe.OrderCardSelected(card)`（它自己不查范围）和 `Rois.orderCard(card)` 的坐标，
     * 拦在产生它的这一步最便宜。
     */
    @Test
    fun `换人卡号越界直接抛`() {
        assertThrows(IllegalArgumentException::class.java) { QueueStep.TapOrderCard(0) }
        assertThrows(IllegalArgumentException::class.java) { QueueStep.TapOrderCard(7) }
    }

    /**
     * 打开换人面板的那一下御主技能不可能同时带目标——期待表里这两支是互斥的
     * （`opensOrderChange` 排在 `hasTarget` 前面，同时为真时 `hasTarget` 会被静默吞掉）。
     * 拦在构造处，别让一个自相矛盾的步走进队列。
     */
    @Test
    fun `打开换人面板的御主技能不许带目标`() {
        assertThrows(IllegalArgumentException::class.java) {
            QueueStep.TapMasterSkill(3, hasTarget = true, opensOrderChange = true)
        }
    }

    /** C spec 决定 2：一条 orderChange 展开成五步，御主技能位默认 3。 */
    @Test
    fun `orderChange 展开成五条`() {
        val axis = AxisParser.parse(
            """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
               "turns":[{"actions":[{"op":"orderChange","field":2,"bench":1},{"op":"attack"},
                 {"op":"pick","slot":1},{"op":"pick","slot":2},{"op":"pick","slot":3}]}]}"""
        )
        val q = compileAxis(axis).map { it.stripOrigin() }
        assertEquals(
            listOf(
                QueueStep.TapMasterExpand(),
                QueueStep.TapMasterSkill(slot = 3, hasTarget = false, opensOrderChange = true),
                QueueStep.TapOrderCard(2),
                QueueStep.TapOrderCard(4),
                QueueStep.TapOrderConfirm(),
            ),
            q.take(5),
        )
        // 五步的 origin 都指向同一个动作，停机报告才能说「回合 1 动作 1」
        assertTrue(compileAxis(axis).take(5).all { it.origin == StepOrigin(1, 0) })
    }

    @Test
    fun `orderChange 的 slot 进 TapMasterSkill`() {
        val axis = AxisParser.parse(
            """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
               "turns":[{"actions":[{"op":"orderChange","field":1,"bench":3,"slot":2},{"op":"attack"},
                 {"op":"pick","slot":1},{"op":"pick","slot":2},{"op":"pick","slot":3}]}]}"""
        )
        val q = compileAxis(axis).map { it.stripOrigin() }
        assertEquals(QueueStep.TapMasterSkill(slot = 2, hasTarget = false, opensOrderChange = true), q[1])
        assertEquals(QueueStep.TapOrderCard(6), q[3])
    }

    /**
     * 子项目 E 五种新步的期待表（E spec 六、plan Task 5 引擎规则表），逐格钉死。
     *
     * 点头像、点 ×、点返回之后都是「场景对且画面静下来」：状态窗与选卡界面的开合都是动画，
     * 只认场景会在动画中途放行下一枪（D1 同一类问题）。不点击的两步给 None + 8000，
     * 8000 只给主循环的卡死守卫用（`isStuckBeforeTap`）。
     */
    @Test
    fun `取参考图与先看牌各步的期待`() {
        assertEquals(
            Expectation(Expect.EnterSceneStable(Scene.SERVANT_DETAIL, MIN_STABLE_FRAMES), 8000L),
            expectationOf(QueueStep.TapPortrait(3)),
        )
        assertEquals(Expectation(Expect.None, 8000L), expectationOf(QueueStep.CaptureReference(3)))
        assertEquals(
            Expectation(Expect.EnterSceneStable(Scene.SKILL_PHASE, MIN_STABLE_FRAMES), 8000L),
            expectationOf(QueueStep.TapCloseDetail()),
        )
        assertEquals(Expectation(Expect.None, 8000L), expectationOf(QueueStep.PeekCheck(emptyList())))
        assertEquals(
            Expectation(Expect.EnterSceneStable(Scene.SKILL_PHASE, MIN_STABLE_FRAMES), 8000L),
            expectationOf(QueueStep.TapBack()),
        )
    }

    /**
     * 子项目 E（E spec E5 那张表）：选目标后紧跟加速时，选目标只等目标框关掉，「回到技能界面且静止」
     * 这条等待交给紧跟的加速步；不跟加速时原样（见 `点目标期待进入技能阶段且画面稳定`）。超时都是 8000。
     */
    @Test
    fun `加速相关两步的期待`() {
        assertEquals(
            Expectation(Expect.LeaveScene(Scene.TARGET_SELECT), 8000L),
            expectationOf(QueueStep.TapTarget(3, followedBySpeedUp = true)),
        )
        assertEquals(
            Expectation(Expect.EnterSceneStable(Scene.SKILL_PHASE, MIN_STABLE_FRAMES), 8000L),
            expectationOf(QueueStep.TapTarget(3, followedBySpeedUp = false)),
        )
        assertEquals(
            Expectation(Expect.EnterSceneStable(Scene.SKILL_PHASE, MIN_STABLE_FRAMES), 8000L),
            expectationOf(QueueStep.TapSpeedUp()),
        )
    }
}
