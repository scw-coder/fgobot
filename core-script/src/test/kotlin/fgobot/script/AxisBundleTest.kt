package fgobot.script

import fgobot.vision.EssenceSlot
import fgobot.vision.ServantClass
import fgobot.vision.SupportEssenceReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AxisBundleTest {

    private fun sample(name: String): Axis = Axis(
        name = name,
        servants = (1..3).map { ServantRef(it, "从者$it") },
        turns = listOf(
            TurnSpec(
                listOf(AxisAction.Attack) + List(3) { AxisAction.Pick(type = PickType.ANY) }
            )
        ),
    )

    @Test
    fun `往返一致且保序`() {
        val axes = listOf(sample("甲"), sample("乙"), sample("丙"))
        val text = AxisBundle.serialize(axes, exportedAt = "2026-08-30T22:10:00")
        assertEquals(axes, AxisBundle.parse(text))
    }

    @Test
    fun `旧轴与后排助战轴可一起备份且保留所有筛选条件`() {
        val pixels = SupportEssenceReader.WIDTH * SupportEssenceReader.HEIGHT
        // 每个 Base64 四字符组恰好编码一个 RGB 像素。
        val support = ServantRef(
            pos = 5, label = "太公望", cls = ServantClass.RIDER, rarity = 5, support = true,
            minLevel = 120, minNp = 5, grand = true,
            essences = mapOf(
                EssenceSlot.MAIN to setOf("/wAA".repeat(pixels), "AP8A".repeat(pixels)),
                EssenceSlot.BOND to setOf("AAD/".repeat(pixels)),
            ),
        )
        val axes = listOf(sample("甲"), sample("乙").copy(benchSupport = support))
        assertEquals(axes, AxisBundle.parse(AxisBundle.serialize(axes, exportedAt = "test")))
        assertEquals(listOf(axes.last()), AxisBundle.parse(AxisParser.serialize(axes.last())))
    }

    /** 导出的时间戳要能被人一眼看到——文件被翻出来时，第一个问题就是「这是哪天的」。 */
    @Test
    fun `导出时间写进文件`() {
        val text = AxisBundle.serialize(listOf(sample("甲")), exportedAt = "2026-08-30T22:10:00")
        assertTrue("信封里应当含导出时间，实际：$text", text.contains("2026-08-30T22:10:00"))
    }

    @Test
    fun `空库导出再导入得到空列表`() {
        val text = AxisBundle.serialize(emptyList(), exportedAt = "2026-08-30T22:10:00")
        assertEquals(emptyList<Axis>(), AxisBundle.parse(text))
    }

    /**
     * 裸的 `axis-N.json`（也就是 App 私有目录里那一份的原样）必须能直接导入。
     *
     * 理由不是「兼容旧格式」——本 App 从未导出过别的格式；是因为 adb push 进去的、
     * 从设备里 pull 出来的、别人发来的单条轴，形态就是这个。
     */
    @Test
    fun `裸的单条轴 JSON 也能导入`() {
        val axis = sample("甲")
        assertEquals(listOf(axis), AxisBundle.parse(AxisParser.serialize(axis)))
    }

    private fun assertRejected(text: String, expectSubstring: String) {
        try {
            AxisBundle.parse(text)
            fail("这份文件应当被拒绝：期待报错含「$expectSubstring」")
        } catch (e: AxisFormatException) {
            assertTrue("报错应含「$expectSubstring」，实际：${e.message}", e.message!!.contains(expectSubstring))
        }
    }

    @Test
    fun `不是 JSON 的文件被拒绝`() {
        assertRejected("这不是 JSON", "不是")
    }

    /** 别的 App 的 JSON 不该被当成轴库吃进来。 */
    @Test
    fun `format 不对的信封被拒绝`() {
        assertRejected(
            """{"format":"someone-else","version":1,"exportedAt":"x","axes":[]}""",
            "format",
        )
    }

    /** 未来版本的备份不该被当前版本静默曲解。 */
    @Test
    fun `version 不认识的信封被拒绝`() {
        assertRejected(
            """{"format":"fgobot-axes","version":99,"exportedAt":"x","axes":[]}""",
            "version",
        )
    }

    @Test
    fun `非法的轴被拒绝且报错点名第几条`() {
        val ok = AxisParser.serialize(sample("甲"))
        // 第 2 条：回合里没有 attack
        val bad = """{"name":"乙","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],"turns":[{"actions":[]}]}"""
        assertRejected(
            """{"format":"fgobot-axes","version":1,"exportedAt":"x","axes":[$ok,$bad]}""",
            "第 2 条",
        )
    }
}
