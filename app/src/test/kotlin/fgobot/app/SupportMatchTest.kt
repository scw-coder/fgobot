package fgobot.app

import fgobot.script.ServantRef
import fgobot.vision.ServantClass
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 决定 11 的「目标集合」与「认列表里的一条」。全部对**真实的** `servants.tsv` /
 * `display-names.tsv` 断言——这些规则的意义就在于名录里实际有哪些同名从者。
 */
class SupportMatchTest {

    private val servantsTsv = File("src/main/assets/servants.tsv").readText()
    private val all = parseServantIndex(servantsTsv)
    private val byId = all.associateBy { it.id }
    private val index = DisplayNameIndex(
        servantsTsv = servantsTsv,
        displayNamesTsv = File("src/main/assets/display-names.tsv").readText(),
    )

    @Test
    fun `首发无人借用时仍按后排助战筛选冠位等级和宝具`() {
        val axis = setBenchSupport(newAxis("后排换入"), 4, byId.getValue(453), all)
        val strict = setSupportGrand(setSupportMinimum(axis, 4, 120, 5), 4, true)
        assertTrue(strict.servants.none { it.support })
        val t = resolveSupportTarget(checkNotNull(strict.supportRef), all) as SupportTarget.Ok
        val hit = EntryReading(index.candidatesOf("河上彦斋"), ServantClass.ASSASSIN, 5,
            npc = false, level = 120, np = 5, grand = true)
        assertTrue(isSupportHit(hit, t, byId))
        assertFalse(isSupportHit(hit.copy(grand = false), t, byId))
        assertFalse(isSupportHit(hit.copy(level = 119), t, byId))
        assertFalse(isSupportHit(hit.copy(np = 4), t, byId))
        assertFalse(isSupportHit(hit.copy(candidates = emptySet()), t, byId))
    }

    @Test
    fun `雨之魔女缺字实拍命中水摩根且保留助战要求`() {
        val t = resolveSupportTarget(
            ServantRef(2, "雨之魔女梣", ServantClass.CASTER, support = true, minLevel = 120, minNp = 5, grand = true),
            all,
        ) as SupportTarget.Ok
        val r = EntryReading(index.candidatesOf("雨之魔女"), ServantClass.CASTER, 5,
            npc = false, level = 120, np = 5, grand = true)
        assertEquals(setOf(385), r.candidates)
        assertTrue(isSupportHit(r, t, byId))
        assertFalse(isSupportHit(r.copy(level = 119), t, byId))
        assertFalse(isSupportHit(r.copy(np = 4), t, byId))
        assertFalse(isSupportHit(r.copy(grand = false), t, byId))
        assertFalse(isSupportHit(r.copy(cls = ServantClass.BERSERKER), t, byId))
        // 未知的缺字结果仍拒识，没有引入通用前缀匹配。
        assertTrue(index.candidatesOf("雨之魔").isEmpty())
        assertTrue(index.candidatesOf("雨之魔女其他").isEmpty())
    }

    private fun target(label: String, cls: ServantClass? = null, rarity: Int? = null): Set<Int> {
        val t = resolveSupportTarget(ServantRef(1, label, cls, rarity, support = true), all)
        check(t is SupportTarget.Ok) { "目标解析不该被拒：$t" }
        return t.ids
    }

    private fun reading(
        candidates: Set<Int>,
        cls: ServantClass? = null,
        rarity: Int? = null,
        npc: Boolean = false,
    ) = EntryReading(candidates, cls, rarity, npc)

    @Test
    fun `名字唯一且职介未知也命中`() {
        val t = target("太公望")
        assertEquals(setOf(331), t)
        assertTrue(isSupportHit(reading(index.candidatesOf("太公望")), t, byId))
    }

    @Test
    fun `同名多职介且职介未知不命中`() {
        // 斯卡哈·斯卡蒂 术 215 / 裁 357。读不出职介就不知道是哪一位——宁可找不到，不点错。
        val t = target("斯卡哈·斯卡蒂", ServantClass.CASTER)
        assertEquals(setOf(215), t)
        val candidates = index.candidatesOf("斯卡哈·斯卡蒂")
        assertEquals(setOf(215, 357), candidates)
        assertFalse(isSupportHit(reading(candidates), t, byId))
    }

    @Test
    fun `同名多职介认出职介后命中`() {
        val t = target("斯卡哈·斯卡蒂", ServantClass.CASTER)
        val candidates = index.candidatesOf("斯卡哈·斯卡蒂")
        assertTrue(isSupportHit(reading(candidates, ServantClass.CASTER), t, byId))
        assertFalse(isSupportHit(reading(candidates, ServantClass.RULER), t, byId))
    }

    @Test
    fun `梅柳齐娜按职介分人`() {
        // 显示名「梅柳齐娜」既是 Ruler 版 390 的正式名，又是枪阶的妖精骑士兰斯洛特 312 的显示名
        val candidates = index.candidatesOf("梅柳齐娜")
        assertEquals(setOf(390, 312), candidates)
        val lancelot = target("妖精骑士兰斯洛特", ServantClass.LANCER)
        val melusine = target("梅柳齐娜", ServantClass.RULER)
        assertEquals(setOf(312), lancelot)
        assertEquals(setOf(390), melusine)

        assertTrue(isSupportHit(reading(candidates, ServantClass.LANCER), lancelot, byId))
        assertFalse(isSupportHit(reading(candidates, ServantClass.LANCER), melusine, byId))
        assertTrue(isSupportHit(reading(candidates, ServantClass.RULER), melusine, byId))
        assertFalse(isSupportHit(reading(candidates, ServantClass.RULER), lancelot, byId))
        // 职介没认出：两个目标都不命中
        assertFalse(isSupportHit(reading(candidates), lancelot, byId))
        assertFalse(isSupportHit(reading(candidates), melusine, byId))
    }

    /**
     * 裁定 R52：「巴御前」是 290（剑）的正式名，也是 184 Archer Inferno（弓）在游戏里的名字。目标是 290 时，
     * 列表上读到「巴御前」而职介没认出——那一条可能是 184，不算命中；认出剑才命中，认出弓不命中。
     * （候选只取最高一层时只给 {290}，职介没认出也「全部落在目标里」→ 点错人。）
     */
    @Test
    fun `巴御前要认出职介才命中`() {
        val t = target("巴御前")
        assertEquals(setOf(290), t)
        val candidates = index.candidatesOf("巴御前")
        assertFalse("职介没认出：可能是 184，不点", isSupportHit(reading(candidates), t, byId))
        assertEquals(setOf(290, 184), candidates)
        assertTrue(isSupportHit(reading(candidates, ServantClass.SABER), t, byId))
        assertFalse(isSupportHit(reading(candidates, ServantClass.ARCHER), t, byId))
    }

    @Test
    fun `伊丽莎白靠星级分开`() {
        // 18 是 4★ 枪、457 是 5★ 枪
        val t = target("伊丽莎白·巴托里", ServantClass.LANCER, 5)
        assertEquals(setOf(457), t)
        val candidates = index.candidatesOf("伊丽莎白·巴托里")
        assertEquals(setOf(18, 457), candidates)
        assertFalse(isSupportHit(reading(candidates, ServantClass.LANCER, null), t, byId))
        assertTrue(isSupportHit(reading(candidates, ServantClass.LANCER, 5), t, byId))
        assertFalse(isSupportHit(reading(candidates, ServantClass.LANCER, 4), t, byId))
    }

    @Test
    fun `岸波白野两位都算`() {
        assertEquals(setOf(424, 425), target("岸波白野"))
        val t = target("岸波白野", ServantClass.MOON_CANCER)
        assertEquals(setOf(424, 425), t)
        assertTrue(isSupportHit(reading(index.candidatesOf("岸波白野")), t, byId))
        assertTrue(isSupportHit(reading(setOf(424), ServantClass.MOON_CANCER, 4), t, byId))
        assertTrue(isSupportHit(reading(setOf(425)), t, byId))
    }

    @Test
    fun `客将不算命中`() {
        val t = target("太公望")
        assertTrue(isSupportHit(reading(setOf(331), ServantClass.RIDER, 5), t, byId))
        assertFalse(isSupportHit(reading(setOf(331), ServantClass.RIDER, 5, npc = true), t, byId))
    }

    @Test
    fun `空候选不命中`() {
        val t = target("太公望")
        assertFalse(isSupportHit(reading(emptySet()), t, byId))
        assertFalse(isSupportHit(reading(index.candidatesOf("不存在的名字")), t, byId))
        // 过滤后为空也不命中：读到的职介与候选都对不上
        assertFalse(isSupportHit(reading(setOf(331), ServantClass.SABER), t, byId))
    }

    @Test
    fun `缺职介与缺星级开跑前拒绝`() {
        fun resolve(label: String, cls: ServantClass? = null, rarity: Int? = null) =
            resolveSupportTarget(ServantRef(2, label, cls, rarity, support = true), all)

        assertEquals(SupportTarget.Refused("助战「不存在的名字」不在名录里"), resolve("不存在的名字"))
        assertEquals(SupportTarget.Refused("请在编辑器给「斯卡哈·斯卡蒂」选职介"), resolve("斯卡哈·斯卡蒂"))
        assertEquals(
            SupportTarget.Refused("请在编辑器给「伊丽莎白·巴托里」选星级"),
            resolve("伊丽莎白·巴托里", ServantClass.LANCER),
        )
        // 同名同职介但星级只有一种：不要求星级
        assertEquals(SupportTarget.Ok(setOf(215), "斯卡哈·斯卡蒂（术）"), resolve("斯卡哈·斯卡蒂", ServantClass.CASTER))
        assertEquals(
            SupportTarget.Ok(setOf(457), "伊丽莎白·巴托里（枪·5★）"),
            resolve("伊丽莎白·巴托里", ServantClass.LANCER, 5),
        )
        assertEquals(SupportTarget.Ok(setOf(424, 425), "岸波白野（月癌）"), resolve("岸波白野"))
    }

    @Test
    fun `填了名录里没有的职介或星级也拒绝`() {
        // 目标集合会是空的，开跑只会一路滑到底；在开跑前就说清楚该改哪一项
        assertEquals(
            SupportTarget.Refused("请在编辑器给「太公望」选职介"),
            resolveSupportTarget(ServantRef(1, "太公望", ServantClass.SABER, support = true), all),
        )
        assertEquals(
            SupportTarget.Refused("请在编辑器给「伊丽莎白·巴托里」选星级"),
            resolveSupportTarget(ServantRef(1, "伊丽莎白·巴托里", ServantClass.LANCER, 3, support = true), all),
        )
    }

    @Test
    fun `选项文案`() {
        assertEquals("阿尔托莉雅·卡斯特（术）", choiceLabel(byId.getValue(284), all))
        assertEquals("阿尔托莉雅·卡斯特（狂）", choiceLabel(byId.getValue(386), all))
        assertEquals("伊丽莎白·巴托里（枪·5★）", choiceLabel(byId.getValue(457), all))
        assertEquals("伊丽莎白·巴托里（枪·4★）", choiceLabel(byId.getValue(18), all))
        assertEquals("岸波白野（月癌）", choiceLabel(byId.getValue(424), all))
        assertEquals("太公望（骑）", choiceLabel(byId.getValue(331), all))
    }

    /**
     * spec §九：145 张去重裁图的 RapidOCR 文本（Task 0 探针的 Python 输出）经名录与本文件的过滤规则，
     * **认对 ≥ 133、认错 0**。这里只量识别，不量客将规则，故 `npc` 一律 false。
     *
     * 真值职介：正式名在名录里只有一种职介的取名录职介；四张由所在职阶栏定（`crops_unique.tsv`）：
     * u033 弓、u085/u087 枪、u134 剑；其余同名多职介的给 null（不过滤）。
     */

    // ---- 决定 12：最低从者等级 / 宝具等级 ----

    private fun eliWith(minLevel: Int? = null, minNp: Int? = null, grand: Boolean = false): SupportTarget.Ok {
        val t = resolveSupportTarget(
            ServantRef(1, "伊丽莎白·巴托里", ServantClass.LANCER, 5, support = true, minLevel = minLevel, minNp = minNp, grand = grand),
            all,
        )
        check(t is SupportTarget.Ok) { "目标解析不该被拒：$t" }
        return t
    }

    /** 名字 + 职介 + 星级都认出的伊丽莎白（按决定 11 已命中），等级 / 宝具按参数。 */
    private fun eliReading(level: Int?, np: Int?) =
        EntryReading(setOf(18, 457), ServantClass.LANCER, 5, npc = false, level = level, np = np)

    @Test
    fun `未设下限时等级未知照样命中`() {
        val t = eliWith()
        assertEquals(null to null, t.minLevel to t.minNp)
        assertTrue(isSupportHit(eliReading(level = null, np = null), t, byId))
        assertTrue("没设下限时读到多少都不管", isSupportHit(eliReading(level = 1, np = 1), t, byId))
        // 决定 11 那几条照旧：客将、星级不对仍不命中
        assertFalse(isSupportHit(eliReading(null, null).copy(npc = true), t, byId))
        assertFalse(isSupportHit(eliReading(null, null).copy(rarity = 4), t, byId))
    }

    @Test
    fun `设了等级下限而等级未知不命中`() {
        assertFalse(isSupportHit(eliReading(level = null, np = 5), eliWith(minLevel = 90), byId))
        assertFalse(isSupportHit(eliReading(level = 120, np = null), eliWith(minNp = 2), byId))
        // 只设了宝具：等级未知不影响
        assertTrue(isSupportHit(eliReading(level = null, np = 2), eliWith(minNp = 2), byId))
    }

    @Test
    fun `等级低于下限不命中`() {
        val t = eliWith(minLevel = 100)
        assertFalse(isSupportHit(eliReading(level = 90, np = 5), t, byId))
        assertFalse(isSupportHit(eliReading(level = 99, np = 5), t, byId))
        assertFalse("宝具低于下限同样不命中", isSupportHit(eliReading(level = 120, np = 1), eliWith(minNp = 2), byId))
    }

    @Test
    fun `等级与宝具都够才命中`() {
        val t = eliWith(minLevel = 100, minNp = 2)
        assertTrue("正好等于下限", isSupportHit(eliReading(level = 100, np = 2), t, byId))
        assertTrue(isSupportHit(eliReading(level = 120, np = 5), t, byId))
        assertFalse(isSupportHit(eliReading(level = 100, np = 1), t, byId))
        assertFalse(isSupportHit(eliReading(level = 90, np = 5), t, byId))
        // 等级宝具都够，但按决定 11 不是这位（4★ 伊丽莎白）——照样不命中
        assertFalse(isSupportHit(eliReading(level = 100, np = 2).copy(rarity = 4), t, byId))
    }

    @Test
    fun `目标显示带下限`() {
        assertEquals("伊丽莎白·巴托里（枪·5★·Lv≥100·宝具≥2）", eliWith(minLevel = 100, minNp = 2).display)
        assertEquals("伊丽莎白·巴托里（枪·5★·Lv≥90）", eliWith(minLevel = 90).display)
        assertEquals("伊丽莎白·巴托里（枪·5★·宝具≥3）", eliWith(minNp = 3).display)
        assertEquals("伊丽莎白·巴托里（枪·5★）", eliWith().display)
        val taigong = resolveSupportTarget(ServantRef(1, "太公望", support = true, minLevel = 100), all) as SupportTarget.Ok
        assertEquals("太公望（骑·Lv≥100）", taigong.display)
        assertEquals(100 to null, taigong.minLevel to taigong.minNp)
    }

    @Test
    fun `要求冠位时只认冠位条目`() {
        val t = eliWith(grand = true)
        assertTrue(t.grand)
        assertTrue(isSupportHit(eliReading(null, null).copy(grand = true), t, byId))
        assertFalse("普通条目不算", isSupportHit(eliReading(null, null), t, byId))
        // 冠位但按决定 11 不是这位（4★）——照样不命中
        assertFalse(isSupportHit(eliReading(null, null).copy(grand = true, rarity = 4), t, byId))
        // 冠位、等级都要满足
        assertFalse(isSupportHit(eliReading(level = 90, np = null).copy(grand = true), eliWith(minLevel = 100, grand = true), byId))
        // 不要求冠位：冠位、普通都认
        assertTrue(isSupportHit(eliReading(null, null).copy(grand = true), eliWith(), byId))
        assertTrue(isSupportHit(eliReading(null, null), eliWith(), byId))
    }

    @Test
    fun `不是冠位的条目不读等级宝具`() {
        val t = eliWith(minLevel = 100, minNp = 2, grand = true)
        assertFalse(readsLevel(eliReading(null, null), t, byId))
        assertFalse(readsNp(eliReading(null, null), t, byId))
        assertTrue(readsLevel(eliReading(null, null).copy(grand = true), t, byId))
        assertTrue(readsNp(eliReading(null, null).copy(grand = true), t, byId))
    }

    @Test
    fun `目标显示带冠位`() {
        assertEquals("伊丽莎白·巴托里（枪·5★·冠位）", eliWith(grand = true).display)
        assertEquals("伊丽莎白·巴托里（枪·5★·冠位·Lv≥100·宝具≥2）", eliWith(minLevel = 100, minNp = 2, grand = true).display)
    }

}
