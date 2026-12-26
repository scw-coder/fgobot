package fgobot.app

import fgobot.script.Axis
import fgobot.script.AxisAction
import fgobot.script.AxisParser
import fgobot.script.PickRule
import fgobot.script.PickType
import fgobot.script.ServantRef
import fgobot.script.TurnSpec
import fgobot.vision.EssenceSlot
import fgobot.vision.ServantClass
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AxisDraftTest {

    /** 不变式断言：可用的轴必须能通过 AxisParser 的全部静态校验。 */
    private fun assertValid(axis: fgobot.script.Axis) {
        // 用 serialize→parse 而不是直接调 validate：validate 是 private，
        // 而且这条路径正是编辑器保存时真正会走的那一条。
        AxisParser.parse(AxisParser.serialize(axis))
    }

    @Test
    fun `新轴是合法的最小轴：一个回合、三个空 label 从者`() {
        val a = newAxis("测试轴")
        assertEquals("测试轴", a.name)
        assertEquals(listOf(1, 2, 3), a.servants.map { it.pos })
        assertTrue("label 应当为空，等使用者去填", a.servants.all { it.label.isEmpty() })
        assertEquals(1, a.turns.size)
        assertValid(a)
    }

    @Test
    fun `新回合是 attack 加三个 ANY —— AxisParser 允许的最小合法回合`() {
        val t = newTurn()
        assertEquals(
            listOf(
                AxisAction.Attack,
                AxisAction.Pick(type = PickType.ANY),
                AxisAction.Pick(type = PickType.ANY),
                AxisAction.Pick(type = PickType.ANY),
            ),
            t.actions,
        )
    }

    @Test
    fun `加回合插在指定位置且仍然合法`() {
        val a = newAxis("t")
        val originalTurn0 = a.turns[0]
        val b = addTurn(a, at = 1)
        assertEquals(2, b.turns.size)
        // 验证原回合仍在第 0 位
        assertSame("原回合应在第 0 位", originalTurn0, b.turns[0])
        // 验证新回合在第 1 位（对象不同）
        assertNotSame("新回合应在第 1 位且是新对象", originalTurn0, b.turns[1])
        assertValid(b)

        val newTurn1 = b.turns[1]
        val c = addTurn(b, at = 0)
        assertEquals(3, c.turns.size)
        // 验证第一次插入的新回合现在在第 1 位
        assertSame("第一次新回合应后移到第 1 位", originalTurn0, c.turns[1])
        assertSame("第二次新回合应在第 1 位", newTurn1, c.turns[2])
        // 验证第二次插入的新回合在第 0 位
        assertNotSame("第二次新回合应在第 0 位且是新对象", originalTurn0, c.turns[0])
        assertValid(c)
    }

    @Test
    fun `删回合`() {
        // 构建三个互不相同的回合对象
        val axis0 = newAxis("t")
        val turn0 = axis0.turns[0]
        val axis1 = addTurn(axis0, 1)
        val turn1 = axis1.turns[1]
        val a = addTurn(axis1, 2)
        val turn2 = a.turns[2]
        assertEquals(3, a.turns.size)

        // 删除中间的回合（下标 1）
        val b = removeTurn(a, 1)
        assertEquals(2, b.turns.size)
        // 验证剩下的两个回合分别是第 0 个和第 2 个
        assertSame("第 0 个回合应保留在第 0 位", turn0, b.turns[0])
        assertSame("第 2 个回合应保留在第 1 位", turn2, b.turns[1])
        // 验证被删掉的是第 1 个回合
        assertNotSame("第 1 个回合应被删掉", turn1, b.turns[0])
        assertNotSame("第 1 个回合应被删掉", turn1, b.turns[1])
        assertValid(b)
    }

    @Test
    fun `最后一个回合不许删 —— 空轴 AxisParser 不收`() {
        val a = newAxis("t")
        val e = runCatching { removeTurn(a, 0) }.exceptionOrNull()
        assertTrue("应当抛 IllegalArgumentException，实际是 $e", e is IllegalArgumentException)
    }

    @Test
    fun `回合下标越界要抛，不许静默不动`() {
        // 静默不动会让「点了删除但没反应」变成一个查不出来的界面 bug。
        val a = newAxis("t")
        assertTrue(runCatching { addTurn(a, 5) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { removeTurn(a, 5) }.exceptionOrNull() is IllegalArgumentException)
    }

    private fun skill(servant: Int, slot: Int, target: Int? = null) =
        AxisAction.Skill(servant = servant, slot = slot, target = target)

    @Test
    fun `技能区与选卡区按 attack 切开`() {
        var a = newAxis("t")
        a = addSkillAction(a, 0, skill(1, 1))
        a = addSkillAction(a, 0, skill(2, 3, target = 3))
        assertEquals(listOf(skill(1, 1), skill(2, 3, target = 3)), skillActionsOf(a, 0))
        assertEquals(CARD_SLOTS, cardSlotsOf(a, 0).size)
        assertValid(a)
    }

    @Test
    fun `技能动作追加在 attack 之前，attack 仍然只有一个`() {
        var a = newAxis("t")
        repeat(4) { a = addSkillAction(a, 0, skill(1, 1)) }
        val actions = a.turns[0].actions
        assertEquals("attack 必须仍然只有一个", 1, actions.count { it is AxisAction.Attack })
        assertEquals("attack 必须在 4 个技能之后", 4, actions.indexOfFirst { it is AxisAction.Attack })
        assertValid(a)
    }

    @Test
    fun `不许把 attack 或选卡动作当技能加进技能区`() {
        val a = newAxis("t")
        assertTrue(runCatching { addSkillAction(a, 0, AxisAction.Attack) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { addSkillAction(a, 0, AxisAction.Pick(type = PickType.ANY)) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { addSkillAction(a, 0, AxisAction.PickNoble(servant = 1)) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `删技能动作`() {
        var a = newAxis("t")
        a = addSkillAction(a, 0, skill(1, 1))
        a = addSkillAction(a, 0, skill(2, 2))
        a = removeSkillAction(a, 0, 0)
        assertEquals(listOf(skill(2, 2)), skillActionsOf(a, 0))
        assertValid(a)
    }

    @Test
    fun `移动技能动作`() {
        var a = newAxis("t")
        a = addSkillAction(a, 0, skill(1, 1))
        a = addSkillAction(a, 0, skill(2, 2))
        a = addSkillAction(a, 0, skill(3, 3))
        a = moveSkillAction(a, 0, from = 2, to = 0)
        assertEquals(listOf(skill(3, 3), skill(1, 1), skill(2, 2)), skillActionsOf(a, 0))
        assertValid(a)
    }

    @Test
    fun `改选卡槽只改内容，槽数恒为三`() {
        var a = newAxis("t")
        a = setCardSlot(a, 0, 0, AxisAction.PickNoble(servant = 3))
        a = setCardSlot(a, 0, 2, AxisAction.Pick(type = PickType.BUSTER))
        assertEquals(
            listOf(
                AxisAction.PickNoble(servant = 3),
                AxisAction.Pick(type = PickType.ANY),
                AxisAction.Pick(type = PickType.BUSTER),
            ),
            cardSlotsOf(a, 0),
        )
        assertValid(a)
    }

    @Test
    fun `选卡槽只收 pick 与 pickNoble`() {
        val a = newAxis("t")
        assertTrue(runCatching { setCardSlot(a, 0, 0, AxisAction.Attack) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { setCardSlot(a, 0, 0, skill(1, 1)) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `改从者 label 与改轴名`() {
        var a = newAxis("旧名")
        a = setServantLabel(a, pos = 2, label = "光之高扬斯卡娅")
        a = rename(a, "新名")
        assertEquals("光之高扬斯卡娅", a.servants.first { it.pos == 2 }.label)
        assertEquals("新名", a.name)
        assertValid(a)
    }

    @Test
    fun `pos 越界要抛`() {
        val a = newAxis("t")
        assertTrue(runCatching { setServantLabel(a, 0, "x") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { setServantLabel(a, 4, "x") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `一串编辑操作之后轴仍然合法`() {
        var a = newAxis("参考轴复刻")
        a = setServantLabel(a, 1, "光之高扬斯卡娅#1")
        a = setServantLabel(a, 2, "光之高扬斯卡娅#2")
        a = setServantLabel(a, 3, "U-奥尔加玛丽")
        a = addSkillAction(a, 0, skill(3, 2))
        a = addSkillAction(a, 0, skill(1, 3, target = 3))
        a = addSkillAction(a, 0, skill(2, 3, target = 3))
        a = setCardSlot(a, 0, 0, AxisAction.PickNoble(servant = 3))
        a = addTurn(a, 1)
        a = addSkillAction(a, 1, AxisAction.MasterSkill(slot = 1))
        a = setCardSlot(a, 1, 1, AxisAction.Pick(type = PickType.BUSTER))
        a = moveSkillAction(a, 0, from = 2, to = 0)
        a = removeSkillAction(a, 0, 1)
        assertValid(a)
        assertEquals(2, a.turns.size)
    }

    /**
     * `attackIndexOf` 的 `check` 不是摆设：`skillActionsOf`/`cardSlotsOf` 是公开的、
     * 接受任意 Axis，手工构造一个没有 attack 的回合就能走到它。
     * 它若被改成静默返回 0，take(0)/drop(1) 会给出看似合理的错误结果——那种错误极难查。
     */
    @Test
    fun `回合里没有 attack 时要炸，不许静默给出错误结果`() {
        val 无attack = Axis(
            name = "手工构造的非法轴",
            servants = listOf(ServantRef(1, "")),
            turns = listOf(TurnSpec(listOf(AxisAction.Pick(type = PickType.ANY)))),
        )
        assertTrue(runCatching { skillActionsOf(无attack, 0) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { cardSlotsOf(无attack, 0) }.exceptionOrNull() is IllegalStateException)
    }

    /**
     * `requireSkillLike`/`setCardSlot` 的类型检查只挡得住「放错种类的动作」，
     * 挡不住「种类对了但字段越界」——`AxisParser.validate` 还会查
     * `Skill`/`MasterSkill` 的 servant/slot ∈ 1..3、`PickNoble` 的 servant ∈ 1..3、
     * `Pick` 的 type 与 slot 二选一且 slot ∈ 1..5。这些范围规则**只在
     * `AxisParser` 里定义一份**，`AxisDraft` 不抄，而是靠 `requireValid`
     * （serialize→parse 一遍）把关，所以这里断言的是「抛异常」而不是
     * 断言某条具体的范围规则。
     */
    @Test
    fun `addSkillAction 与 setCardSlot 的字段越界也要抛，不能只查类型`() {
        val a = newAxis("t")
        assertTrue(
            "Skill.servant 越界",
            runCatching { addSkillAction(a, 0, AxisAction.Skill(servant = 99, slot = 1)) }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            "Skill.slot 越界",
            runCatching { addSkillAction(a, 0, skill(1, 99)) }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            "MasterSkill.slot 越界",
            runCatching { addSkillAction(a, 0, AxisAction.MasterSkill(slot = 99)) }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            "PickNoble.servant 越界",
            runCatching { setCardSlot(a, 0, 0, AxisAction.PickNoble(servant = 99)) }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            "Pick 的 type 与 slot 都不给",
            runCatching { setCardSlot(a, 0, 0, AxisAction.Pick(type = null, slot = null)) }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            "Pick 的 type 与 slot 都给",
            runCatching { setCardSlot(a, 0, 0, AxisAction.Pick(type = PickType.ANY, slot = 1)) }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            "Pick.slot 越界",
            runCatching { setCardSlot(a, 0, 0, AxisAction.Pick(slot = 99)) }.exceptionOrNull() is IllegalArgumentException,
        )
        // 全部应当被 requireValid 挡下，原轴不受影响、仍然合法。
        assertValid(a)
    }

    @Test
    fun `技能区下标越界要抛，不许静默不动`() {
        // removeSkillAction/moveSkillAction 越界不抛的话不会报错，
        // 而是静默给出「看起来没变化」或「顺序莫名其妙」的结果。
        var a = newAxis("t")
        a = addSkillAction(a, 0, skill(1, 1))
        assertTrue(runCatching { removeSkillAction(a, 0, -1) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { removeSkillAction(a, 0, 1) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { moveSkillAction(a, 0, from = -1, to = 0) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { moveSkillAction(a, 0, from = 0, to = 1) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { moveSkillAction(a, 0, from = 1, to = 0) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `选卡槽下标越界要抛，不许静默不动`() {
        val a = newAxis("t")
        assertTrue(runCatching { setCardSlot(a, 0, -1, AxisAction.Pick(type = PickType.ANY)) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { setCardSlot(a, 0, CARD_SLOTS, AxisAction.Pick(type = PickType.ANY)) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `技能区选卡区相关函数的回合下标越界都要抛，不许静默不动`() {
        val a = newAxis("t")
        assertTrue(runCatching { skillActionsOf(a, 5) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { cardSlotsOf(a, 5) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { addSkillAction(a, 5, skill(1, 1)) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { removeSkillAction(a, 5, 0) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { moveSkillAction(a, 5, 0, 0) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { setCardSlot(a, 5, 0, AxisAction.Pick(type = PickType.ANY)) }.exceptionOrNull() is IllegalArgumentException)
    }

    // ---- 子项目 C ----------------------------------------------------------

    @Test
    fun `换人动作可以加进技能区并保持合法`() {
        val a = addSkillAction(newAxis("t"), 0, AxisAction.OrderChange(field = 2, bench = 1))
        assertEquals(listOf<AxisAction>(AxisAction.OrderChange(2, 1, 3)), skillActionsOf(a, 0))
        // 仍然过 AxisParser：attack 仍只有一个、选卡仍是三张
        AxisParser.parse(AxisParser.serialize(a))
    }

    @Test
    fun `换人动作可以移动和删除`() {
        var a = addSkillAction(newAxis("t"), 0, AxisAction.Skill(servant = 1, slot = 1))
        a = addSkillAction(a, 0, AxisAction.OrderChange(field = 1, bench = 1))
        a = moveSkillAction(a, 0, 1, 0)
        assertTrue(skillActionsOf(a, 0)[0] is AxisAction.OrderChange)
        a = removeSkillAction(a, 0, 0)
        assertEquals(listOf<AxisAction>(AxisAction.Skill(servant = 1, slot = 1)), skillActionsOf(a, 0))
    }

    // ---- 子项目 E ----------------------------------------------------------

    @Test
    fun `编辑其他动作时先看牌原样保留`() {
        val base = newAxis("t")
        var a = base.copy(turns = listOf(TurnSpec(listOf(AxisAction.PeekCards) + base.turns[0].actions)))
        a = addSkillAction(a, 0, AxisAction.Skill(servant = 1, slot = 1))
        a = setCardSlot(a, 0, 0, AxisAction.PickNoble(servant = 3))
        a = addTurn(a, 1)
        assertEquals(1, a.turns[0].actions.count { it == AxisAction.PeekCards })
        assertEquals("新回合不该凭空带上先看牌", 0, a.turns[1].actions.count { it == AxisAction.PeekCards })
        assertValid(a)
    }

    // ---- 子项目 E Task 8：先看牌开关与按从者选卡 ----------------------------

    private fun peekCount(a: Axis, turn: Int) = a.turns[turn].actions.count { it == AxisAction.PeekCards }

    @Test
    fun `开关先看牌`() {
        var base = addSkillAction(newAxis("t"), 0, skill(1, 1))
        base = addTurn(base, 1)
        assertFalse(hasPeekCards(base, 0))

        val on = setPeekCards(base, 0, true)
        assertEquals("先看牌要在本回合第一个——放技能之前看牌", AxisAction.PeekCards, on.turns[0].actions[0])
        assertTrue(hasPeekCards(on, 0))
        assertFalse("只开第 1 回合，第 2 回合不该跟着开", hasPeekCards(on, 1))
        assertValid(on)
        assertEquals("再开一次不变", on, setPeekCards(on, 0, true))

        val off = setPeekCards(on, 0, false)
        assertFalse(hasPeekCards(off, 0))
        assertEquals(0, peekCount(off, 0))
        assertEquals("关掉后回到开之前", base, off)
        assertEquals("再关一次不变", off, setPeekCards(off, 0, false))
        assertValid(off)
    }

    /**
     * 技能区的增删挪都按「不含先看牌」的下标走（[skillActionsOf]），先看牌由重建回合时补在最前。
     * 界面上的 ↑/↓/× 只调这三个函数，所以「↑ 把技能挪到先看牌前面」在界面上也做不出来（Task 5 评审）。
     */
    @Test
    fun `加删挪技能后先看牌仍在最前`() {
        var a = setPeekCards(newAxis("t"), 0, true)
        fun assertPeekFirst(step: String) {
            assertEquals("$step 之后先看牌应在第一个", AxisAction.PeekCards, a.turns[0].actions[0])
            assertEquals("$step 之后先看牌只能有一个", 1, peekCount(a, 0))
        }

        a = addSkillAction(a, 0, skill(1, 1)); assertPeekFirst("加技能")
        a = addSkillAction(a, 0, skill(2, 2))
        a = addSkillAction(a, 0, AxisAction.MasterSkill(slot = 1)); assertPeekFirst("加御主技能")
        a = moveSkillAction(a, 0, from = 2, to = 0); assertPeekFirst("把最后一条挪到最前")
        assertEquals(listOf(AxisAction.MasterSkill(slot = 1), skill(1, 1), skill(2, 2)), skillActionsOf(a, 0))
        a = moveSkillAction(a, 0, from = 0, to = 2); assertPeekFirst("把第一条挪到最后")
        a = removeSkillAction(a, 0, 0); assertPeekFirst("删第一条")
        assertEquals(listOf(skill(2, 2), AxisAction.MasterSkill(slot = 1)), skillActionsOf(a, 0))
        a = setCardSlot(a, 0, 0, AxisAction.PickNoble(servant = 3)); assertPeekFirst("改选卡槽")
        assertValid(a)
    }

    @Test
    fun `技能行下标不受先看牌影响`() {
        var a = addSkillAction(newAxis("t"), 0, skill(3, 1))
        a = addSkillAction(a, 0, AxisAction.MasterSkill(slot = 2, target = 3))
        val before = skillActionsOf(a, 0)

        val on = setPeekCards(a, 0, true)
        assertEquals("开先看牌前后技能行应当一模一样", before, skillActionsOf(on, 0))

        // 下标也对得上：按技能行下标 0 删掉的是第一条技能，不是先看牌
        val removed = removeSkillAction(on, 0, 0)
        assertEquals(listOf<AxisAction>(AxisAction.MasterSkill(slot = 2, target = 3)), skillActionsOf(removed, 0))
        assertTrue(hasPeekCards(removed, 0))
    }

    /**
     * 手写 JSON 可以把先看牌写在技能中间（`AxisParser` 只要求在 attack 之前）；编辑器只有一个勾选框，
     * 表达不了位置，编辑本回合之后它回到最前。有意如此：先看牌就是为了在放任何技能之前停下（E spec E4）。
     */
    @Test
    fun `手写在技能中间的先看牌编辑本回合后回到最前`() {
        val base = newAxis("t")
        var a = base.copy(
            turns = listOf(TurnSpec(listOf(skill(1, 1), AxisAction.PeekCards) + base.turns[0].actions)),
        )
        assertValid(a)
        assertEquals(listOf<AxisAction>(skill(1, 1)), skillActionsOf(a, 0))
        assertEquals("勾选框本来就是开的，再开一次不动", a, setPeekCards(a, 0, true))

        a = addSkillAction(a, 0, skill(2, 2))
        assertEquals(
            listOf(AxisAction.PeekCards, skill(1, 1), skill(2, 2), AxisAction.Attack),
            a.turns[0].actions.take(4),
        )
        assertValid(a)
    }

    /**
     * 验收：不手改 JSON，能在编辑器里写出 E spec E3 那一回合。
     *
     * 每一步对应界面上的一个操作（勾选框、加技能、卡型/从者选择器、「+ 否则」、「否则」那一条的选择器），
     * 只用 `AxisDraft` 的函数，不手拼 [TurnSpec]。期望值手写一份，再拿 E spec 里那段 JSON 原文解析一遍对照，
     * 防止期望值抄错。
     */
    @Test
    fun `编辑器能写出 E spec 的那一回合`() {
        var a = newAxis("E spec E3")
        a = setPeekCards(a, 0, true)
        listOf(
            skill(3, 1), skill(3, 2), skill(3, 3),
            skill(2, 1, target = 3), skill(2, 2, target = 3), skill(2, 3, target = 3),
            skill(1, 3), skill(1, 2), skill(1, 1),
            AxisAction.MasterSkill(slot = 2, target = 3),
        ).forEach { a = addSkillAction(a, 0, it) }

        fun pickAt(slot: Int) = cardSlotsOf(a, 0)[slot] as AxisAction.Pick

        // 卡 1：3 号的红卡；否则 3 号的任意卡
        a = setCardSlot(a, 0, 0, withType(pickAt(0), PickType.BUSTER))
        a = setCardSlot(a, 0, 0, withServant(pickAt(0), 3))
        a = setCardSlot(a, 0, 0, withOrElse(pickAt(0), pickAt(0).orElse + PickRule(PickType.ANY)))
        a = setCardSlot(a, 0, 0, withOrElse(pickAt(0), listOf(pickAt(0).orElse[0].copy(servant = 3))))
        // 卡 2：3 号的宝具
        a = setCardSlot(a, 0, 1, withCardKind(cardSlotsOf(a, 0)[1], CardKind.NOBLE))
        a = setCardSlot(a, 0, 1, AxisAction.PickNoble(servant = 3))
        // 卡 3：3 号的任意卡；否则（别人的）红卡；否则任意卡
        a = setCardSlot(a, 0, 2, withServant(pickAt(2), 3))
        a = setCardSlot(a, 0, 2, withOrElse(pickAt(2), pickAt(2).orElse + PickRule(PickType.ANY)))
        a = setCardSlot(a, 0, 2, withOrElse(pickAt(2), listOf(pickAt(2).orElse[0].copy(type = PickType.BUSTER))))
        a = setCardSlot(a, 0, 2, withOrElse(pickAt(2), pickAt(2).orElse + PickRule(PickType.ANY)))

        val expected = TurnSpec(
            listOf(
                AxisAction.PeekCards,
                skill(3, 1), skill(3, 2), skill(3, 3),
                skill(2, 1, target = 3), skill(2, 2, target = 3), skill(2, 3, target = 3),
                skill(1, 3), skill(1, 2), skill(1, 1),
                AxisAction.MasterSkill(slot = 2, target = 3),
                AxisAction.Attack,
                AxisAction.Pick(type = PickType.BUSTER, servant = 3, orElse = listOf(PickRule(PickType.ANY, servant = 3))),
                AxisAction.PickNoble(servant = 3),
                AxisAction.Pick(
                    type = PickType.ANY,
                    servant = 3,
                    orElse = listOf(PickRule(PickType.BUSTER), PickRule(PickType.ANY)),
                ),
            ),
        )
        assertEquals(expected, a.turns.single())
        assertValid(a)

        // E spec E3 的 JSON 原文（只多套了一层轴的外壳）：期望值必须跟它一致
        val specJson = """
            {"name": "E3", "servants": [{"pos": 1, "label": ""}, {"pos": 2, "label": ""}, {"pos": 3, "label": ""}],
             "turns": [{"actions": [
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
             ]}]}
        """.trimIndent()
        assertEquals(expected, AxisParser.parse(specJson).turns.single())
    }

    @Test
    fun `withServant 与 withOrElse 对按卡位的 pick 抛异常`() {
        val bySlot = AxisAction.Pick(slot = 2)
        assertTrue(runCatching { withServant(bySlot, 3) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { withServant(bySlot, null) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(
            runCatching { withOrElse(bySlot, listOf(PickRule(PickType.ANY))) }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(runCatching { withOrElse(bySlot, emptyList()) }.exceptionOrNull() is IllegalArgumentException)

        // 按卡型的照常改
        val byType = AxisAction.Pick(type = PickType.ARTS)
        assertEquals(AxisAction.Pick(type = PickType.ARTS, servant = 2), withServant(byType, 2))
        assertEquals(byType, withServant(withServant(byType, 2), null))
        assertEquals(
            AxisAction.Pick(type = PickType.ARTS, orElse = listOf(PickRule(PickType.ANY))),
            withOrElse(byType, listOf(PickRule(PickType.ANY))),
        )
    }

    /**
     * Task 4 遗留：界面改卡型时新建了一个 `Pick(type = …)`，把从者与「否则」悄悄丢了。
     * 改卡型现在走 [withType]，只换卡型。
     */
    @Test
    fun `改卡型保留从者与否则`() {
        val p = AxisAction.Pick(type = PickType.BUSTER, servant = 3, orElse = listOf(PickRule(PickType.ANY, servant = 3)))
        assertEquals(
            AxisAction.Pick(type = PickType.ARTS, servant = 3, orElse = listOf(PickRule(PickType.ANY, servant = 3))),
            withType(p, PickType.ARTS),
        )
        assertTrue(runCatching { withType(AxisAction.Pick(slot = 1), PickType.ARTS) }.exceptionOrNull() is IllegalArgumentException)
    }

    /**
     * 选卡槽换写法（界面上「宝具 / 按卡型 / 按卡位」那个选择器）。换成按卡位时**有意**清掉从者与「否则」：
     * 它们跟卡位互斥，带过去的话 `setCardSlot` 过不了 `AxisParser`，点一下就崩。
     */
    @Test
    fun `换写法：换成按卡位时有意清掉从者与否则`() {
        val p = AxisAction.Pick(type = PickType.BUSTER, servant = 3, orElse = listOf(PickRule(PickType.ANY, servant = 3)))
        var a = setCardSlot(newAxis("t"), 0, 0, p)

        val toSlot = withCardKind(p, CardKind.BY_SLOT)
        assertEquals(AxisAction.Pick(slot = 1), toSlot)
        a = setCardSlot(a, 0, 0, toSlot)
        assertValid(a)

        assertEquals(CardKind.BY_TYPE, cardKindOf(p))
        assertEquals(CardKind.BY_SLOT, cardKindOf(toSlot))
        assertEquals(CardKind.NOBLE, cardKindOf(AxisAction.PickNoble(servant = 2)))
        assertSame("写法没变就原样返回，从者与否则照留", p, withCardKind(p, CardKind.BY_TYPE))
        assertEquals(AxisAction.PickNoble(servant = 1), withCardKind(p, CardKind.NOBLE))
        assertEquals(AxisAction.Pick(type = PickType.ANY), withCardKind(AxisAction.PickNoble(servant = 2), CardKind.BY_TYPE))
        assertEquals(AxisAction.Pick(type = PickType.ANY), withCardKind(toSlot, CardKind.BY_TYPE))
    }

    // ---- 子项目 A 决定 11：编辑器选从者带职介星级、自动补全、助战勾选 ----
    // 对**真实的** servants.tsv 断言：这些规则的意义就在于名录里实际有哪些同名从者。

    private val all by lazy { parseServantIndex(File("src/main/assets/servants.tsv").readText()) }
    private fun entry(id: Int) = all.first { it.id == id }
    private fun at(a: Axis, pos: Int) = a.servants.first { it.pos == pos }

    @Test
    fun `选卡斯特的狂阶版本填上职介`() {
        // 阿尔托莉雅·卡斯特：术 284 / 狂 386，同名两职介、星级都是 5
        val a = setServant(newAxis("t"), 2, entry(386), all)
        assertEquals(ServantRef(2, "阿尔托莉雅·卡斯特", ServantClass.BERSERKER, null), at(a, 2))
        assertValid(a)
    }

    @Test
    fun `名字唯一时不填星级`() {
        // 先填一位要星级的，再换成太公望：职介与星级必须跟着换掉，不能留着伊丽莎白的「枪·5★」
        var a = setSupport(newAxis("t"), 1, true)
        a = setServant(a, 1, entry(457), all)
        a = setServant(a, 1, entry(331), all)
        assertEquals(ServantRef(1, "太公望", ServantClass.RIDER, null, support = true), at(a, 1))
        assertValid(a)
    }

    @Test
    fun `伊丽莎白填上星级`() {
        // 伊丽莎白·巴托里：枪 4★ 18 / 枪 5★ 457，同名同职介只能靠星级区分
        var a = setServant(newAxis("t"), 1, entry(457), all)
        a = setServant(a, 3, entry(18), all)
        assertEquals(ServantRef(1, "伊丽莎白·巴托里", ServantClass.LANCER, 5), at(a, 1))
        assertEquals(ServantRef(3, "伊丽莎白·巴托里", ServantClass.LANCER, 4), at(a, 3))
        assertValid(a)
    }

    @Test
    fun `改回任意清掉名字职介星级助战与下限`() {
        var a = setServant(newAxis("t"), 2, entry(457), all)
        a = setSupport(a, 2, true)
        a = setSupportMinimum(a, 2, 90, 5)
        a = setSupportGrand(a, 2, true)
        a = setServant(a, 3, entry(331), all)
        a = clearServant(a, 2)
        assertEquals(ServantRef(2, ""), at(a, 2))
        assertEquals("别的位不动", ServantRef(3, "太公望", ServantClass.RIDER, null), at(a, 3))
        assertValid(a)
    }

    @Test
    fun `打开旧轴自动补全唯一职介`() {
        fun old(vararg labels: ServantRef) = Axis(name = "旧轴", servants = labels.toList(), turns = listOf(newTurn()))

        val a = autofillServants(
            old(ServantRef(1, "太公望"), ServantRef(2, "岸波白野", support = true), ServantRef(3, "光之高扬斯卡娅#1")),
            all,
        )
        assertEquals(ServantRef(1, "太公望", ServantClass.RIDER, null), at(a, 1))
        // 岸波白野两位同名同职介同星级，算一种——补上月癌，不补星级，助战标记照留
        assertEquals(ServantRef(2, "岸波白野", ServantClass.MOON_CANCER, null, support = true), at(a, 2))
        assertEquals("名录里没有的名字原样不动", ServantRef(3, "光之高扬斯卡娅#1"), at(a, 3))
        assertValid(a)

        val b = autofillServants(
            old(ServantRef(1, "阿尔托莉雅·卡斯特", ServantClass.CASTER), ServantRef(2, ""), ServantRef(3, "伊丽莎白·巴托里", ServantClass.LANCER, 5)),
            all,
        )
        assertEquals("已填的不动", ServantRef(1, "阿尔托莉雅·卡斯特", ServantClass.CASTER), at(b, 1))
        assertEquals(ServantRef(2, ""), at(b, 2))
        assertEquals(ServantRef(3, "伊丽莎白·巴托里", ServantClass.LANCER, 5), at(b, 3))
    }

    @Test
    fun `多职介的旧轴不自动补`() {
        val old = Axis(
            name = "旧轴",
            servants = listOf(
                ServantRef(1, "阿尔托莉雅·卡斯特"),
                ServantRef(2, "伊丽莎白·巴托里"),
                ServantRef(3, "斯卡哈·斯卡蒂"),
            ),
            turns = listOf(newTurn()),
        )
        assertEquals(old, autofillServants(old, all))
    }

    @Test
    fun `助战勾选互斥`() {
        var a = setSupport(newAxis("t"), 1, true)
        assertEquals(listOf(true, false, false), a.servants.map { it.support })
        a = setSupport(a, 3, true)
        assertEquals("勾一个自动取消其他", listOf(false, false, true), a.servants.map { it.support })
        a = setSupport(a, 3, false)
        assertEquals(listOf(false, false, false), a.servants.map { it.support })
        assertValid(a)
        assertTrue(runCatching { setSupport(a, 4, true) }.exceptionOrNull() is IllegalArgumentException)
    }

    private val essences by lazy {
        val templates = File("src/main/assets/support-essences.tsv").useLines { lines ->
            parseEssenceCatalog(lines.take(2)).map { it.template }.toSet()
        }
        mapOf(EssenceSlot.MAIN to templates)
    }

    @Test
    fun `移至后排带走全部助战条件且保留首发信息和连招`() {
        val original = addSkillAction(setServant(newAxis("t"), 2, entry(457), all), 0, skill(2, 1))
        var a = setSupport(original, 2, true)
        a = setSupportMinimum(a, 2, 100, 3)
        a = setSupportGrand(a, 2, true)
        a = setSupportEssences(a, 2, essences)
        val support = at(a, 2)

        for (pos in 4..6) {
            a = moveSupportToBench(a, pos)
            assertEquals(original.copy(benchSupport = support.copy(pos = pos)), a)
            assertEquals(support.copy(pos = pos), a.supportRef)
            assertEquals(a, AxisParser.parse(AxisParser.serialize(a)))
        }
        assertEquals(original, clearBenchSupport(a))
    }

    @Test
    fun `后排选人取消前排助战 再勾前排清掉后排`() {
        val original = setServant(newAxis("t"), 3, entry(331), all)
        val front = setSupportGrand(setSupport(original, 3, true), 3, true)
        val bench = setBenchSupport(front, 5, entry(457), all)
        val ref = ServantRef(5, "伊丽莎白·巴托里", ServantClass.LANCER, 5, support = true)
        assertEquals(original.copy(benchSupport = ref), bench)
        assertEquals(bench, setSupport(bench, 3, false))
        assertEquals(setSupport(original, 3, true), setSupport(bench, 3, true))
        assertEquals(original, clearServant(bench, 5))
        assertEquals(front, clearBenchSupport(front))
    }

    @Test
    fun `后排可改全部筛选条件 换人和换位时保留`() {
        val original = newAxis("t")
        var a = setBenchSupport(original, 4, entry(457), all)
        a = setSupportMinimum(a, 4, 120, 5)
        a = setSupportGrand(a, 4, true)
        a = setSupportEssences(a, 4, essences)
        a = setServant(a, 4, entry(331), all)
        val ref = ServantRef(4, "太公望", ServantClass.RIDER, support = true,
            minLevel = 120, minNp = 5, grand = true, essences = essences)
        assertEquals(ref, a.benchSupport)
        a = setBenchSupport(a, 6, entry(18), all)
        assertEquals(ref.copy(pos = 6, label = "伊丽莎白·巴托里", cls = ServantClass.LANCER, rarity = 4), a.supportRef)
        assertEquals(original, clearBenchSupport(a))
        assertThrows(IllegalArgumentException::class.java) { setSupportGrand(a, 4, false) }
    }

    @Test
    fun `后排助战只补全唯一职介`() {
        val ref = ServantRef(4, "太公望", support = true, minNp = 2)
        val a = newAxis("t").copy(benchSupport = ref)
        assertEquals(ref.copy(cls = ServantClass.RIDER), autofillServants(a, all).benchSupport)
        val ambiguous = a.copy(benchSupport = ref.copy(label = "阿尔托莉雅·卡斯特"))
        assertEquals(ambiguous, autofillServants(ambiguous, all))
    }

    @Test
    fun `后排必须有助战名字且位置必须为四至六`() {
        val a = newAxis("t")
        assertThrows(IllegalArgumentException::class.java) { moveSupportToBench(a, 4) }
        assertThrows(IllegalArgumentException::class.java) { moveSupportToBench(setSupport(a, 1, true), 4) }
        val bench = setBenchSupport(a, 4, entry(331), all)
        for (pos in listOf(3, 7)) {
            assertThrows(IllegalArgumentException::class.java) { setBenchSupport(a, pos, entry(331), all) }
            assertThrows(IllegalArgumentException::class.java) { moveSupportToBench(bench, pos) }
        }
    }

    // ---- 决定 12：助战的最低等级 / 宝具 ----

    @Test
    fun `设下限`() {
        var a = setSupport(newAxis("t"), 2, true)
        a = setSupportMinimum(a, 2, minLevel = 100, minNp = 2)
        assertEquals(100 to 2, at(a, 2).minLevel to at(a, 2).minNp)
        assertValid(a)
        a = setSupportMinimum(a, 2, minLevel = null, minNp = 5)
        assertEquals("改回不限", null to 5, at(a, 2).minLevel to at(a, 2).minNp)
        // 换人（同一位上）下限照留——它跟着「位」走，同助战标记
        a = setServant(a, 2, entry(331), all)
        assertEquals(ServantRef(2, "太公望", ServantClass.RIDER, null, support = true, minNp = 5), at(a, 2))
        // 不是助战的位不能设（AxisParser 拒绝）
        assertTrue(runCatching { setSupportMinimum(a, 1, 90, null) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { setSupportMinimum(a, 4, 90, null) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(SUPPORT_MIN_LEVEL_CHOICES, listOf(null, 60, 70, 80, 90, 100, 110, 120))
        assertEquals(SUPPORT_MIN_NP_CHOICES, listOf(null, 2, 3, 4, 5))
    }

    @Test
    fun `设冠位`() {
        var a = setSupport(newAxis("t"), 2, true)
        a = setSupportGrand(a, 2, true)
        assertTrue(at(a, 2).grand)
        assertValid(a)
        // 跟下限一样跟着「位」走：同一位换人照留
        a = setServant(a, 2, entry(331), all)
        assertTrue(at(a, 2).grand)
        a = setSupportGrand(a, 2, false)
        assertFalse(at(a, 2).grand)
        // 不是助战的位不能设（AxisParser 拒绝）
        assertTrue(runCatching { setSupportGrand(a, 1, true) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `取消助战或改给别人清掉冠位`() {
        var a = setSupportGrand(setSupport(newAxis("t"), 1, true), 1, true)
        assertEquals(ServantRef(1, ""), at(setSupport(a, 1, false), 1))
        a = setSupport(a, 3, true)
        assertEquals(ServantRef(1, ""), at(a, 1))
        assertEquals("新的那位不要求冠位", ServantRef(3, "", support = true), at(a, 3))
        assertValid(a)
    }

    @Test
    fun `取消助战清掉下限`() {
        var a = setSupport(newAxis("t"), 1, true)
        a = setSupportMinimum(a, 1, minLevel = 90, minNp = 3)
        a = setSupport(a, 1, false)
        assertEquals(ServantRef(1, ""), at(a, 1))
        assertValid(a)
    }

    @Test
    fun `助战改给别人清掉原来那位的下限`() {
        var a = setSupport(newAxis("t"), 1, true)
        a = setSupportMinimum(a, 1, minLevel = 90, minNp = 3)
        a = setSupport(a, 3, true)
        assertEquals(ServantRef(1, ""), at(a, 1))
        assertEquals("新的那位不带下限", ServantRef(3, "", support = true), at(a, 3))
        assertValid(a)
        // 再勾一次同一位：已设的下限不动
        a = setSupportMinimum(a, 3, minLevel = 120, minNp = null)
        a = setSupport(a, 3, true)
        assertEquals(120, at(a, 3).minLevel)
    }

    @Test
    fun `岸波白野只有一个选项`() {
        assertEquals(listOf(424), servantOptions("岸波白野", all).map { it.id })
        assertEquals(listOf(284, 386), servantOptions("阿尔托莉雅·卡斯特", all).map { it.id })
        assertEquals(listOf(18, 457), servantOptions("伊丽莎白·巴托里", all).map { it.id })
        assertEquals(listOf(331), servantOptions("太公望", all).map { it.id })
        assertEquals(emptyList<Int>(), servantOptions("光之高扬斯卡娅#1", all).map { it.id })
    }
}
