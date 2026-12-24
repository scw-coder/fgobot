package fgobot.script

import fgobot.vision.Card
import fgobot.vision.CardSnapshot
import fgobot.vision.CardType
import fgobot.vision.Rois
import fgobot.vision.Scene
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTest {

    private val FRAME = 100L

    private fun referenceAxis(): Axis = AxisParser.parse(
        checkNotNull(javaClass.classLoader.getResourceAsStream("reference-axis.json"))
            .bufferedReader().readText()
    )

    private fun cards(vararg types: CardType) = CardSnapshot(
        commandCards = types.mapIndexed { i, t ->
            Card(i + 1, t, Card.OWNER_UNKNOWN, isNoble = false, confidence = 0.9f)
        },
        nobleCards = (1..3).map {
            Card(it, CardType.BUSTER, owner = it, isNoble = true, confidence = 0.9f)
        },
    )

    private fun drive(
        scenes: List<Scene>,
        axis: Axis,
        snapshot: CardSnapshot,
    ): Pair<List<TapPoint>, Decision> {
        var cursor = Cursor(compileAxis(axis))
        val taps = mutableListOf<TapPoint>()
        var last: Decision = Decision.Wait(cursor)
        for (scene in scenes) {
            var progressed = true
            // 一帧内引擎可能连续推进多步（NeedCards 之后立刻可以点卡），
            // 循环到它要求等下一帧为止
            while (progressed) {
                progressed = false
                when (val d = Engine.decide(scene, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)) {
                    is Decision.Tap -> { taps += d.point; cursor = d.next; progressed = true }
                    is Decision.NeedCards -> { cursor = d.next.copy(snapshot = snapshot); progressed = true }
                    // 当作主循环已截到参考图（截不到的那一支是 FrameProcessor 的事，见 FrameProcessorTest）
                    is Decision.NeedReference -> { cursor = d.next; progressed = true }
                    is Decision.Wait -> { cursor = d.next; last = d }
                    is Decision.Halt -> return taps to d
                    Decision.Done -> return taps to Decision.Done
                }
            }
        }
        return taps to last
    }

    private fun center(r: fgobot.vision.Roi) = TapPoint(r.x + r.w / 2, r.y + r.h / 2)

    /** 参考轴回合 1 的完整点击序列（spec §4.1 + §5.1）。 */
    @Test
    fun `参考轴回合一吐出正确的点击序列`() {
        val axis = referenceAxis()
        val snapshot = cards(CardType.QUICK, CardType.BUSTER, CardType.ARTS, CardType.BUSTER, CardType.ARTS)
        val scenes = listOf(
            Scene.SKILL_PHASE,      // 点 3 号从者技能 2（无目标）
            Scene.ANIMATING,        // 技能动画 -> 期待「离开 SKILL_PHASE」满足
            Scene.SKILL_PHASE,      // 点 1 号从者技能 3（有目标）
            Scene.TARGET_SELECT,    // 点目标 3
            Scene.SKILL_PHASE,      // 点 2 号从者技能 3（有目标）
            Scene.TARGET_SELECT,    // 点目标 3
            Scene.SKILL_PHASE,      // 点攻击
            Scene.CARD_SELECT,      // NeedCards -> 点三张
            Scene.ANIMATING,        // 离开选卡，回合结束
            Scene.SKILL_PHASE,      // 回合 2 开始
        )
        val (taps, _) = drive(scenes, axis, snapshot)
        assertEquals(
            listOf(
                center(Rois.servantSkill(3, 2)),
                center(Rois.servantSkill(1, 3)),
                center(Rois.targetBox(3)),
                center(Rois.servantSkill(2, 3)),
                center(Rois.targetBox(3)),
                center(Rois.ANCHOR_ATTACK),
                center(Rois.nobleCard(3)),
                center(Rois.commandCard(1)),   // ANY -> 最左未点
                center(Rois.commandCard(2)),   // ANY -> 次左未点
            ),
            taps.take(9),
        )
    }

    /** 动画中一律等待，绝不点击（总 spec §4.3：宁可停下来，也不能盲点）。 */
    @Test
    fun `动画与波次转场一律等待不点击`() {
        val axis = referenceAxis()
        val (taps, _) = drive(
            listOf(Scene.ANIMATING, Scene.WAVE_TRANSITION, Scene.ANIMATING),
            axis,
            cards(CardType.BUSTER, CardType.BUSTER, CardType.BUSTER, CardType.BUSTER, CardType.BUSTER),
        )
        assertTrue("动画/转场帧上不得有任何点击，实际发了 ${taps.size} 次", taps.isEmpty())
    }

    @Test
    fun `技能步骤只在要求的场景下点`() {
        val axis = referenceAxis()
        val cursor = Cursor(compileAxis(axis)) // index0 = TapSkill(3,2)，要求 SKILL_PHASE
        for (scene in listOf(Scene.CARD_SELECT, Scene.TARGET_SELECT)) {
            val d = Engine.decide(scene, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
            assertEquals("场景不是 SKILL_PHASE 时绝不能点技能，实际喂的场景是 $scene", Decision.Wait(cursor), d)
        }
    }

    @Test
    fun `一帧误判不会跨越回合边界后接着发出点击`() {
        val axis = referenceAxis()
        val steps = compileAxis(axis)
        val lastCardIndex = steps.indexOfFirst { it is QueueStep.TapCard && it.ordinal == 3 }
        val boundaryIndex = steps.indexOfFirst { it is QueueStep.TurnBoundary }
        val cursor = Cursor(steps, index = lastCardIndex, phase = Phase.AWAITING, picked = setOf(1, 2))
        val d = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
        assertTrue("跨过回合边界的那一帧绝不能同时发出点击，实际是 $d", d is Decision.Wait)
        val next = (d as Decision.Wait).next
        assertEquals("回合边界应当已经跨过（第三张卡满足 + TurnBoundary 满足）", boundaryIndex + 1, next.index)
        assertEquals(2, next.turnNo)
        assertEquals("跨过边界必须清空上一回合已点的卡位", emptySet<Int>(), next.picked)
    }

    /**
     * 超时停机，且必须报出正确的步号（spec §5.2，总 spec §7.0）。
     *
     * 故意从第 3 步（而不是第 0 步）开始停机——第 0 步是 `HaltReason` 的默认/
     * 初始值经常也长这样的位置，`stepIndex` 若被实现偷懒钉死成某个固定值
     * （最典型就是 0），恰好从第 0 步触发的场景根本测不出来。非零步号才能
     * 确认停机报告里的 stepIndex/origin 真的跟着游标走，而不是巧合对上。
     *
     * `expected` 用整串 `assertEquals` 而不是 `contains`（I4）："点击后进入" 和
     * "点击后离开" 都含 "TARGET_SELECT" 这个子串——子串断言分不清 `EnterScene`
     * 和 `LeaveScene` 两种措辞互换，会让停机报告说反方向却测不出来。
     */
    @Test
    fun `期待超时在正确的步号上停机`() {
        val axis = referenceAxis()
        val steps = compileAxis(axis)
        val startIndex = 3 // TapSkill(servant=2, slot=3, hasTarget=true)
        var cursor = Cursor(steps, index = startIndex)
        val tap = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, FRAME) as Decision.Tap
        cursor = tap.next
        // 场景一直不变（没能进入 TARGET_SELECT），且已过 8001ms（超过 8000ms 超时）
        val d = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 8001L, FRAME)
        assertTrue("超时应当停机，实际是 $d", d is Decision.Halt)
        val r = (d as Decision.Halt).reason
        assertEquals(startIndex, r.stepIndex)
        assertEquals(steps[startIndex].origin, r.origin)
        assertEquals(StepOrigin(turnNo = 1, actionIndex = 2), r.origin)
        assertEquals("expected measures EnterScene 分支，contains 分不清进入/离开", "点击后进入 TARGET_SELECT", r.expected)
        assertTrue("要说清实际什么：${r.actual}", r.actual.contains("SKILL_PHASE"))
    }

    /** 静置期内不得核对期待——否则会把点击落地前的旧帧当成"已变化"（spec §5.3）。 */
    @Test
    fun `静置期内一律等待不核对期待`() {
        val axis = referenceAxis()
        var cursor = Cursor(compileAxis(axis))
        cursor = (Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, FRAME) as Decision.Tap).next
        // 静置是 max(300, 2*100)=300ms；才过 100ms
        val d = Engine.decide(Scene.ANIMATING, MIN_STABLE_FRAMES, cursor, 100L, FRAME)
        // 只断言 d is Decision.Wait 抓不住「期待被提前核对、游标已经推进」——
        // 那条被改坏的路径同样返回 Decision.Wait（只是携带的游标不同）。
        // 必须比整个 Decision.Wait(cursor) 相等，游标一旦被推进就立刻暴露。
        assertEquals(
            "静置期内必须原地等待——只断言返回类型是 Wait 抓不住「期待被提前核对、游标已推进」，" +
                "因为那条路径也返回 Wait（本项目「测试跑绿但验的不是它声称要验的东西」的第 N 次）",
            Decision.Wait(cursor),
            d,
        )
    }

    /**
     * UNKNOWN 累计超阈值才停机，偶发几帧要容忍（总 spec §7）。
     *
     * 故意从非零步号（第 2 步）开始——同上一条超时测试的道理，stepIndex 若被
     * 偷懒钉死成某个固定值，从第 0 步触发的场景根本测不出来。
     */
    @Test
    fun `连续UNKNOWN超阈值才停机`() {
        val axis = referenceAxis()
        val steps = compileAxis(axis)
        val stopIndex = 2 // TapTarget(target=3)
        var cursor = Cursor(steps, index = stopIndex)
        repeat(Engine.UNKNOWN_LIMIT - 1) {
            val d = Engine.decide(Scene.UNKNOWN, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
            assertTrue("第 ${it + 1} 帧 UNKNOWN 不该停机", d is Decision.Wait)
            cursor = (d as Decision.Wait).next
        }
        val d = Engine.decide(Scene.UNKNOWN, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
        assertTrue("累计到阈值应当停机，实际是 $d", d is Decision.Halt)
        val r = (d as Decision.Halt).reason
        assertEquals(stopIndex, r.stepIndex)
        assertEquals(steps[stopIndex].origin, r.origin)
    }

    @Test
    fun `UNKNOWN 阈值钉在实测选定的值上`() {
        assertEquals(
            "总 spec §7 规定连续 30 帧无法识别即报错（约 3 秒）。改这个值要连带重新考虑" +
                "「等多久算卡死」与「偶发遮挡容忍度」的平衡，不该顺手改",
            30,
            Engine.UNKNOWN_LIMIT,
        )
    }

    @Test
    fun `一帧可识别就清零UNKNOWN计数`() {
        val axis = referenceAxis()
        var cursor = Cursor(compileAxis(axis))
        repeat(Engine.UNKNOWN_LIMIT - 1) {
            cursor = (Engine.decide(Scene.UNKNOWN, MIN_STABLE_FRAMES, cursor, 5000L, FRAME) as Decision.Wait).next
        }
        // 一帧正常场景
        cursor = (Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, FRAME) as Decision.Tap).next
        // 再来一帧 UNKNOWN 不该立刻停机
        val d = Engine.decide(Scene.UNKNOWN, MIN_STABLE_FRAMES, cursor, 100L, FRAME)
        assertTrue("计数应已清零，实际是 $d", d is Decision.Wait)
    }

    /**
     * 游标跨过队列末尾之后，引擎给出 `Done`。
     *
     * 这里只钉引擎这一层的信号本身。`Done` 该被**怎么解读**不归引擎管：按裁定
     * R37，编译出来的队列必以 `TurnBoundary` 结尾、而跨过它的唯一条件是
     * `scene == SKILL_PHASE`，所以"轴用尽"必然意味着"战斗仍在继续"，主循环
     * （`BattleLoop` 的 `FrameProcessor.axisExhausted`）把它判为**停机报警**
     * 而不是正常收尾。spec §5.6 里那条说"轴跑完 → 正常停机"的行已随该裁定删除。
     *
     * 场景表比"最后一次点击/推进"多喂了一帧（C2 之后，跨过最后一个回合边界的
     * 那次调用只会 `Wait`，不会在同一次调用里顺带发现"已经跑完了"——`Done`
     * 只在下一次外部调用、检查到 `cursor.finished` 时才会出现）。这不是削弱
     * 断言：点击序列/`Done` 本身一个字都没改，只是多给驱动器一次机会去问。
     */
    @Test
    fun `轴跑完返回Done`() {
        val axis = AxisParser.parse(
            """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
               "turns":[{"actions":[{"op":"attack"},{"op":"pick","slot":1},
                 {"op":"pick","slot":2},{"op":"pick","slot":3}]}]}"""
        )
        val snapshot = cards(CardType.BUSTER, CardType.ARTS, CardType.QUICK, CardType.BUSTER, CardType.ARTS)
        val (_, last) = drive(
            listOf(Scene.SKILL_PHASE, Scene.CARD_SELECT, Scene.ANIMATING, Scene.SKILL_PHASE, Scene.SKILL_PHASE),
            axis, snapshot,
        )
        assertEquals(Decision.Done, last)
    }

    @Test
    fun `战斗结束时停机并说明执行到哪一步`() {
        val axis = referenceAxis()
        val steps = compileAxis(axis)
        // 原来用 index 2（TapTarget）。D1 修法 (b) 之后 TapTarget 走的是
        // EnterSceneStable，这条测试要覆盖的 LeaveScene 分支就没了，故改用
        // 第三张卡——它仍是 LeaveScene，且步号同样非 0（钉死成 0 照样测得出来）。
        val stopIndex = 8 // TapCard(ordinal=3)，期待 LeaveScene(CARD_SELECT)
        assertTrue("index 8 应当是第三张卡，实际是 ${steps[stopIndex]}",
            steps[stopIndex].let { it is QueueStep.TapCard && it.ordinal == 3 })
        val cursor = Cursor(steps, index = stopIndex)
        val d = Engine.decide(Scene.BATTLE_END, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
        assertTrue(d is Decision.Halt)
        val r = (d as Decision.Halt).reason
        assertEquals("要报对是哪一步", stopIndex, r.stepIndex)
        assertEquals(steps[stopIndex].origin, r.origin)
        assertEquals("HaltReason.step 也要能定位到具体是哪一步", steps[stopIndex], r.step)
        assertEquals("LeaveScene 分支的措辞", "点击后离开 CARD_SELECT", r.expected)
        assertEquals(
            "步号必须是 1-based（R7），且要说明是战斗结束而不是失败",
            "战斗结束（BATTLE_END），轴执行到第 1 回合第 9 步",
            r.actual,
        )
    }

    /**
     * 回合边界必须清空 picked——否则新回合第一张 ANY 会被上一回合"已点过"的卡位卡住
     * （spec §5.4）。`参考轴回合一吐出正确的点击序列`只断言 `taps.take(9)`，全部落在
     * 回合 1 以内，测不出这件事；这里直接摆好一个"picked 非空、即将跨过回合边界"
     * 的游标，只看这一步本身有没有把它清空。
     */
    @Test
    fun `回合边界清空已点卡位`() {
        val axis = referenceAxis()
        val steps = compileAxis(axis)
        val boundaryIndex = steps.indexOfFirst { it is QueueStep.TurnBoundary }
        val cursor = Cursor(steps, index = boundaryIndex, picked = setOf(1, 2))
        val next = when (val d = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)) {
            is Decision.Tap -> d.next
            is Decision.NeedCards -> d.next
            is Decision.Wait -> d.next
            else -> error("意外的 Decision: $d")
        }
        assertEquals("跨过回合边界必须清空上一回合已点的卡位", emptySet<Int>(), next.picked)
    }

    /**
     * 回合边界只有场景真的回到 SKILL_PHASE 才能推进——否则等于在动画播放中
     * "盲进"到下一回合（总 spec §4.3：宁可停下来，也不能盲点/盲进）。
     */
    @Test
    fun `回合边界场景不是SKILL_PHASE时原地等待`() {
        val axis = referenceAxis()
        val steps = compileAxis(axis)
        val boundaryIndex = steps.indexOfFirst { it is QueueStep.TurnBoundary }
        val cursor = Cursor(steps, index = boundaryIndex, phase = Phase.READY)
        val d = Engine.decide(Scene.ANIMATING, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
        assertEquals(
            "场景还没回到 SKILL_PHASE 之前，回合边界绝不能推进",
            Decision.Wait(cursor),
            d,
        )
    }

    /**
     * 宝具卡在独立的一行，不占命令卡的 1..5 卡位——点它不该往 `picked` 里塞
     * 任何东西（spec §5.4）。参考轴回合一里宝具卡是第一张，之后只有两条 ANY，
     * 两条都往最左边的空位落，就算宝具卡污染了 `picked`（比如塞进从者号 3），
     * 也刚好不会撞上 1、2 号命令卡——現有测试测不出这个方向的坏。
     */
    @Test
    fun `点宝具卡不占用命令卡的已点集合`() {
        val axis = referenceAxis()
        val steps = compileAxis(axis)
        val nobleIndex = steps.indexOfFirst { it is QueueStep.TapCard && it.pick is AxisAction.PickNoble }
        val snapshot = cards(CardType.BUSTER, CardType.BUSTER, CardType.BUSTER, CardType.BUSTER, CardType.BUSTER)
        val cursor = Cursor(steps, index = nobleIndex, snapshot = snapshot)
        val d = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, cursor, 5000L, FRAME) as Decision.Tap
        assertEquals("点宝具卡不该往 picked 里塞任何命令卡卡位", emptySet<Int>(), d.next.picked)
    }

    /** 首次进入选卡要先要卡，不能凭空点（spec §5.4）。 */
    @Test
    fun `首次进入选卡先要卡快照`() {
        val axis = referenceAxis()
        var cursor = Cursor(compileAxis(axis))
        // 快进到 TapAttack 之后
        cursor = cursor.copy(index = compileAxis(axis).indexOfFirst { it is QueueStep.TapCard })
        val d = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
        assertTrue("没有快照时必须先 NeedCards，实际是 $d", d is Decision.NeedCards)
    }

    /**
     * 没有快照、且画面根本不是选卡界面时，只能等待，不能假装"这就是选卡界面、
     * 需要读卡"（spec §5.4）——`NeedCards` 这个信号本身就意味着"当前这一帧是
     * 选卡画面，请读它"，滥发会让主循环拿一帧不相干的画面去读卡。
     */
    @Test
    fun `选卡步骤在非选卡场景下原地等待不索要快照`() {
        val axis = referenceAxis()
        val steps = compileAxis(axis)
        val cardIndex = steps.indexOfFirst { it is QueueStep.TapCard }
        val cursor = Cursor(steps, index = cardIndex, phase = Phase.READY)
        val d = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
        assertEquals(Decision.Wait(cursor), d)
    }

    /**
     * `CardResolver` 找不到轴指定的卡型时会抛 `CardNotFoundException`（spec §12.3：
     * 找不到就停机，不兜底）；`Engine` 必须接住它转成 `Halt`，而不是让异常裸奔到
     * 上层——这条路径在本文件里此前完全没有测试覆盖过。
     */
    @Test
    fun `找不到指定卡型时停机而不是崩溃`() {
        val axis = AxisParser.parse(
            """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
               "turns":[{"actions":[{"op":"attack"},{"op":"pick","type":"ARTS"},
                 {"op":"pick","type":"ARTS"},{"op":"pick","type":"ARTS"}]}]}"""
        )
        val steps = compileAxis(axis)
        val cardIndex = steps.indexOfFirst { it is QueueStep.TapCard }
        // 五张全 BUSTER，轴要 ARTS——一张都找不到
        val snapshot = cards(CardType.BUSTER, CardType.BUSTER, CardType.BUSTER, CardType.BUSTER, CardType.BUSTER)
        val cursor = Cursor(steps, index = cardIndex, snapshot = snapshot)
        val d = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
        assertTrue("找不到 ARTS 卡应当停机，实际是 $d", d is Decision.Halt)
        val r = (d as Decision.Halt).reason
        assertEquals(cardIndex, r.stepIndex)
        assertEquals(steps[cardIndex].origin, r.origin)
        assertTrue("要说清是没找到卡：${r.actual}", r.actual.contains("ARTS"))
    }

    /**
     * 引擎自己记已点卡位，不问画面（spec §5.4）。
     *
     * 断言收紧为"确实发生了 9 次点击、且最后三次精确落在 nobleCard(3)/
     * commandCard(1)/commandCard(2)"（I5）——原断言只查
     * `taps.takeLast(3).toSet().size == 3`：如果引擎从来没有真的索要过快照、
     * 一张卡都没点，`taps` 会停在 `[skill, target, attack]` 这三个点上，
     * `takeLast(3)` 拿到的还是这三个互不相同的位置，断言照样通过——测试名
     * 承诺"三张卡不重复"，实际验的是"最后三次点击互不相同"，压根没验证
     * 那三次点击是不是卡。
     */
    @Test
    fun `三张卡不会重复点同一张`() {
        val axis = referenceAxis()
        // 五张全 BUSTER，两条 ANY 若不记 picked 会连点同一张
        val snapshot = cards(CardType.BUSTER, CardType.BUSTER, CardType.BUSTER, CardType.BUSTER, CardType.BUSTER)
        val (taps, _) = drive(
            listOf(Scene.SKILL_PHASE, Scene.ANIMATING, Scene.SKILL_PHASE, Scene.TARGET_SELECT,
                   Scene.SKILL_PHASE, Scene.TARGET_SELECT, Scene.SKILL_PHASE, Scene.CARD_SELECT),
            axis, snapshot,
        )
        assertEquals("必须先发生 6 次技能/目标/攻击点击，再加 3 次真实的选卡点击", 9, taps.size)
        assertEquals(
            listOf(center(Rois.nobleCard(3)), center(Rois.commandCard(1)), center(Rois.commandCard(2))),
            taps.takeLast(3),
        )
    }

    /** decide 不得改传入的 Cursor（纯函数不变量）。 */
    @Test
    fun `decide 不修改传入的游标`() {
        val axis = referenceAxis()
        val cursor = Cursor(compileAxis(axis))
        val before = cursor.copy()
        Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
        assertEquals("decide 必须是纯函数，否则离线驱动测试全部失去意义", before, cursor)
    }

    @Test
    fun `静置下限钉在实测选定的值上`() {
        assertEquals(
            "spec §5.3：截屏 17~26ms、主循环约 100ms，静置太短会把点击落地前的旧帧" +
                "当成已变化——这个下限不该顺手改",
            300L,
            SETTLE_MIN_MS,
        )
    }

    /**
     * `帧周期极小时`静置仍不能低于 `SETTLE_MIN_MS`（I3，跟上面钉值测试配套：
     * 值由那条守，`max()` 有没有真的在生效由这条守）。
     */
    @Test
    fun `帧周期极小时静置仍不低于下限`() {
        val axis = referenceAxis()
        val tinyFrame = 50L
        var cursor = Cursor(compileAxis(axis))
        cursor = (Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, tinyFrame) as Decision.Tap).next
        // 静置应为 max(300, 2*50)=300ms；才过 250ms，理应仍在原地等待
        val d = Engine.decide(Scene.ANIMATING, MIN_STABLE_FRAMES, cursor, 250L, tinyFrame)
        assertEquals(Decision.Wait(cursor), d)
    }

    /**
     * 静置时长取 `max(SETTLE_MIN_MS, 2×帧周期)`，不是恒为 `SETTLE_MIN_MS`。
     *
     * 本文件所有其它测试都用 `FRAME=100`（2×100=200 < 300），`max()` 因此恒定
     * 落在 300 那一侧——测不出这个 max 到底有没有真的在比较帧周期，还是压根
     * 就写死成了常量。这里换一个更大的帧周期（200ms，2×200=400 > 300）单独钉住。
     */
    @Test
    fun `静置时长跟着帧周期走而不是恒为下限`() {
        val axis = referenceAxis()
        val slowFrame = 200L
        var cursor = Cursor(compileAxis(axis))
        cursor = (Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, slowFrame) as Decision.Tap).next
        // 静置应为 max(300, 2*200)=400ms；才过 350ms，理应仍在原地等待
        val d = Engine.decide(Scene.ANIMATING, MIN_STABLE_FRAMES, cursor, 350L, slowFrame)
        assertEquals(Decision.Wait(cursor), d)
    }

    /**
     * `Expect.Probed(Probe.MasterMenuExpanded)` 在引擎这一层恒不满足（判据在识别层，
     * 由 app 的 `advanceOnProbe` 补判，见 Engine.kt 的 settle() 注释）。
     * 这里只钉住"引擎侧恒不满足"这件事本身——它应当一直等到超时，
     * 而不是意外被判定成"永远满足"（那会让御主技能步骤空点过去）或抛异常。
     */
    @Test
    fun `御主菜单展开期待暂时恒不满足只能等到超时`() {
        val axis = AxisParser.parse(
            """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
               "turns":[{"actions":[{"op":"masterSkill","slot":1},{"op":"attack"},
                 {"op":"pick","slot":1},{"op":"pick","slot":2},{"op":"pick","slot":3}]}]}"""
        )
        val steps = compileAxis(axis)
        var cursor = Cursor(steps)
        // masterSkill 展开成 TapMasterExpand + TapMasterSkill 两步，第 0 步是 TapMasterExpand
        val tap = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, FRAME) as Decision.Tap
        cursor = tap.next
        // 御主菜单展开前后场景都是 SKILL_PHASE，本就无法用 Scene 判定——超时前只能一直等
        val stillWaiting = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 4999L, FRAME)
        assertTrue("超时之前应当一直 Wait，实际是 $stillWaiting", stillWaiting is Decision.Wait)
        val timedOut = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, cursor, 5000L, FRAME)
        assertTrue("超时后应当停机，实际是 $timedOut", timedOut is Decision.Halt)
        assertTrue(
            "要说明是菜单没展开：${(timedOut as Decision.Halt).reason.expected}",
            timedOut.reason.expected.contains("菜单"),
        )
        // 整句钉死，而不止 contains("菜单")：describeExpect 的 Probed 分支现在有三个
        // probe，串错了行照样能包含"菜单"两个字。
        assertEquals("点击后御主二级菜单展开", (timedOut as Decision.Halt).reason.expected)
    }

    /**
     * [Engine.requiredScene] 是 C1 守卫的知识来源，Task 12 起主循环也拿它写停机报文
     * （"始终没等到 SKILL_PHASE"）。这里逐个钉死映射：C1 的行为测试只能证明"场景不
     * 匹配就不点"，证明不了"这一步要求的到底是哪个场景"——比如把 `TapTarget` 错写成
     * `SKILL_PHASE`，驱动测试里目标选择框弹出后场景是 `TARGET_SELECT`、那一步会被
     * 一直挡着不点，症状是"卡住"而不是"点错"，很容易被当成别的问题。
     */
    @Test
    fun `每一步要求的场景`() {
        assertEquals(Scene.SKILL_PHASE, Engine.requiredScene(QueueStep.TapSkill(1, 1, false)))
        assertEquals(Scene.SKILL_PHASE, Engine.requiredScene(QueueStep.TapMasterExpand()))
        assertEquals(Scene.SKILL_PHASE, Engine.requiredScene(QueueStep.TapMasterSkill(1, false)))
        assertEquals(Scene.ORDER_CHANGE, Engine.requiredScene(QueueStep.TapOrderCard(1)))
        assertEquals(Scene.ORDER_CHANGE, Engine.requiredScene(QueueStep.TapOrderConfirm()))
        assertEquals(Scene.SKILL_PHASE, Engine.requiredScene(QueueStep.TapMasterSkill(3, false, opensOrderChange = true)))
        assertEquals(Scene.SKILL_PHASE, Engine.requiredScene(QueueStep.TapAttack()))
        assertEquals(Scene.TARGET_SELECT, Engine.requiredScene(QueueStep.TapTarget(1)))
        assertEquals(
            Scene.CARD_SELECT,
            Engine.requiredScene(QueueStep.TapCard(AxisAction.Pick(slot = 1), 1)),
        )
        // TurnBoundary 不点击，没有"要求的场景"——它靠 decide() 里单独那一支推进
        assertNull(Engine.requiredScene(QueueStep.TurnBoundary(1)))
        // 子项目 E。CaptureReference / PeekCheck 不点击，但同样只认这个场景：decide() 里单独那一支
        // 拿它守卫，卡死报文（stuckReason）拿它说「在等哪个场景」
        assertEquals(Scene.SKILL_PHASE, Engine.requiredScene(QueueStep.TapPortrait(3)))
        assertEquals(Scene.SERVANT_DETAIL, Engine.requiredScene(QueueStep.CaptureReference(3)))
        assertEquals(Scene.SERVANT_DETAIL, Engine.requiredScene(QueueStep.TapCloseDetail()))
        assertEquals(Scene.CARD_SELECT, Engine.requiredScene(QueueStep.PeekCheck(emptyList())))
        assertEquals(Scene.CARD_SELECT, Engine.requiredScene(QueueStep.TapBack()))
        // 子项目 E 的加速点击**是**点击，但不认某一个场景：演出中途可能是 ANIMATING / SKILL_PHASE /
        // WAVE_TRANSITION。它的守卫是 decide() READY 分支里的白名单，见 `加速点击不在弹出界面上点`
        assertNull(Engine.requiredScene(QueueStep.TapSpeedUp()))
    }
    // ---- 子项目 E：开局取参考图、先看牌（E spec E2、E4） ----------------------

    private val gensaiTurn = """
        {"op": "peekCards"},
        {"op": "skill", "servant": 3, "slot": 1},
        {"op": "skill", "servant": 3, "slot": 2},
        {"op": "skill", "servant": 3, "slot": 3},
        {"op": "skill", "servant": 2, "slot": 1, "target": 3},
        {"op": "skill", "servant": 2, "slot": 2, "target": 3},
        {"op": "skill", "servant": 2, "slot": 3, "target": 3},
        {"op": "skill", "servant": 1, "slot": 3},
        {"op": "skill", "servant": 1, "slot": 2},
        {"op": "skill", "servant": 1, "slot": 1},
        {"op": "masterSkill", "slot": 2, "target": 3},
        {"op": "attack"},
        {"op": "pick", "servant": 3, "type": "BUSTER", "orElse": [{"servant": 3, "type": "ANY"}]},
        {"op": "pickNoble", "servant": 3},
        {"op": "pick", "servant": 3, "type": "ANY", "orElse": [{"type": "BUSTER"}, {"type": "ANY"}]}
    """

    private fun axisOf(vararg turns: String): Axis = AxisParser.parse(
        """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
           "turns":[${turns.joinToString(",") { """{"actions":[$it]}""" }}]}"""
    )

    private fun gensaiAxis(): Axis = axisOf(gensaiTurn)

    /** 一手命令卡，逐张给卡型与归属（1..3 或 [Card.OWNER_OTHER]）。不放宝具卡：放技能前宝具通常没满。 */
    private fun hand(vararg cards: Pair<CardType, Int>) = CardSnapshot(
        commandCards = cards.mapIndexed { i, (t, o) -> Card(i + 1, t, o, isNoble = false, confidence = 0.9f) },
        nobleCards = emptyList(),
    )

    /** 卡位 1（BUSTER）与卡位 3（QUICK）是 3 号的：gensai 第 1、3 张都选得出（卡位 1、3）。 */
    private val handWith3 = hand(
        CardType.BUSTER to 3, CardType.ARTS to Card.OWNER_OTHER, CardType.QUICK to 3,
        CardType.BUSTER to Card.OWNER_OTHER, CardType.ARTS to Card.OWNER_OTHER,
    )

    private val handWithout3 = hand(
        CardType.BUSTER to Card.OWNER_OTHER, CardType.ARTS to Card.OWNER_OTHER, CardType.QUICK to Card.OWNER_OTHER,
        CardType.BUSTER to Card.OWNER_OTHER, CardType.ARTS to Card.OWNER_OTHER,
    )

    private fun isNewStep(s: QueueStep) = s is QueueStep.TapPortrait || s is QueueStep.CaptureReference ||
        s is QueueStep.TapCloseDetail || s is QueueStep.PeekCheck || s is QueueStep.TapBack

    @Test
    fun `有归属规则时开局先取参考图`() {
        val axis = gensaiAxis()
        val steps = compileAxis(axis)
        assertEquals(
            listOf(
                QueueStep.TapPortrait(3),
                QueueStep.CaptureReference(3),
                QueueStep.TapCloseDetail(),
                QueueStep.TapAttack(),
                // 本回合 attack 之后那三条选卡动作，原样带进去给 simulate
                QueueStep.PeekCheck(axis.turns[0].actions.takeLast(3)),
                QueueStep.TapBack(),
                QueueStep.TapSkill(3, 1, hasTarget = false),
            ),
            steps.take(7).map { it.stripOrigin() },
        )
        assertTrue("取参考图三步的 origin 是回合 1 第一个动作", steps.take(3).all { it.origin == StepOrigin(1, 0) })
        assertEquals(StepOrigin(1, 1), steps[6].origin)
        assertEquals("正式攻击还在，先看牌不替代它", 2, steps.count { it is QueueStep.TapAttack })

        // peekCards 不在第一个时：先看牌三步的 origin 用它自己的，取参考图三步仍是回合 1 第一个动作
        val movedPeek = gensaiTurn.replace("""{"op": "peekCards"},""", "").replace(
            """{"op": "masterSkill", "slot": 2, "target": 3},""",
            """{"op": "masterSkill", "slot": 2, "target": 3}, {"op": "peekCards"},""",
        )
        val later = compileAxis(axisOf(movedPeek))
        val peekAt = later.indexOfFirst { it is QueueStep.PeekCheck }
        assertEquals(listOf(StepOrigin(1, 10)), later.subList(peekAt - 1, peekAt + 2).map { it.origin }.distinct())
        assertTrue(later.take(3).all { it.origin == StepOrigin(1, 0) })
    }

    /** Review Focus 4：老轴（没有归属规则、没有 peekCards）一个状态窗都不能开、一次「返回」都不能点。 */
    @Test
    fun `没有归属规则的轴不取参考图`() {
        val old = compileAxis(referenceAxis())
        assertEquals("老轴编出来的队列里不该有新步", emptyList<QueueStep>(), old.filter(::isNewStep))
        assertEquals(emptyList<Int>(), referencedServants(referenceAxis()))

        // 只写了 peekCards、选卡不带 servant：照样先看牌，但不开状态窗
        val peekOnly = compileAxis(
            axisOf(
                """{"op":"peekCards"},{"op":"attack"},{"op":"pick","type":"BUSTER"},""" +
                    """{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""
            )
        )
        assertTrue(
            "$peekOnly",
            peekOnly.none { it is QueueStep.TapPortrait || it is QueueStep.CaptureReference || it is QueueStep.TapCloseDetail },
        )
        assertTrue("${peekOnly[1]}", peekOnly[1] is QueueStep.PeekCheck)
    }

    /**
     * 点头像 → 状态窗静下来 → 交还主循环截参考图 → 点 × → 技能界面静下来 → 下一步。
     *
     * 每一段「画面还在动」的帧都要原地等：状态窗弹出、关闭都是动画，点早了 × 落在动画上，
     * 关早了下一枪落在还没收起的窗上。
     */
    @Test
    fun `取参考图的点击与等待`() {
        var c = Cursor(compileAxis(gensaiAxis()))

        val portrait = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, c, 5000L, FRAME)
        assertTrue("$portrait", portrait is Decision.Tap)
        assertEquals(center(Rois.servantPortrait(3)), (portrait as Decision.Tap).point)
        c = portrait.next

        for (streak in 0 until MIN_STABLE_FRAMES) {
            val d = Engine.decide(Scene.SERVANT_DETAIL, streak, c, 5000L, FRAME)
            assertTrue("状态窗还在动（静止 $streak 帧）就不能截参考图，实际 $d", d is Decision.Wait)
            c = (d as Decision.Wait).next
        }
        val need = Engine.decide(Scene.SERVANT_DETAIL, MIN_STABLE_FRAMES, c, 5000L, FRAME)
        assertTrue("状态窗静止 $MIN_STABLE_FRAMES 帧应当交还主循环截参考图，实际 $need", need is Decision.NeedReference)
        assertEquals(3, (need as Decision.NeedReference).servant)
        assertEquals("游标已越过取参考图那一步，停在点 ×", 2, need.next.index)
        c = need.next

        val close = Engine.decide(Scene.SERVANT_DETAIL, MIN_STABLE_FRAMES, c, 5000L, FRAME)
        assertTrue("$close", close is Decision.Tap)
        assertEquals(center(Rois.DETAIL_CLOSE), (close as Decision.Tap).point)
        c = close.next

        for (streak in 0 until MIN_STABLE_FRAMES) {
            val d = Engine.decide(Scene.SKILL_PHASE, streak, c, 5000L, FRAME)
            assertTrue("状态窗还在收（静止 $streak 帧）就不能点下一枪，实际 $d", d is Decision.Wait)
            c = (d as Decision.Wait).next
        }
        val attack = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, c, 5000L, FRAME)
        assertTrue("$attack", attack is Decision.Tap)
        assertEquals("技能界面静下来之后推进到先看牌的攻击", center(Rois.ANCHOR_ATTACK), (attack as Decision.Tap).point)
        assertEquals(3, attack.next.index)
    }

    @Test
    fun `状态窗加载中只等不重点头像`() {
        val first = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, Cursor(compileAxis(gensaiAxis())), 5000L, FRAME)
        var c = (first as Decision.Tap).next
        for (i in 0 until 15) {
            val d = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, c, 300L + i * 100L, FRAME)
            assertTrue("加载中（第 ${i + 1} 帧）不能有任何点击，实际 $d", d is Decision.Wait)
            c = (d as Decision.Wait).next
            assertEquals("加载中游标不动", 0, c.index)
        }
        val loaded = Engine.decide(Scene.SERVANT_DETAIL, MIN_STABLE_FRAMES, c, 1900L, FRAME)
        assertTrue("$loaded", loaded is Decision.NeedReference)
    }

    /**
     * 纹理门挡不住非状态窗画面（Task 3：38 张非状态窗 fixture 里 14 张纹理过门槛），
     * 真正挡住「截错画面」的是这里：取参考图只在 SERVANT_DETAIL 上交还主循环，其余场景一律等。
     */
    @Test
    fun `取参考图只在状态窗场景下截`() {
        val c = Cursor(compileAxis(gensaiAxis()), index = 1)
        assertEquals(QueueStep.CaptureReference(3), c.current!!.stripOrigin())
        for (scene in Scene.entries - Scene.SERVANT_DETAIL - Scene.BATTLE_END) {
            val d = Engine.decide(scene, MIN_STABLE_FRAMES, c, 5000L, FRAME)
            assertTrue("$scene 上绝不能截参考图，实际 $d", d is Decision.Wait)
        }
        assertEquals(Decision.Wait(c), Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, c, 5000L, FRAME))
    }

    /** Review Focus 1：先看牌读到的那手牌不能泄漏进正式选卡（E spec E4：正式选卡重读）。 */
    @Test
    fun `先看牌通过后正式选卡重新读牌`() {
        val steps = compileAxis(gensaiAxis())
        var c = Cursor(steps, index = 3) // 先看牌的 TapAttack，参考图已取完

        c = (Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, c, 5000L, FRAME) as Decision.Tap).next
        val need = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, c, 5000L, FRAME)
        assertTrue("先看牌进选卡要读牌，实际 $need", need is Decision.NeedCards)
        c = (need as Decision.NeedCards).next.copy(snapshot = handWith3)

        val back = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, c, 5000L, FRAME)
        assertTrue("$back", back is Decision.Tap)
        assertEquals(center(Rois.ANCHOR_BACK), (back as Decision.Tap).point)
        assertNull("三条规则都选得出，不该挂停机", back.next.pendingHalt)

        val skill = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, back.next, 5000L, FRAME)
        assertTrue("$skill", skill is Decision.Tap)
        assertEquals("回到技能界面接着放第一个技能", center(Rois.servantSkill(3, 1)), (skill as Decision.Tap).point)
        assertNull("先看的那手牌必须清掉", skill.next.snapshot)
        assertEquals(emptySet<Int>(), skill.next.picked)

        // 跳到正式攻击（技能怎么放不是这条测试的事），游标上的 snapshot / picked 原样带过去
        c = skill.next.copy(index = steps.indexOfLast { it is QueueStep.TapAttack }, phase = Phase.READY)
        c = (Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, c, 5000L, FRAME) as Decision.Tap).next
        val formal = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, c, 5000L, FRAME)
        assertTrue("正式选卡必须重新读牌，不能拿先看的那手牌点，实际 $formal", formal is Decision.NeedCards)
    }

    /** E spec E4/E8：先看牌落空，先点「返回」回技能界面、等它静下来再停机——技能一个没动。 */
    @Test
    fun `先看牌落空先点返回再停机`() {
        val steps = compileAxis(gensaiAxis())
        val taps = mutableListOf<TapPoint>()
        var c = Cursor(steps, index = 3)

        val attack = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, c, 5000L, FRAME) as Decision.Tap
        taps += attack.point
        c = (Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, attack.next, 5000L, FRAME) as Decision.NeedCards)
            .next.copy(snapshot = handWithout3)

        val back = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, c, 5000L, FRAME)
        assertTrue("落空也要先点「返回」，不能当场停在选卡界面，实际 $back", back is Decision.Tap)
        assertEquals(center(Rois.ANCHOR_BACK), (back as Decision.Tap).point)
        taps += back.point
        c = back.next

        for (streak in 0 until MIN_STABLE_FRAMES) {
            val d = Engine.decide(Scene.SKILL_PHASE, streak, c, 5000L, FRAME)
            assertTrue("技能界面还没静下来（静止 $streak 帧）不停机也不点，实际 $d", d is Decision.Wait)
            c = (d as Decision.Wait).next
        }
        val halt = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, c, 5000L, FRAME)
        assertTrue("回到技能界面静下来之后停机，实际 $halt", halt is Decision.Halt)
        val r = (halt as Decision.Halt).reason
        assertEquals("停机步是先看检查那一步", 4, r.stepIndex)
        assertEquals(steps[4], r.step)
        assertEquals(StepOrigin(1, 0), r.origin)
        assertEquals("先看牌：本回合的选卡规则都选得出", r.expected)
        assertTrue(r.actual, r.actual.startsWith("第 1 张"))
        assertTrue(r.actual, r.actual.contains("已点「返回」"))
        assertEquals(
            "期间只点了攻击和返回，一个技能都没放",
            listOf(center(Rois.ANCHOR_ATTACK), center(Rois.ANCHOR_BACK)),
            taps,
        )
    }

    @Test
    fun `先看牌落空后别的停机仍带上落空原因`() {
        val steps = compileAxis(gensaiAxis())
        var c = Cursor(steps, index = 3)
        val attack = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, c, 5000L, FRAME) as Decision.Tap
        c = (Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, attack.next, 5000L, FRAME) as Decision.NeedCards)
            .next.copy(snapshot = handWithout3)
        val back = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, c, 5000L, FRAME) as Decision.Tap
        val afterBack = back.next
        assertEquals(QueueStep.TapBack(), afterBack.current!!.stripOrigin())
        assertTrue("先看牌落空要挂着停机", afterBack.pendingHalt != null)

        // 「返回」没点上：画面一直停在选卡界面，等满 TapBack 的超时
        val timeoutMs = expectationOf(QueueStep.TapBack()).timeoutMs
        val waiting = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, afterBack, timeoutMs - 1, FRAME)
        assertTrue("超时之前只等，实际 $waiting", waiting is Decision.Wait)
        val timedOut = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, (waiting as Decision.Wait).next, timeoutMs, FRAME)
        assertTrue("$timedOut", timedOut is Decision.Halt)
        val r = (timedOut as Decision.Halt).reason
        assertEquals("停机的是点「返回」那一步", QueueStep.TapBack(), r.step.stripOrigin())
        assertTrue("先说这次停机本身：${r.actual}", r.actual.startsWith("${timeoutMs}ms 内一直是 CARD_SELECT"))
        assertTrue("落空的原因要接在后面：${r.actual}", r.actual.contains("先看牌已落空：第 1 张"))

        // 连续 UNKNOWN 超限同理
        var u = afterBack
        var d: Decision = Decision.Wait(u)
        for (i in 1..Engine.UNKNOWN_LIMIT) {
            d = Engine.decide(Scene.UNKNOWN, 0, u, 1000L, FRAME)
            if (d is Decision.Wait) u = d.next
        }
        assertTrue("$d", d is Decision.Halt)
        val ur = (d as Decision.Halt).reason
        assertTrue(ur.actual, ur.actual.startsWith("连续 ${Engine.UNKNOWN_LIMIT} 帧无法识别场景"))
        assertTrue("落空的原因要接在后面：${ur.actual}", ur.actual.contains("先看牌已落空：第 1 张"))

        // 先看牌通过（没挂停机）时同样的超时，报文与改动前逐字相同
        c = (Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, attack.next, 5000L, FRAME) as Decision.NeedCards)
            .next.copy(snapshot = handWith3)
        val passBack = (Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, c, 5000L, FRAME) as Decision.Tap).next
        val plain = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, passBack, timeoutMs, FRAME)
        assertEquals("${timeoutMs}ms 内一直是 CARD_SELECT", (plain as Decision.Halt).reason.actual)
    }

    /**
     * E spec 第八节「点过的卡」：点过的卡变暗、压「行动一/二」，对主 C 自己的参考只剩 0.31~0.34
     * （E spec 第四节 1），会被判成「不是他的」。正确性靠的是**一回合只在第一张卡之前读一次牌**：
     * 从第一次点卡到 TurnBoundary，引擎绝不能再要一次 NeedCards。
     *
     * 驱动带一个模拟时钟（每帧 [FRAME]，点完重新计时），点卡之间的静置帧真的会出现——`drive()` 的
     * `elapsedSinceTapMs` 写死 5000，三张卡在同一帧里点完，看不到点卡之间的那几帧。
     * 重读到的牌故意给成「全被判成别人的」：真重读了，第 3 张「主 C 的任意卡」会落到 `orElse` 的红卡上，
     * 点出卡位 4 而不是卡位 3。
     */
    @Test
    fun `点过卡之后本回合不再重读牌`() {
        val steps = compileAxis(gensaiAxis())
        val boundary = steps.indexOfFirst { it is QueueStep.TurnBoundary }
        var c = Cursor(steps, index = steps.indexOfLast { it is QueueStep.TapAttack })
        val reread = hand(
            CardType.BUSTER to Card.OWNER_OTHER, CardType.ARTS to Card.OWNER_OTHER, CardType.QUICK to Card.OWNER_OTHER,
            CardType.BUSTER to Card.OWNER_OTHER, CardType.ARTS to Card.OWNER_OTHER,
        )
        // 静置 300 ms = 3 帧：攻击、三张卡各占 3 帧，第 3 张点完再留几帧选卡画面，然后演出、回技能界面
        val frames = listOf(Scene.SKILL_PHASE) + List(12) { Scene.CARD_SELECT } + Scene.ANIMATING + Scene.SKILL_PHASE

        var now = 0L
        var lastTapAt = -1_000_000L
        var reads = 0
        var firstCardTapped = false
        val needCardsAfterFirstCard = mutableListOf<Int>()
        val taps = mutableListOf<TapPoint>()
        for (scene in frames) {
            now += FRAME
            while (true) {
                val before = c
                val d = Engine.decide(scene, MIN_STABLE_FRAMES, c, now - lastTapAt, FRAME)
                if (d is Decision.NeedCards) {
                    reads++
                    if (firstCardTapped) needCardsAfterFirstCard += d.next.index
                    c = d.next.copy(snapshot = if (reads == 1) handWith3 else reread)
                    continue
                }
                if (d is Decision.Tap) {
                    taps += d.point
                    if (before.current is QueueStep.TapCard) firstCardTapped = true
                    lastTapAt = now
                    c = d.next
                    continue
                }
                assertTrue("$d", d is Decision.Wait)
                c = (d as Decision.Wait).next
                break
            }
            if (c.index > boundary) break
        }

        assertTrue("驱动要走过回合边界，实际停在第 ${c.index} 步", c.index > boundary)
        assertEquals(
            "第一张卡点出去之后、回合结束之前不能再要牌，实际在第 $needCardsAfterFirstCard 步又要了",
            emptyList<Int>(), needCardsAfterFirstCard,
        )
        assertEquals("本回合只读一次牌", 1, reads)
        assertEquals(
            listOf(
                center(Rois.ANCHOR_ATTACK),
                center(Rois.commandCard(1)),  // 主 C 的红卡
                center(Rois.nobleCard(3)),
                center(Rois.commandCard(3)),  // 主 C 剩下的那张；重读了就会是卡位 4（别人的红卡）
            ),
            taps,
        )
        assertNull("跨过回合边界才清快照", c.snapshot)
    }

    /** E spec E2：换人换下了被指名的位置，那个位置的参考图作废，换完立刻重取。 */
    @Test
    fun `换人换掉被指名的位置后重取参考图`() {
        val picks = """{"op":"attack"},{"op":"pick","type":"BUSTER","servant":3},""" +
            """{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""
        val steps = compileAxis(
            axisOf(
                """{"op":"skill","servant":1,"slot":1},{"op":"orderChange","field":3,"bench":1},$picks""",
                // 换的不是被指名的位置：不重取
                """{"op":"orderChange","field":2,"bench":2},$picks""",
            )
        )
        val confirms = steps.withIndex().filter { it.value is QueueStep.TapOrderConfirm }.map { it.index }
        assertEquals(2, confirms.size)

        val after = steps.subList(confirms[0] + 1, confirms[0] + 4)
        assertEquals(
            listOf(QueueStep.TapPortrait(3), QueueStep.CaptureReference(3), QueueStep.TapCloseDetail()),
            after.map { it.stripOrigin() },
        )
        assertTrue("重取三步的 origin 是那条 orderChange", after.all { it.origin == StepOrigin(1, 1) })
        assertEquals(QueueStep.TapAttack(), steps[confirms[1] + 1].stripOrigin())
        assertEquals("开局一次 + 换人后一次", 2, steps.count { it is QueueStep.TapPortrait })
    }

    /** Review Focus 2：阵容核对把位置 3 的从者认到了场上 1 号位，参考图要去 1 号位取。 */
    @Test
    fun `按名字重排后取参考图的位置跟着变`() {
        val resolved = resolveByName(gensaiAxis(), listOf("c", "b", "a"))
        assertTrue("$resolved", resolved is ResolveResult.Resolved)
        val steps = compileAxis((resolved as ResolveResult.Resolved).axis)
        assertEquals(
            listOf(QueueStep.TapPortrait(1), QueueStep.CaptureReference(1), QueueStep.TapCloseDetail()),
            steps.take(3).map { it.stripOrigin() },
        )
        assertTrue("不该再去 3 号位取", steps.none { it is QueueStep.TapPortrait && it.servant == 3 })
        val peek = steps.first { it is QueueStep.PeekCheck } as QueueStep.PeekCheck
        assertEquals(
            "先看牌用的规则同样按场上位置重写",
            AxisAction.Pick(type = PickType.BUSTER, servant = 1, orElse = listOf(PickRule(PickType.ANY, 1))),
            peek.picks.first(),
        )
    }

    // ---- 子项目 E：技能加速（E spec E5、E6） ---------------------------------------

    /**
     * E5 那张表的四种技能各一条：无目标从者技能、带目标从者技能、无目标御主技能、带目标御主技能；
     * 再加一条换人和攻击——这两种之后不插加速。
     */
    private val speedTurn = """
        {"op":"skill","servant":1,"slot":1},
        {"op":"skill","servant":2,"slot":3,"target":3},
        {"op":"masterSkill","slot":1},
        {"op":"masterSkill","slot":2,"target":1},
        {"op":"orderChange","field":2,"bench":1},
        {"op":"attack"},
        {"op":"pick","type":"BUSTER"},
        {"op":"pick","type":"ANY"},
        {"op":"pick","type":"ANY"}
    """

    @Test
    fun `开加速时技能后插加速步`() {
        fun o(action: Int) = StepOrigin(1, action)
        val buster = AxisAction.Pick(type = PickType.BUSTER)
        val any = AxisAction.Pick(type = PickType.ANY)
        assertEquals(
            listOf(
                QueueStep.TapSkill(1, 1, hasTarget = false, origin = o(0)),
                QueueStep.TapSpeedUp(o(0)),
                QueueStep.TapSkill(2, 3, hasTarget = true, origin = o(1)),
                QueueStep.TapTarget(3, followedBySpeedUp = true, origin = o(1)),
                QueueStep.TapSpeedUp(o(1)),
                QueueStep.TapMasterExpand(o(2)),
                QueueStep.TapMasterSkill(1, hasTarget = false, origin = o(2)),
                QueueStep.TapSpeedUp(o(2)),
                QueueStep.TapMasterExpand(o(3)),
                QueueStep.TapMasterSkill(2, hasTarget = true, origin = o(3)),
                QueueStep.TapTarget(1, followedBySpeedUp = true, origin = o(3)),
                QueueStep.TapSpeedUp(o(3)),
                // 换人五步之后不插：换人动画不在加速范围内（E spec 二「非目标」）
                QueueStep.TapMasterExpand(o(4)),
                QueueStep.TapMasterSkill(3, hasTarget = false, opensOrderChange = true, origin = o(4)),
                QueueStep.TapOrderCard(2, o(4)),
                QueueStep.TapOrderCard(4, o(4)),
                QueueStep.TapOrderConfirm(o(4)),
                // 攻击之后也不插
                QueueStep.TapAttack(o(5)),
                QueueStep.TapCard(buster, 1, o(6)),
                QueueStep.TapCard(any, 2, o(7)),
                QueueStep.TapCard(any, 3, o(8)),
                QueueStep.TurnBoundary(1, o(8)),
            ),
            compileAxis(axisOf(speedTurn), speedUp = true),
        )

        // 取参考图、先看牌那几步之后不插：开局三步 + 先看牌三步，到第一个技能之后才有加速
        val gensai = compileAxis(gensaiAxis(), speedUp = true)
        assertEquals(
            listOf(
                QueueStep.TapPortrait(3),
                QueueStep.CaptureReference(3),
                QueueStep.TapCloseDetail(),
                QueueStep.TapAttack(),
                QueueStep.PeekCheck(gensaiAxis().turns[0].actions.takeLast(3)),
                QueueStep.TapBack(),
                QueueStep.TapSkill(3, 1, hasTarget = false),
                QueueStep.TapSpeedUp(),
            ),
            gensai.take(8).map { it.stripOrigin() },
        )
        assertEquals("九个从者技能 + 一个御主技能，各加速一次", 10, gensai.count { it is QueueStep.TapSpeedUp })

        // 换下被指名的位置后紧跟着重取参考图的三步之后同样不插
        val rebind = compileAxis(
            axisOf(
                """{"op":"orderChange","field":3,"bench":1},{"op":"attack"},""" +
                    """{"op":"pick","type":"BUSTER","servant":3},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""
            ),
            speedUp = true,
        )
        assertEquals("$rebind", 2, rebind.count { it is QueueStep.TapPortrait })
        assertTrue("$rebind", rebind.none { it is QueueStep.TapSpeedUp })
    }

    /**
     * Review Focus 3：关掉加速开关，编出来的队列必须与改动前**逐步**相同（含 origin）。
     * 期望列表直接写出来，不拿 `compileAxis(axis)` 自比——默认参数跟着一起改坏时自比照样相等。
     */
    @Test
    fun `关掉加速时编译结果与旧版逐步相同`() {
        fun o(turn: Int, action: Int) = StepOrigin(turn, action)
        val noble3 = AxisAction.PickNoble(3)
        val buster = AxisAction.Pick(type = PickType.BUSTER)
        val any = AxisAction.Pick(type = PickType.ANY)

        val ref = compileAxis(referenceAxis(), speedUp = false)
        assertEquals(
            listOf(
                QueueStep.TapSkill(3, 2, false, o(1, 0)),
                QueueStep.TapSkill(1, 3, true, o(1, 1)),
                QueueStep.TapTarget(3, origin = o(1, 1)),
                QueueStep.TapSkill(2, 3, true, o(1, 2)),
                QueueStep.TapTarget(3, origin = o(1, 2)),
                QueueStep.TapAttack(o(1, 3)),
                QueueStep.TapCard(noble3, 1, o(1, 4)),
                QueueStep.TapCard(any, 2, o(1, 5)),
                QueueStep.TapCard(any, 3, o(1, 6)),
                QueueStep.TurnBoundary(1, o(1, 6)),
                QueueStep.TapSkill(3, 1, false, o(2, 0)),
                QueueStep.TapSkill(1, 1, true, o(2, 1)),
                QueueStep.TapTarget(3, origin = o(2, 1)),
                QueueStep.TapSkill(2, 1, true, o(2, 2)),
                QueueStep.TapTarget(3, origin = o(2, 2)),
                QueueStep.TapAttack(o(2, 3)),
                QueueStep.TapCard(noble3, 1, o(2, 4)),
                QueueStep.TapCard(buster, 2, o(2, 5)),
                QueueStep.TapCard(buster, 3, o(2, 6)),
                QueueStep.TurnBoundary(2, o(2, 6)),
                QueueStep.TapSkill(3, 2, false, o(3, 0)),
                QueueStep.TapSkill(3, 1, false, o(3, 1)),
                QueueStep.TapMasterExpand(o(3, 2)),
                QueueStep.TapMasterSkill(1, false, origin = o(3, 2)),
                QueueStep.TapAttack(o(3, 3)),
                QueueStep.TapCard(noble3, 1, o(3, 4)),
                QueueStep.TapCard(buster, 2, o(3, 5)),
                QueueStep.TapCard(buster, 3, o(3, 6)),
                QueueStep.TurnBoundary(3, o(3, 6)),
            ),
            ref,
        )

        val withOrderChange = compileAxis(axisOf(speedTurn), speedUp = false)
        assertEquals(
            listOf(
                QueueStep.TapSkill(1, 1, false, o(1, 0)),
                QueueStep.TapSkill(2, 3, true, o(1, 1)),
                QueueStep.TapTarget(3, origin = o(1, 1)),
                QueueStep.TapMasterExpand(o(1, 2)),
                QueueStep.TapMasterSkill(1, false, origin = o(1, 2)),
                QueueStep.TapMasterExpand(o(1, 3)),
                QueueStep.TapMasterSkill(2, true, origin = o(1, 3)),
                QueueStep.TapTarget(1, origin = o(1, 3)),
                QueueStep.TapMasterExpand(o(1, 4)),
                QueueStep.TapMasterSkill(3, false, opensOrderChange = true, origin = o(1, 4)),
                QueueStep.TapOrderCard(2, o(1, 4)),
                QueueStep.TapOrderCard(4, o(1, 4)),
                QueueStep.TapOrderConfirm(o(1, 4)),
                QueueStep.TapAttack(o(1, 5)),
                QueueStep.TapCard(buster, 1, o(1, 6)),
                QueueStep.TapCard(any, 2, o(1, 7)),
                QueueStep.TapCard(any, 3, o(1, 8)),
                QueueStep.TurnBoundary(1, o(1, 8)),
            ),
            withOrderChange,
        )

        for (steps in listOf(ref, withOrderChange)) {
            assertTrue("关掉加速不该有加速步：$steps", steps.none { it is QueueStep.TapSpeedUp })
            assertTrue(
                "关掉加速时选目标一律仍等技能界面静止（D1）：$steps",
                steps.filterIsInstance<QueueStep.TapTarget>().none { it.followedBySpeedUp },
            )
        }
    }

    /**
     * 加速点击不认某一个场景（演出中途可能是 ANIMATING，也可能被判成 SKILL_PHASE 或 WAVE_TRANSITION），
     * C1 的「只在要求的场景上点」对它换成白名单。目标框、选卡、换人面板、状态窗上点下去会点进界面里
     * （E spec E5），一律原地等。
     */
    @Test
    fun `加速点击不在弹出界面上点`() {
        val c = Cursor(compileAxis(axisOf(speedTurn), speedUp = true), index = 1)
        assertEquals(QueueStep.TapSpeedUp(), c.current!!.stripOrigin())
        for (scene in listOf(Scene.TARGET_SELECT, Scene.CARD_SELECT, Scene.ORDER_CHANGE, Scene.SERVANT_DETAIL)) {
            assertEquals("$scene 上绝不能点加速", Decision.Wait(c), Engine.decide(scene, MIN_STABLE_FRAMES, c, 5000L, FRAME))
        }
        // 白名单里的三种场景都点，且不看画面稳不稳（stableStreak 0）：这一枪本来就要落在演出里
        for (scene in listOf(Scene.ANIMATING, Scene.SKILL_PHASE, Scene.WAVE_TRANSITION)) {
            val d = Engine.decide(scene, 0, c, 5000L, FRAME)
            assertTrue("$scene 上应当点加速，实际 $d", d is Decision.Tap)
            assertEquals(center(Rois.SPEED_UP_TAP), (d as Decision.Tap).point)
            assertEquals("点完进静置、游标不动", c.copy(phase = Phase.SETTLING), d.next)
        }
    }

    /**
     * D1 回归：加速只多一枪，不放松等待。选完目标、目标框一关就点加速（这一枪本来就该落在演出里），
     * 但下一个**真动作**仍要等回到技能界面、画面连续静止 [MIN_STABLE_FRAMES] 帧。
     */
    @Test
    fun `加速后下一枪仍等技能界面静止`() {
        // 参考轴回合 1：TapSkill(3,2) 加速 TapSkill(1,3,有目标) TapTarget(3) 加速 TapSkill(2,3,有目标) …
        val steps = compileAxis(referenceAxis(), speedUp = true)
        var c = Cursor(steps, index = 2)
        assertEquals(QueueStep.TapSkill(1, 3, hasTarget = true), c.current!!.stripOrigin())

        val skill = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, c, 5000L, FRAME)
        assertEquals(center(Rois.servantSkill(1, 3)), (skill as Decision.Tap).point)
        val target = Engine.decide(Scene.TARGET_SELECT, 0, skill.next, 5000L, FRAME)
        assertEquals(center(Rois.targetBox(3)), (target as Decision.Tap).point)

        val speed = Engine.decide(Scene.ANIMATING, 0, target.next, 5000L, FRAME)
        assertTrue("目标框一关、演出中就点加速，实际 $speed", speed is Decision.Tap)
        assertEquals(center(Rois.SPEED_UP_TAP), (speed as Decision.Tap).point)
        assertEquals(QueueStep.TapSpeedUp(), steps[speed.next.index].stripOrigin())
        c = speed.next

        for (streak in 0 until MIN_STABLE_FRAMES) {
            val d = Engine.decide(Scene.SKILL_PHASE, streak, c, 5000L, FRAME)
            assertTrue("技能界面只静止了 $streak 帧，下一个技能不能点，实际 $d", d is Decision.Wait)
            c = (d as Decision.Wait).next
            assertEquals("游标停在加速那一步", 4, c.index)
        }
        val next = Engine.decide(Scene.SKILL_PHASE, MIN_STABLE_FRAMES, c, 5000L, FRAME)
        assertTrue("静止 $MIN_STABLE_FRAMES 帧之后才点下一个技能，实际 $next", next is Decision.Tap)
        assertEquals(center(Rois.servantSkill(2, 3)), (next as Decision.Tap).point)
    }
}
