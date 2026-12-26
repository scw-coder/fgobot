package fgobot.script

import fgobot.vision.Card
import fgobot.vision.CardSnapshot
import fgobot.vision.CardType
import fgobot.vision.Roi
import fgobot.vision.Rois
import fgobot.vision.Scene
import fgobot.vision.ServantClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchSupportOrderChangeTest {
    private val support = ServantRef(
        pos = 4, label = "河上彦斋", cls = ServantClass.ASSASSIN, support = true,
        minLevel = 120, minNp = 5, grand = true,
    )
    private val red = AxisAction.Pick(
        type = PickType.BUSTER, servant = 3, orElse = listOf(PickRule(PickType.ANY, 3)),
    )
    private val axis = Axis(
        name = "刷牌后换入助战",
        servants = listOf(ServantRef(1, "甲"), ServantRef(2, "乙"), ServantRef(3, "U－奥尔加玛丽")),
        benchSupport = support,
        turns = listOf(
            TurnSpec(
                listOf(
                    AxisAction.Skill(servant = 3, slot = 1),
                    AxisAction.OrderChange(field = 3, bench = 1),
                    AxisAction.Skill(servant = 1, slot = 3, target = 3),
                    AxisAction.Skill(servant = 3, slot = 2),
                    AxisAction.Attack,
                    AxisAction.PickNoble(servant = 3), red, red,
                ),
            ),
        ),
    )

    // 轴 1、2、3 号分别在场上 3、1、2 号位。候补 1 始终是编队第 4 位。
    private val onField = listOf("乙", "U－奥尔加玛丽", "甲")

    private fun resolved(): Axis {
        val result = resolveByName(AxisParser.parse(AxisParser.serialize(axis)), onField)
        assertTrue("三位首发都识别成功时应通过核对，实际 $result", result is ResolveResult.Resolved)
        return (result as ResolveResult.Resolved).axis
    }

    @Test
    fun `核对真实首发并保留后排助战的编队位置和筛选条件`() {
        val resolved = resolved()
        assertEquals(onField, resolved.servants.sortedBy { it.pos }.map { it.label })
        assertEquals(support, resolved.benchSupport)
        assertEquals(support, resolved.supportRef)
        assertTrue(freeSlotProblems(resolved).isEmpty())

        val wrong = listOf("甲", "乙", support.label)
        assertEquals(ResolveResult.Mismatch(axis.servants.map { it.label }, wrong), resolveByName(axis, wrong))
    }

    @Test
    fun `刷牌人换位后按实际位置换下并重取助战参考图再放技能`() {
        val steps = compileAxis(resolved()).takeWhile { it !is QueueStep.TapCard }
        val reference = listOf(QueueStep.TapPortrait(2), QueueStep.CaptureReference(2), QueueStep.TapCloseDetail())
        assertEquals(
            reference + listOf(
                QueueStep.TapSkill(2, 1, hasTarget = false),
                QueueStep.TapMasterExpand(),
                QueueStep.TapMasterSkill(3, hasTarget = false, opensOrderChange = true),
                QueueStep.TapOrderCard(2),
                QueueStep.TapOrderCard(4),
                QueueStep.TapOrderConfirm(),
            ) + reference + listOf(
                QueueStep.TapSkill(3, 3, hasTarget = true),
                QueueStep.TapTarget(2),
                QueueStep.TapSkill(2, 2, hasTarget = false),
                QueueStep.TapAttack(),
            ),
            steps.map { it.stripOrigin() },
        )
    }

    @Test
    fun `换入助战后宝具和指令卡的首选及否则规则均指向新上场位置`() {
        val steps = compileAxis(resolved())
        val mappedRed = red.copy(servant = 2, orElse = listOf(PickRule(PickType.ANY, 2)))
        assertEquals(
            listOf(AxisAction.PickNoble(2), mappedRed, mappedRed),
            steps.filterIsInstance<QueueStep.TapCard>().map { it.pick },
        )
        // 五张卡都来自换入的 2 号位。首张指令卡取唯一的红卡，第二张走同一从者的任意卡。
        val hand = CardSnapshot(
            commandCards = (1..5).map { slot ->
                val type = if (slot == 4) CardType.BUSTER else CardType.ARTS
                Card(slot, type, owner = 2, isNoble = false, confidence = 1f)
            },
            nobleCards = listOf(Card(2, CardType.BUSTER, owner = 2, isNoble = true, confidence = 1f)),
        )
        val cursor = Cursor(steps, index = steps.indexOfFirst { it is QueueStep.TapCard }, snapshot = hand)
        val decision = Engine.decide(Scene.CARD_SELECT, MIN_STABLE_FRAMES, cursor, 1000L, 100L)
        assertTrue("应能排出宝具和两张指令卡，实际 $decision", decision is Decision.Tap)
        fun center(r: Roi) = TapPoint(r.x + r.w / 2, r.y + r.h / 2)
        assertEquals(center(Rois.nobleCard(2)), (decision as Decision.Tap).point)
        assertEquals(
            listOf(PlannedCard(center(Rois.commandCard(4)), 4), PlannedCard(center(Rois.commandCard(1)), 1)),
            decision.next.pendingCards,
        )
    }
}
