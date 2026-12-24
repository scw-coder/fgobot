package fgobot.app

import fgobot.vision.ServantClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ServantIndexTest {

    /** Gradle 单测的工作目录是模块目录 app/。 */
    private val asset = File("src/main/assets/servants.tsv")

    private fun load(): List<ServantEntry> = parseServantIndex(asset.readText())

    @Test
    fun `解析真实资源文件，id 从 1 连续且条数只增不减`() {
        val all = load()
        assertTrue("条数只应增加，实际 ${all.size}（2026-08-29 抓取时是 481）", all.size >= 481)
        assertEquals("id 必须从 1 连续无缺口", (1..all.size).toList(), all.map { it.id })
        assertTrue("中文名不得为空", all.none { it.cn.isBlank() })
    }

    @Test
    fun `注释行与表头不进数据`() {
        // 文件前 7 行都是 # 开头的说明与列名，一条都不该被当成从者
        assertTrue("资源文件应当以 # 注释开头", asset.readText().startsWith("#"))
        assertTrue("不该有 id 为 0 或名字以 # 开头的记录", load().none { it.cn.startsWith("#") })
    }

    @Test
    fun `别名按竖线拆分且没有空串`() {
        val mash = load().first { it.id == 1 }
        assertEquals(listOf("盾娘", "学妹"), mash.alias)
        assertTrue("别名里不该混进空串", load().none { e -> e.alias.any { it.isBlank() } })
    }

    @Test
    fun `按中文名子串检索`() {
        val r = searchServants("高扬", load())
        assertEquals(listOf("光之高扬斯卡娅", "暗之高扬斯卡娅"), r.map { it.cn })
    }

    @Test
    fun `按别名检索得到正式名`() {
        assertEquals(listOf("光之高扬斯卡娅"), searchServants("杀狐", load()).map { it.cn })
        assertEquals(listOf("玛修·基列莱特"), searchServants("盾娘", load()).map { it.cn })
        // 「所长」在 U－奥那里是**完全匹配**，而 E－火/水/宏/星玛丽的别名里含
        // 「火所长」「水所长」等，是合理的子串命中——五条都该返回，完全匹配排第一。
        // 这一条同时把排序规则钉在了真实数据上，而不只是人工构造的样本上。
        val chief = searchServants("所长", load())
        assertEquals("完全匹配必须排第一", "U－奥尔加玛丽", chief.first().cn)
        assertEquals(
            listOf("U－奥尔加玛丽", "E－火玛丽", "E－水玛丽", "E－宏玛丽", "E－星玛丽"),
            chief.map { it.cn },
        )
    }

    @Test
    fun `英文名检索大小写不敏感`() {
        assertEquals(
            searchServants("Mash Kyrielight", load()).map { it.id },
            searchServants("mash kyrielight", load()).map { it.id },
        )
        assertTrue(searchServants("MASH KYRIELIGHT", load()).any { it.id == 1 })
    }

    @Test
    fun `完全匹配排在前缀之前，前缀排在子串之前`() {
        val list = listOf(
            ServantEntry(3, "阿尔托莉雅", "", "", "", emptyList(), "", ServantClass.SABER, 5),   // 前缀
            ServantEntry(2, "假名阿尔托", "", "", "", emptyList(), "", ServantClass.SABER, 5),   // 子串
            ServantEntry(1, "阿尔托", "", "", "", emptyList(), "", ServantClass.SABER, 5),       // 完全匹配
        )
        assertEquals(listOf(1, 3, 2), searchServants("阿尔托", list).map { it.id })
    }

    @Test
    fun `同一档次按 id 升序，结果顺序可预测`() {
        val list = listOf(
            ServantEntry(9, "测试甲", "", "", "", emptyList(), "", ServantClass.SABER, 5),
            ServantEntry(4, "测试乙", "", "", "", emptyList(), "", ServantClass.SABER, 5),
            ServantEntry(7, "测试丙", "", "", "", emptyList(), "", ServantClass.SABER, 5),
        )
        assertEquals(listOf(4, 7, 9), searchServants("测试", list).map { it.id })
    }

    @Test
    fun `空查询返回全部，供选择器直接铺列表`() {
        val n = load().size
        assertEquals(n, searchServants("", load()).size)
        assertEquals(n, searchServants("   ", load()).size)
    }

    @Test
    fun `查不到就是空，不做模糊兜底`() {
        // 兜底会让「名字打错了」这件事无声滑过去——与 CardResolver 不兜底同一条理由。
        assertEquals(emptyList<ServantEntry>(), searchServants("这个从者不存在", load()))
    }

    @Test
    fun `资源文件带着署名，许可要求不能只留在文档里`() {
        // CC BY-NC-SA 4.0 要求署名。这条测试守的是「署名不会在某次重新生成里被弄丢」。
        val head = asset.readText().lineSequence().take(6).joinToString("\n")
        assertTrue("要写明来源 Mooncell：$head", head.contains("Mooncell"))
        assertTrue("要写明许可证：$head", head.contains("CC BY-NC-SA 4.0"))
    }

    @Test
    fun `每一行都有职介与星级`() {
        val all = load()
        assertTrue("星级应在 0..5", all.all { it.rarity in 0..5 })
    }

    /** 同名不同职介的从者（认人时靠职介图标分开）。职介、星级取自 Atlas Academy。 */
    @Test
    fun `同名从者靠职介分开`() {
        val all = load()
        assertEquals(
            setOf(ServantClass.CASTER, ServantClass.BERSERKER),
            all.filter { it.cn == "阿尔托莉雅·卡斯特" }.map { it.cls }.toSet(),
        )
        assertEquals(
            setOf(ServantClass.CASTER, ServantClass.RULER),
            all.filter { it.cn == "斯卡哈·斯卡蒂" }.map { it.cls }.toSet(),
        )
    }

    /**
     * 名字与职介都相同、只能再靠星级（或干脆分不开）的组。
     *
     * 所罗门 id 83（Atlas `loreGrandCaster`，映射为 CASTER）与 id 152（caster）也同名同职介，
     * 但两条在 Atlas 里都是 `enemyCollectionDetail`——只作敌方出现，永远不会进助战列表，
     * 所以不影响认人；列在这里只是为了让「同名同职介的组」这件事被完整钉住。
     */
    @Test
    fun `同名同职介的只剩这几组且伊丽莎白与 BB 星级不同`() {
        val all = load()
        val groups = all.groupBy { it.cn to it.cls }.filterValues { it.size > 1 }
        assertEquals(
            setOf("伊丽莎白·巴托里", "BB", "岸波白野", "所罗门"),
            groups.keys.map { it.first }.toSet(),
        )
        assertEquals(setOf(4, 5), groups.getValue("伊丽莎白·巴托里" to ServantClass.LANCER).map { it.rarity }.toSet())
        assertEquals(setOf(4, 5), groups.getValue("BB" to ServantClass.MOON_CANCER).map { it.rarity }.toSet())
        assertEquals(setOf(4), groups.getValue("岸波白野" to ServantClass.MOON_CANCER).map { it.rarity }.toSet())
    }

    @Test
    fun `表头有 Atlas 署名`() {
        // 职介、星级来自 Atlas Academy，与 Mooncell 的署名同样不能在重新生成时丢掉。
        val head = asset.readText().lineSequence().take(7).joinToString("\n")
        assertTrue("要写明职介、星级来源 Atlas Academy：$head", head.contains("Atlas Academy"))
    }

    @Test
    fun `职介列不是枚举名就抛，并带出整行`() {
        // 与 id、星级列同一口径：error() 抛 IllegalStateException，消息里有原行，方便定位是哪条坏了。
        val line = listOf("1", "甲", "", "", "", "", "", "SABRE", "5").joinToString("\t")
        val e = assertThrows(IllegalStateException::class.java) { parseServantIndex(line) }
        assertTrue("消息应说明职介列坏了：${e.message}", e.message!!.startsWith("职介不是枚举名："))
        assertTrue("消息应带出整行：${e.message}", e.message!!.contains("SABRE"))
    }
}
