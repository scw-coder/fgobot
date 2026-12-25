package fgobot.app

import fgobot.script.AxisBundle
import fgobot.script.AxisParser
import fgobot.script.ServantRef
import fgobot.vision.EssenceSlot
import fgobot.vision.EssenceSlot.*
import fgobot.vision.SupportEssenceReader
import fgobot.vision.SupportList
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SupportEssenceTest {
    private val catalog = File("src/main/assets/support-essences.tsv").useLines { parseEssenceCatalog(it) }
    private fun template(id: Int) = catalog.single { it.id == id }.template
    private fun candidates(actual: String) = catalog.filter { SupportEssenceReader.matches(it.template, actual) }.map { it.id }

    @Test
    fun `内置礼装可搜索模板有效且不与其他内置礼装混淆`() {
        assertEquals(catalog.size, catalog.map { it.id }.distinct().size)
        assertEquals(48, catalog.single { it.matches("黑杯") }.id)
        assertTrue(catalog.first { it.id == 34 }.matches("宝石翁"))
        assertTrue(catalog.first { it.id == 988 }.matches("qp"))
        for (item in catalog) {
            assertTrue(item.name, SupportEssenceReader.isValid(item.template))
            assertEquals(item.name, listOf(item.id), candidates(item.template))
        }
    }

    @Test
    fun `羁绊和牵绊都能搜到助战生效的点数加成礼装`() {
        fun ids(query: String) = catalog.filter { it.matches(query) }.map { it.id }.toSet()
        val bond = ids("羁绊")
        assertEquals(bond, ids("牵绊"))
        val expected = setOf(
            330, 910, 1080, 1121, 1149, 1410, 1565, 1605, 1726, 1949,
            2020, 2052, 2124, 2142, 2209, 2233, 2437, 2509,
        ) + (99..108) + (1514..1516) + (1973..1979) + (2438..2440) + (2512..2532)
        assertTrue("缺少羁绊加成礼装 ${expected - bond}", bond.containsAll(expected))
        // 仅作为牵绊奖励获得的礼装，以及注明助战无效的活动礼装。
        assertTrue(bond.intersect(setOf(197, 2116, 1147, 1397, 1841)).isEmpty())
    }

    @Test
    fun `三个栏位可单独清除并随轴备份恢复`() {
        val samples = mapOf(MAIN to setOf(template(48)), BOND to setOf(template(2116)), REWARD to setOf(template(910)))
        val old = setSupport(newAxis("测试"), 2, true)
        assertFalse(AxisParser.serialize(old).contains("essences"))
        val axis = setSupportEssences(old, 2, samples)
        assertEquals(axis, AxisParser.parse(AxisParser.serialize(axis)))
        assertEquals(listOf(old, axis), AxisBundle.parse(AxisBundle.serialize(listOf(old, axis), "test")))
        val changed = setSupportEssences(axis, 2, samples - MAIN)
        assertEquals(samples - MAIN, changed.servants.single { it.support }.essences)
        assertTrue(setSupport(axis, 1, true).servants.all { it.essences.isEmpty() })
        assertEquals(old, setSupportEssences(axis, 2, emptyMap()))
        assertThrows(IllegalArgumentException::class.java) { setSupportEssences(old, 1, samples) }
        assertThrows(IllegalArgumentException::class.java) { setSupportEssences(old, 2, mapOf(MAIN to setOf("invalid"))) }
    }

    @Test
    fun `单选兼容旧格式 同栏追加去重 多选随轴备份且可单独移除`() {
        val initial = setSupport(newAxis("多选"), 2, true)
        val single = mapOf(MAIN to setOf(template(48)), BOND to setOf(template(2116)))
        val old = setSupportEssences(initial, 2, single)
        val oldText = AxisParser.serialize(old)
        assertTrue(oldText.contains("\"MAIN\":\"${template(48)}\""))
        assertEquals(old, AxisParser.parse(oldText))
        val added = single.withAddedEssences(mapOf(MAIN to setOf(template(34), template(48))))
        assertEquals(setOf(template(48), template(34)), added[MAIN])
        assertEquals(single[BOND], added[BOND])
        val multi = setSupportEssences(old, 2, added)
        assertTrue(AxisParser.serialize(multi).contains("\"MAIN\":["))
        val axes = listOf(initial, old, multi)
        assertEquals(axes, AxisBundle.parse(AxisBundle.serialize(axes, "test")))
        assertEquals(old, setSupportEssences(multi, 2, single))
        assertEquals(single - MAIN, setSupportEssences(multi, 2, added - MAIN).servants[1].essences)
        assertThrows(IllegalArgumentException::class.java) {
            setSupportEssences(initial, 2, mapOf(MAIN to setOf(template(48), "invalid")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            setSupportEssences(initial, 2, mapOf(MAIN to emptySet()))
        }
    }

    @Test
    fun `未读出或仅部分命中不能选`() {
        val all = parseServantIndex(File("src/main/assets/servants.tsv").readText())
        val byId = all.associateBy { it.id }
        val ref = ServantRef(1, "太公望", support = true,
            essences = mapOf(MAIN to setOf(template(48), template(34)), REWARD to setOf(template(910))))
        val t = resolveSupportTarget(ref, all) as SupportTarget.Ok
        val reading = EntryReading(t.ids, null, null, false)
        assertFalse(isSupportHit(reading, t, byId))
        assertFalse(isSupportHit(reading.copy(matchedEssences = setOf(MAIN)), t, byId))
        assertFalse(isSupportHit(reading.copy(matchedEssences = setOf(MAIN, BOND)), t, byId))
        assertTrue(isSupportHit(reading.copy(matchedEssences = setOf(MAIN, REWARD)), t, byId))
    }
}
