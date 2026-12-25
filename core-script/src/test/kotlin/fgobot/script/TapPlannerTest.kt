package fgobot.script

import fgobot.vision.Card
import fgobot.vision.CardSnapshot
import fgobot.vision.CardType
import fgobot.vision.Rois
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TapPlannerTest {

    private fun center(r: fgobot.vision.Roi) = TapPoint(r.x + r.w / 2, r.y + r.h / 2)

    private fun snapshot(vararg types: CardType) = CardSnapshot(
        commandCards = types.mapIndexed { i, t ->
            Card(slot = i + 1, type = t, owner = Card.OWNER_UNKNOWN, isNoble = false, confidence = 0.9f)
        },
        nobleCards = listOf(
            Card(slot = 2, type = CardType.BUSTER, owner = 2, isNoble = true, confidence = 0.9f),
            Card(slot = 3, type = CardType.ARTS, owner = 3, isNoble = true, confidence = 0.9f),
        ),
    )

    @Test
    fun `技能点在对应图标中心`() {
        val p = TapPlanner.plan(QueueStep.TapSkill(2, 3, false), null, emptySet())
        assertEquals(center(Rois.servantSkill(2, 3)), p)
    }

    @Test
    fun `御主展开点在御主技能按钮`() {
        val p = TapPlanner.plan(QueueStep.TapMasterExpand(), null, emptySet())
        assertEquals(center(Rois.MASTER_BUTTON), p)
    }

    @Test
    fun `御主技能点在展开后的图标中心`() {
        val p = TapPlanner.plan(QueueStep.TapMasterSkill(2, false), null, emptySet())
        assertEquals(center(Rois.masterSkill(2)), p)
    }

    @Test
    fun `目标点在对应目标框中心`() {
        val p = TapPlanner.plan(QueueStep.TapTarget(3), null, emptySet())
        assertEquals(center(Rois.targetBox(3)), p)
    }

    @Test
    fun `攻击点在攻击按钮中心`() {
        val p = TapPlanner.plan(QueueStep.TapAttack(), null, emptySet())
        assertEquals(center(Rois.ANCHOR_ATTACK), p)
    }

    @Test
    fun `回合边界不需要点击`() {
        assertNull(TapPlanner.plan(QueueStep.TurnBoundary(1), null, emptySet()))
    }

    @Test
    fun `宝具卡点在对应槽位`() {
        val p = TapPlanner.plan(
            QueueStep.TapCard(AxisAction.PickNoble(3), 1), snapshot(), emptySet(),
        )
        assertEquals(center(Rois.nobleCard(3)), p)
    }

    @Test
    fun `按卡位点直接命中该卡位`() {
        val snap = snapshot(CardType.BUSTER, CardType.ARTS, CardType.QUICK, CardType.BUSTER, CardType.ARTS)
        val p = TapPlanner.plan(QueueStep.TapCard(AxisAction.Pick(null, 4), 1), snap, emptySet())
        assertEquals(center(Rois.commandCard(4)), p)
    }

    // ---- R11 自查补充：brief 给的 8 条覆盖了 7 个分支，但下面几处仍是空洞 ----

    @Test
    fun `点卡之前没有快照会抛异常`() {
        // checkNotNull(snapshot) 这行如果被删掉，7 条分支测试里没有一条会变红
        // ——它们全部传 null 且走的是不需要快照的分支。单独测 TapCard 传 null。
        val e = assertThrows(IllegalStateException::class.java) {
            TapPlanner.plan(QueueStep.TapCard(AxisAction.PickNoble(1), 1), null, emptySet())
        }
        assertTrue(e.message!!.contains("NeedCards"))
    }

    @Test
    fun `按花色挑卡时委托 CardResolver 算出卡位`() {
        // Task 6 之前这里必须抛 IllegalArgumentException（见提交历史）；换成调用
        // CardResolver 后，按花色挑卡要能算出正确坐标——如果这一行被改回写死某个
        // slot，或者 picked 没有传给 CardResolver，这条测试要能发现。
        val snap = snapshot(CardType.QUICK, CardType.BUSTER, CardType.ARTS, CardType.BUSTER, CardType.ARTS)
        val p = TapPlanner.plan(
            QueueStep.TapCard(AxisAction.Pick(PickType.BUSTER, null), 1), snap, setOf(2),
        )
        assertEquals(center(Rois.commandCard(4)), p)
    }

    @Test
    fun `按花色挑卡找不到时异常从 CardResolver 透传`() {
        val snap = snapshot(CardType.BUSTER, CardType.BUSTER, CardType.BUSTER, CardType.BUSTER, CardType.BUSTER)
        val e = assertThrows(CardNotFoundException::class.java) {
            TapPlanner.plan(QueueStep.TapCard(AxisAction.Pick(PickType.ARTS, null), 1), snap, emptySet())
        }
        assertTrue(e.message!!.contains("ARTS"))
    }

    @Test
    fun `TapCard 携带非 Pick 或 PickNoble 的动作时抛异常`() {
        // when(pick) 的 else 分支是防御性代码——compileAxis 只会用 PickNoble/Pick
        // 构造 TapCard（见 QueueStep.kt），但 AxisAction 是 sealed interface 的
        // 五个实现之一都能塞进 TapCard.pick 的类型系统里，这里补一条测试防止
        // 这条防线本身悄悄被删掉或改成静默兜底。
        assertThrows(IllegalStateException::class.java) {
            TapPlanner.plan(QueueStep.TapCard(AxisAction.Attack, 1), snapshot(), emptySet())
        }
    }

    @Test
    fun `不同卡位号点在不同坐标`() {
        // `按卡位点直接命中该卡位` 只验证了 slot=4 这一个具体值，如果实现把 slot
        // 写死成常量（例如恒定返回 commandCard(4)），那条测试依然会通过。
        // 换一个不同的 slot 交叉验证坐标确实跟着 slot 变。
        val snap = snapshot(CardType.BUSTER, CardType.ARTS, CardType.QUICK, CardType.BUSTER, CardType.ARTS)
        val p = TapPlanner.plan(QueueStep.TapCard(AxisAction.Pick(null, 2), 1), snap, emptySet())
        assertEquals(center(Rois.commandCard(2)), p)
    }

    @Test
    fun `换人面板的卡点在对应卡面中心`() {
        assertEquals(center(Rois.orderCard(1)), TapPlanner.plan(QueueStep.TapOrderCard(1), null, emptySet()))
        assertEquals(center(Rois.orderCard(4)), TapPlanner.plan(QueueStep.TapOrderCard(4), null, emptySet()))
    }

    @Test
    fun `进行更替点在按钮中心`() {
        assertEquals(center(Rois.ORDER_CONFIRM_BUTTON), TapPlanner.plan(QueueStep.TapOrderConfirm(), null, emptySet()))
    }

    // ---- 子项目 E：取参考图与先看牌 ------------------------------------------

    @Test
    fun `头像与返回点在对应 ROI 中心`() {
        assertEquals(center(Rois.servantPortrait(1)), TapPlanner.plan(QueueStep.TapPortrait(1), null, emptySet()))
        assertEquals(center(Rois.servantPortrait(3)), TapPlanner.plan(QueueStep.TapPortrait(3), null, emptySet()))
        assertEquals(center(Rois.ANCHOR_BACK), TapPlanner.plan(QueueStep.TapBack(), null, emptySet()))
    }

    @Test
    fun `关闭从者状态窗点左侧空白，避开顶部通知和下方头像`() {
        val p = TapPlanner.plan(QueueStep.TapCloseDetail(), null, emptySet())!!
        assertTrue("关窗落点 $p", p.nx * 2376 in 220f..400f && p.ny * 1080 in 320f..450f)
    }

    /** 这两步在 `Engine.decide` 里单独摘出、不经 `tryTap`；走到这里返回 null，`tryTap` 会直接炸而不是静默跳过。 */
    @Test
    fun `取参考图与先看检查不需要点击`() {
        assertNull(TapPlanner.plan(QueueStep.CaptureReference(3), null, emptySet()))
        assertNull(TapPlanner.plan(QueueStep.PeekCheck(listOf(AxisAction.Pick(type = PickType.ANY))), null, emptySet()))
    }

    @Test
    fun `加速点击落在 SPEED_UP_TAP 中心`() {
        val p = TapPlanner.plan(QueueStep.TapSpeedUp(), null, emptySet())!!
        assertEquals(center(Rois.SPEED_UP_TAP), p)
        assertEquals(1188f, p.nx * 2376, 1f)
        assertEquals(300f, p.ny * 1080, 1f)
    }
}
