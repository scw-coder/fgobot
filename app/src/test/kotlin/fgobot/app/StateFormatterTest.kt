package fgobot.app

import fgobot.vision.BattleState
import fgobot.vision.Card
import fgobot.vision.CardType
import fgobot.vision.Scene
import fgobot.vision.SkillState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 覆盖 [formatState]：纯函数，不需要设备。
 */
class StateFormatterTest {

    @Test
    fun `UNKNOWN 场景所有列表为空时只有场景和耗时一行`() {
        val state = BattleState(scene = Scene.UNKNOWN)
        assertEquals("UNKNOWN  15ms", formatState(state, 15))
    }

    @Test
    fun `WAVE_TRANSITION 与 BATTLE_END 同样只有一行`() {
        assertEquals(
            "WAVE_TRANSITION  8ms",
            formatState(BattleState(scene = Scene.WAVE_TRANSITION), 8),
        )
        assertEquals(
            "BATTLE_END  8ms",
            formatState(BattleState(scene = Scene.BATTLE_END), 8),
        )
    }

    @Test
    fun `SKILL_PHASE 展示 9 个技能字符与宝具充能`() {
        val skills = buildList {
            for (servant in 1..3) {
                for (slot in 1..3) {
                    // 从者 2 的技能全部冷却，其余全部就绪，制造可判别的图案
                    add(SkillState(servant, slot, available = servant != 2))
                }
            }
        }
        val state = BattleState(
            scene = Scene.SKILL_PHASE,
            skills = skills,
            npGauges = listOf(100, 42, 0),
        )
        val expected = "SKILL_PHASE  20ms\n技能: ooo...ooo\n宝具充能: 100/42/0"
        assertEquals(expected, formatState(state, 20))
    }

    @Test
    fun `从者不在场时技能与宝具充能都显示为占位符而不是 o、点或数字`() {
        val skills = buildList {
            for (slot in 1..3) add(SkillState(1, slot, available = false))
            for (servant in 2..3) for (slot in 1..3) add(SkillState(servant, slot, available = null))
        }
        val state = BattleState(
            scene = Scene.SKILL_PHASE,
            skills = skills,
            npGauges = listOf(37, null, null),
        )
        val expected = "SKILL_PHASE  9ms\n技能: ...------\n宝具充能: 37/-/-"
        assertEquals(expected, formatState(state, 9))
    }

    @Test
    fun `CARD_SELECT 展示命令卡卡型但不展示归属`() {
        val commandCards = listOf(
            Card(slot = 1, type = CardType.BUSTER, owner = Card.OWNER_UNKNOWN, isNoble = false, confidence = 0.9f),
            Card(slot = 2, type = CardType.ARTS, owner = Card.OWNER_UNKNOWN, isNoble = false, confidence = 0.9f),
            Card(slot = 3, type = CardType.QUICK, owner = Card.OWNER_UNKNOWN, isNoble = false, confidence = 0.9f),
            Card(slot = 4, type = CardType.BUSTER, owner = Card.OWNER_UNKNOWN, isNoble = false, confidence = 0.9f),
            Card(slot = 5, type = CardType.ARTS, owner = Card.OWNER_UNKNOWN, isNoble = false, confidence = 0.9f),
        )
        val state = BattleState(scene = Scene.CARD_SELECT, commandCards = commandCards)
        val text = formatState(state, 30)

        assertEquals("CARD_SELECT  30ms\n卡: 红 蓝 绿 红 蓝", text)
        // owner 恒为 Card.OWNER_UNKNOWN(0)——显式确认卡行里没有掺进那个 0
        assertFalse("命令卡不应该显示归属数字", text.contains("0红") || text.contains("0蓝") || text.contains("0绿"))
    }

    @Test
    fun `CARD_SELECT 有宝具卡时展示可靠的槽位归属`() {
        val nobleCards = listOf(
            Card(slot = 2, type = CardType.BUSTER, owner = 1, isNoble = true, confidence = 0.95f),
            Card(slot = 4, type = CardType.QUICK, owner = 3, isNoble = true, confidence = 0.95f),
        )
        val state = BattleState(scene = Scene.CARD_SELECT, nobleCards = nobleCards)
        assertEquals("CARD_SELECT  12ms\n宝具: 1红 3绿", formatState(state, 12))
    }

    @Test
    fun `多个非空字段按固定顺序拼成多行`() {
        val state = BattleState(
            scene = Scene.CARD_SELECT,
            commandCards = listOf(
                Card(1, CardType.QUICK, Card.OWNER_UNKNOWN, false, 0.9f),
            ),
            nobleCards = listOf(
                Card(3, CardType.ARTS, 2, true, 0.9f),
            ),
            npGauges = listOf(100, 0, 55),
        )
        val expected = "CARD_SELECT  5ms\n卡: 绿\n宝具: 2蓝\n宝具充能: 100/0/55"
        assertEquals(expected, formatState(state, 5))
    }
}
