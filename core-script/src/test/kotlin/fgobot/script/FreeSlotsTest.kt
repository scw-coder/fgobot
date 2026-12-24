package fgobot.script

import org.junit.Assert.assertEquals
import org.junit.Test

class FreeSlotsTest {

    /** 声明 1/2 是 X，声明 3 留空；回合 1 放进 [actions]。 */
    private fun axisWith(vararg actions: AxisAction, support3: Boolean = false) = Axis(
        "t",
        listOf(ServantRef(1, "X"), ServantRef(2, "X"), ServantRef(3, "", support = support3)),
        listOf(TurnSpec(actions.toList())),
    )

    @Test
    fun `不碰留空位置的轴没有问题`() {
        val axis = axisWith(
            AxisAction.Skill(1, 2, target = 2),
            AxisAction.MasterSkill(1, target = 1),
            AxisAction.MasterSkill(2),
            AxisAction.OrderChange(field = 1, bench = 3),
            AxisAction.PeekCards,
            AxisAction.Attack,
            AxisAction.PickNoble(1),
            AxisAction.Pick(type = PickType.BUSTER, servant = 2, orElse = listOf(PickRule(PickType.ANY))),
            AxisAction.Pick(slot = 3),
        )
        assertEquals(emptyList<String>(), freeSlotProblems(axis))
    }

    @Test
    fun `每一种指向留空位置的动作都点名回合与动作`() {
        val axis = axisWith(
            AxisAction.Skill(3, 1),
            AxisAction.Skill(1, 1, target = 3),
            AxisAction.MasterSkill(2, target = 3),
            AxisAction.OrderChange(field = 3, bench = 1),
            AxisAction.Attack,
            AxisAction.PickNoble(3),
            AxisAction.Pick(type = PickType.ARTS, servant = 3),
            AxisAction.Pick(type = PickType.ARTS, servant = 1, orElse = listOf(PickRule(PickType.ANY), PickRule(PickType.ANY, 3))),
        )
        assertEquals(
            listOf(
                "回合 1 动作 1：给 3 号位放技能，但 3 号位名字留空（不参与）",
                "回合 1 动作 2：技能目标是 3 号位，但 3 号位名字留空（不参与）",
                "回合 1 动作 3：御主技能目标是 3 号位，但 3 号位名字留空（不参与）",
                "回合 1 动作 4：换下 3 号位，但 3 号位名字留空（不参与）",
                "回合 1 动作 6：选 3 号位的宝具，但 3 号位名字留空（不参与）",
                "回合 1 动作 7：选 3 号位的卡，但 3 号位名字留空（不参与）",
                "回合 1 动作 8：「否则」第 2 条选 3 号位的卡，但 3 号位名字留空（不参与）",
            ),
            freeSlotProblems(axis),
        )
    }

    @Test
    fun `留空的位置不能标助战`() {
        assertEquals(
            listOf("3 号位名字留空（不参与），不能标助战"),
            freeSlotProblems(axisWith(AxisAction.Attack, support3 = true)),
        )
    }

    @Test
    fun `回合号从 1 数`() {
        val axis = axisWith(AxisAction.Attack).let {
            it.copy(turns = it.turns + TurnSpec(listOf(AxisAction.Attack, AxisAction.PickNoble(3))))
        }
        assertEquals(listOf("回合 2 动作 2：选 3 号位的宝具，但 3 号位名字留空（不参与）"), freeSlotProblems(axis))
    }
}
