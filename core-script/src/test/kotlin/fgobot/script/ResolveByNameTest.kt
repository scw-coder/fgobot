package fgobot.script

import fgobot.vision.ServantClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolveByNameTest {

    /** 声明序号 1/2/3 分别是 A/B/C 的一条轴，动作覆盖全部六个 op。 */
    private fun axisABC() = Axis(
        name = "t",
        servants = listOf(ServantRef(1, "A"), ServantRef(2, "B"), ServantRef(3, "C")),
        turns = listOf(
            TurnSpec(
                listOf(
                    AxisAction.Skill(servant = 1, slot = 2, target = 3),
                    AxisAction.Skill(servant = 3, slot = 1, target = null),
                    AxisAction.MasterSkill(slot = 3, target = 2),
                    AxisAction.PickNoble(servant = 2),
                    AxisAction.Pick(slot = 4),
                    AxisAction.Attack,
                    // 追加在**末尾**是为了不动上面几条既有断言的下标。这条轴是直接构造的、
                    // 不经 AxisParser，所以 attack 之后还有别的动作也无妨。
                    AxisAction.OrderChange(field = 1, bench = 2),
                )
            )
        ),
    )

    private fun actionsOf(a: Axis) = a.turns[0].actions

    @Test
    fun `场上顺序与声明一致时是恒等映射`() {
        val r = resolveByName(axisABC(), listOf("A", "B", "C"))
        assertTrue(r is ResolveResult.Resolved)
        assertEquals(actionsOf(axisABC()), actionsOf((r as ResolveResult.Resolved).axis))
    }

    @Test
    fun `场上乱序时 servant 与 target 都被重写成场上槽位`() {
        // 场上：槽1=B 槽2=C 槽3=A  =>  声明1(A)->槽3、声明2(B)->槽1、声明3(C)->槽2
        val r = resolveByName(axisABC(), listOf("B", "C", "A")) as ResolveResult.Resolved
        val acts = actionsOf(r.axis)
        assertEquals(AxisAction.Skill(servant = 3, slot = 2, target = 2), acts[0])
        assertEquals(AxisAction.Skill(servant = 2, slot = 1, target = null), acts[1])
        assertEquals(AxisAction.MasterSkill(slot = 3, target = 1), acts[2])
        assertEquals(AxisAction.PickNoble(servant = 1), acts[3])
    }

    @Test
    fun `技能位与卡位不被当成从者重写`() {
        val r = resolveByName(axisABC(), listOf("B", "C", "A")) as ResolveResult.Resolved
        val acts = actionsOf(r.axis)
        assertEquals("Skill.slot 是技能位", 2, (acts[0] as AxisAction.Skill).slot)
        assertEquals("MasterSkill.slot 是御主技能位", 3, (acts[2] as AxisAction.MasterSkill).slot)
        assertEquals("Pick.slot 是卡位", 4, (acts[4] as AxisAction.Pick).slot)
        assertEquals(AxisAction.Attack, acts[5])
    }

    @Test
    fun `Pick 卡位号落在从者序号范围内也不会被误当成从者重写`() {
        // brief 原用例里 Pick(slot = 4) 落在声明序号 1..3 之外，mapSlot 的
        // 越界回退恰好让「误当从者重写」和「原样保留」结果相同，抓不住这类变异
        // （比如把 Pick 分支改成 a.copy(slot = a.slot?.let(::mapSlot))）。
        // 这里换成落在 1..3 内、且乱序后确实会被重映射的卡位号，堵上这个洞：
        // 若被误当从者重写，slot=1 会变成 mapSlot(1)=3，而不是原样的 1。
        val axis = Axis(
            name = "t",
            servants = axisABC().servants,
            turns = listOf(TurnSpec(listOf(AxisAction.Pick(slot = 1)))),
        )
        val r = resolveByName(axis, listOf("B", "C", "A")) as ResolveResult.Resolved
        assertEquals(AxisAction.Pick(slot = 1), r.axis.turns[0].actions[0])
    }

    @Test
    fun `解析后的 servants 指针也指向场上槽位`() {
        val r = resolveByName(axisABC(), listOf("B", "C", "A")) as ResolveResult.Resolved
        assertEquals(
            listOf(ServantRef(3, "A"), ServantRef(1, "B"), ServantRef(2, "C")),
            r.axis.servants.sortedBy { it.label },
        )
    }

    @Test
    fun `同名从者按槽位升序依次分配`() {
        // 声明 1/2 同名 X，场上槽 1 与槽 3 是 X => 声明1->槽1、声明2->槽3
        val axis = Axis(
            "t",
            listOf(ServantRef(1, "X"), ServantRef(2, "X"), ServantRef(3, "Y")),
            listOf(TurnSpec(listOf(AxisAction.PickNoble(1), AxisAction.PickNoble(2)))),
        )
        val r = resolveByName(axis, listOf("X", "Y", "X")) as ResolveResult.Resolved
        assertEquals(AxisAction.PickNoble(1), r.axis.turns[0].actions[0])
        assertEquals(AxisAction.PickNoble(3), r.axis.turns[0].actions[1])
    }

    @Test
    fun `多重集合不等时返回 Mismatch 并带上双方名单`() {
        val r = resolveByName(axisABC(), listOf("A", "B", "D"))
        assertTrue(r is ResolveResult.Mismatch)
        r as ResolveResult.Mismatch
        assertEquals(listOf("A", "B", "C"), r.expected.sorted())
        assertEquals(listOf("A", "B", "D"), r.actual.sorted())
    }

    @Test
    fun `重数不同也算 Mismatch`() {
        val axis = Axis(
            "t",
            listOf(ServantRef(1, "X"), ServantRef(2, "X"), ServantRef(3, "Y")),
            listOf(TurnSpec(listOf(AxisAction.Attack))),
        )
        // 集合相同({X,Y})但重数不同 —— 用 Set 比会漏掉这一条
        assertTrue(resolveByName(axis, listOf("X", "Y", "Y")) is ResolveResult.Mismatch)
    }

    @Test
    fun `有槽认不出时返回 Unresolvable 并列出槽号`() {
        val r = resolveByName(axisABC(), listOf("A", null, null))
        assertTrue(r is ResolveResult.Unresolvable)
        assertEquals(listOf(2, 3), (r as ResolveResult.Unresolvable).unknownSlots)
    }

    @Test
    fun `认不出优先于不匹配`() {
        // 既有 null 又对不上时，应报 Unresolvable（退回按槽位跑），
        // 而不是 Mismatch（停机）——认不出时根本无从判断对不对得上。
        assertTrue(resolveByName(axisABC(), listOf("D", null, "C")) is ResolveResult.Unresolvable)
    }

    /**
     * spec §九测试策略点名要测的一条：`servant == target` 合法（换人后「给自己
     * 上 buff」是常规写法，spec §五已核实 `AxisParser` 不会拒绝它）。
     * 重映射对 `servant`/`target` 用同一个 [mapSlot]，所以两者相等这个关系
     * 在重写前后必须保持——这里钉住它。
     */
    @Test
    fun `servant 与 target 相同时合法，重映射后仍然相同`() {
        val axis = Axis(
            "t",
            axisABC().servants,
            listOf(TurnSpec(listOf(AxisAction.Skill(servant = 1, slot = 1, target = 1)))),
        )
        val r = resolveByName(axis, listOf("B", "C", "A")) as ResolveResult.Resolved
        val skill = r.axis.turns[0].actions[0] as AxisAction.Skill
        assertEquals("声明 1(A) 场上是槽 3", 3, skill.servant)
        assertEquals("servant == target 的关系在重映射后必须保持", skill.servant, skill.target)
    }

    @Test
    fun `onField 长度不是 3 时抛异常`() {
        try {
            resolveByName(axisABC(), listOf("A", "B"))
            throw AssertionError("应当抛异常")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("3"))
        }
    }

    /**
     * C spec 决定 6：field 是场上槽位，必须与 servant/target 走同一个置换；
     * bench 是候补序号，B 对候补一无所知，原样保留。
     */
    @Test
    fun `orderChange 的 field 被重写而 bench 原样保留`() {
        // 场上：槽1=B 槽2=C 槽3=A  =>  声明1(A)->槽3
        val r = resolveByName(axisABC(), listOf("B", "C", "A")) as ResolveResult.Resolved
        assertEquals(AxisAction.OrderChange(field = 3, bench = 2, slot = 3), actionsOf(r.axis)[6])
    }

    /**
     * 子项目 E Review Focus 2：阵容核对按名字重排了位置，`pick.servant` 与 `orElse` 每条的
     * `servant` 都要跟着改，漏了换了位置的队伍会认错人（E spec E3）。不带 servant 的规则保持 null。
     */
    @Test
    fun `置换重写选卡规则里的从者`() {
        val pick = AxisAction.Pick(
            type = PickType.BUSTER, servant = 3,
            orElse = listOf(PickRule(PickType.ANY, 3), PickRule(PickType.BUSTER)),
        )
        val axis = Axis("t", axisABC().servants, listOf(TurnSpec(listOf(pick))))
        // 场上：槽1=C 槽2=A 槽3=B  =>  声明3(C)->槽1
        val r = resolveByName(axis, listOf("C", "A", "B")) as ResolveResult.Resolved
        assertEquals(
            AxisAction.Pick(
                type = PickType.BUSTER, servant = 1,
                orElse = listOf(PickRule(PickType.ANY, 1), PickRule(PickType.BUSTER, null)),
            ),
            r.axis.turns[0].actions[0],
        )
    }

    /**
     * 子项目 A 给 [ServantRef] 加了 cls / rarity / support（选助战用）。重排只该改 pos：
     * 三位各带不同的值，才能同时抓住「字段丢了」和「字段跟错了人」。
     */
    @Test
    fun `按名字重排保留职介星级与助战`() {
        val axis = axisABC().copy(
            servants = listOf(
                ServantRef(1, "A", cls = ServantClass.CASTER, rarity = 5, support = true),
                ServantRef(2, "B", cls = ServantClass.SABER, rarity = 4),
                ServantRef(3, "C", rarity = 0),
            )
        )
        // 场上：槽1=B 槽2=C 槽3=A  =>  A->槽3、B->槽1、C->槽2
        val r = resolveByName(axis, listOf("B", "C", "A")) as ResolveResult.Resolved
        assertEquals(
            listOf(
                ServantRef(3, "A", cls = ServantClass.CASTER, rarity = 5, support = true),
                ServantRef(1, "B", cls = ServantClass.SABER, rarity = 4),
                ServantRef(2, "C", rarity = 0),
            ),
            r.axis.servants.sortedBy { it.label },
        )
    }

    // ---- 名字留空的位置：随便谁上，不参与这条轴 ------------------------------

    /** 前两个位置同名，第三个位置留空。 */
    private fun axisXXFree() = Axis(
        "t",
        listOf(ServantRef(1, "X"), ServantRef(2, "X", support = true), ServantRef(3, "")),
        listOf(TurnSpec(listOf(AxisAction.PickNoble(1), AxisAction.Skill(servant = 2, slot = 1, target = 1)))),
    )

    @Test
    fun `留空的位置场上是谁都放行`() {
        val r = resolveByName(axisXXFree(), listOf("X", "X", "Z"))
        assertTrue("$r", r is ResolveResult.Resolved)
        assertEquals(actionsOf(axisXXFree()), actionsOf((r as ResolveResult.Resolved).axis))
    }

    @Test
    fun `留空的位置上认不出名字也放行`() {
        assertTrue(resolveByName(axisXXFree(), listOf("X", "X", null)) is ResolveResult.Resolved)
    }

    @Test
    fun `留空位不在 3 号时写了名字的人按名字对位、留空位拿剩下的槽`() {
        // 场上：槽1=Z（不参与） 槽2=X 槽3=X  =>  声明1->槽2、声明2->槽3、声明3（留空）->槽1
        val r = resolveByName(axisXXFree(), listOf("Z", "X", "X")) as ResolveResult.Resolved
        assertEquals(
            listOf(AxisAction.PickNoble(2), AxisAction.Skill(servant = 3, slot = 1, target = 2)),
            actionsOf(r.axis),
        )
        assertEquals(
            listOf(ServantRef(1, ""), ServantRef(2, "X"), ServantRef(3, "X", support = true)),
            r.axis.servants.sortedBy { it.pos },
        )
    }

    @Test
    fun `写了名字的人缺席、而场上有认不出的槽时退回按槽位跑`() {
        // 认不出的槽 3 可能就是第二个 X，无从判断
        val r = resolveByName(axisXXFree(), listOf("X", "Z", null))
        assertEquals(ResolveResult.Unresolvable(listOf(3)), r)
    }

    @Test
    fun `写了名字的人缺席、三个槽都认出来时是 Mismatch`() {
        val r = resolveByName(axisXXFree(), listOf("X", "Z", "W"))
        assertEquals(ResolveResult.Mismatch(listOf("X", "X", ""), listOf("X", "Z", "W")), r)
    }

    @Test
    fun `三个都留空时不核对`() {
        val axis = Axis("t", (1..3).map { ServantRef(it, "") }, listOf(TurnSpec(listOf(AxisAction.Attack))))
        assertTrue(resolveByName(axis, listOf(null, "Z", null)) is ResolveResult.Resolved)
    }

    @Test
    fun `名字只有空白也算留空`() {
        val axis = axisXXFree().copy(servants = axisXXFree().servants.map { if (it.pos == 3) it.copy(label = "  ") else it })
        assertTrue(resolveByName(axis, listOf("X", "X", "Z")) is ResolveResult.Resolved)
    }
}
