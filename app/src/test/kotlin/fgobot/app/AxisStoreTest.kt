package fgobot.app

import fgobot.script.Axis
import fgobot.script.AxisFormatException
import fgobot.script.AxisParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 轴的存取。用临时目录跑**真实文件 I/O**，不是内存假实现——
 * 这一层的 bug 几乎全在文件边界上（半写文件、指针指向已删的轴、损坏文件），
 * 内存假实现恰好一个都测不到。
 */
class AxisStoreTest {

    private lateinit var dir: File
    private lateinit var store: AxisStore

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("axis-store-test").toFile()
        store = AxisStore(dir)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun sample(name: String): Axis = newAxis(name)

    @Test
    fun `切轴列表沿用手动顺序跳过损坏轴且只查看不改变当前轴`() {
        val first = store.create(sample("A"))
        val damaged = store.create(sample("B"))
        val last = store.create(sample("C"))
        store.setCurrent(first)
        store.moveUp(last)
        store.moveUp(last)
        File(dir, "$damaged.json").writeText("{")
        val choices = store.choices()
        assertEquals(listOf(last, first), choices.entries.map { it.id })
        assertEquals(first, choices.current?.id)
        assertEquals(first, store.currentId())
        assertTrue(store.selectChoice(choices.entries.first()))
        assertEquals(last, store.currentId())
    }

    @Test
    fun `切轴按所点的轴选择而非旧下标，删除或损坏后不切换`() {
        val first = store.create(sample("A"))
        val second = store.create(sample("B"))
        val third = store.create(sample("C"))
        store.setCurrent(first)
        val rows = store.choices().entries
        store.moveUp(third)
        assertTrue(store.selectChoice(rows[2]))
        assertEquals(third, store.currentId())
        store.delete(second)
        assertTrue(!store.selectChoice(rows[1]))
        File(dir, "$first.json").writeText("invalid")
        assertTrue(!store.selectChoice(rows[0]))
        assertEquals(third, store.currentId())
    }

    @Test
    fun `空目录时列表为空且没有当前轴`() {
        assertEquals(emptyList<AxisStore.AxisEntry>(), store.list())
        assertNull(store.currentId())
    }

    @Test
    fun `create 之后能 load 回同一条轴`() {
        val axis = sample("甲")
        val id = store.create(axis)
        assertEquals(axis, store.load(id))
    }

    @Test
    fun `create 出来的 id 不重复`() {
        val a = store.create(sample("甲"))
        val b = store.create(sample("乙"))
        assertNotEquals(a, b)
        assertEquals(2, store.list().size)
    }

    @Test
    fun `列表按名字排序，且顺序与创建顺序无关`() {
        // 按创建顺序 丙→甲→乙 建，期望按名字排出 丙→乙→甲
        // （Kotlin 的 String 比较按码点：丙 U+4E19 < 乙 U+4E59 < 甲 U+7532）。
        // 直接写死期望列表，**不拿返回值跟它自己的排序结果比**——那是自我循环，
        // 实现里把排序整个删掉也照样绿。
        store.create(sample("丙"))
        store.create(sample("甲"))
        store.create(sample("乙"))
        assertEquals(listOf("丙", "乙", "甲"), store.list().map { it.name })
    }

    @Test
    fun `save 覆盖已有的轴`() {
        val id = store.create(sample("甲"))
        store.save(id, rename(store.load(id), "甲改"))
        assertEquals("甲改", store.load(id).name)
        assertEquals("不该多出一条", 1, store.list().size)
    }

    @Test
    fun `save 非法轴要抛，且不得破坏已经存好的那一份`() {
        val id = store.create(sample("甲"))
        val illegal = Axis(name = "空轴", servants = emptyList(), turns = emptyList())
        val e = runCatching { store.save(id, illegal) }.exceptionOrNull()
        assertTrue("应当抛 AxisFormatException，实际是 $e", e is AxisFormatException)
        assertEquals("原来那份必须原封不动", "甲", store.load(id).name)
    }

    @Test
    fun `delete 删掉那一条`() {
        val id = store.create(sample("甲"))
        store.delete(id)
        assertEquals(emptyList<AxisStore.AxisEntry>(), store.list())
    }

    @Test
    fun `设当前轴之后读得回来`() {
        val a = store.create(sample("甲"))
        store.create(sample("乙"))
        store.setCurrent(a)
        assertEquals(a, store.currentId())
    }

    @Test
    fun `删掉当前轴之后，当前轴回退到剩下的第一条`() {
        val a = store.create(sample("甲"))
        val b = store.create(sample("乙"))
        store.setCurrent(a)
        store.delete(a)
        assertEquals("当前轴不能指向已删的 id", b, store.currentId())
    }

    @Test
    fun `删光之后没有当前轴`() {
        val a = store.create(sample("甲"))
        store.setCurrent(a)
        store.delete(a)
        assertNull(store.currentId())
    }

    @Test
    fun `删掉当前轴之后，磁盘上的 current 文件也要跟着改，不只是读取时兜底`() {
        // 不能只断言 currentId() —— 它自己有兜底回退，会把 delete() 漏做修正这件事遮住。
        // 这里直接读文件，钉住 delete() 那一半。
        val a = store.create(sample("甲"))
        val b = store.create(sample("乙"))
        store.setCurrent(a)
        store.delete(a)
        assertEquals(b, File(dir, "current").readText().trim())
    }

    @Test
    fun `损坏的文件出现在列表里并标记为损坏，不是静默消失`() {
        // 静默跳过会让「我的轴不见了」无从查起。
        store.create(sample("甲"))
        File(dir, "axis-99.json").writeText("{ 这不是合法 JSON")
        val list = store.list()
        assertEquals(2, list.size)
        val broken = list.single { it.broken }
        assertEquals("axis-99", broken.id)
        assertTrue("损坏条目要能被看见：${broken.name}", broken.name.isNotEmpty())
        assertEquals("损坏的要排在后面", list.last(), broken)
    }

    @Test
    fun `损坏的一律排在最后，靠的是 broken 这个排序键而不是名字碰巧`() {
        // 正常轴取一个码点大于「（损坏：…」首字符（U+FF08）的名字，
        // 这样若排序键里去掉 broken，损坏项会排到它前面，测试才真的会红。
        store.create(sample("～排在很后面的轴"))
        File(dir, "axis-99.json").writeText("坏文件")
        val list = store.list()
        assertTrue("损坏的必须排最后：${list.map { it.name }}", list.last().broken)
    }

    @Test
    fun `损坏的文件不影响别的轴，也不当当前轴`() {
        val ok = store.create(sample("甲"))
        File(dir, "axis-99.json").writeText("坏文件")
        store.setCurrent(ok)
        assertEquals(ok, store.currentId())
        assertEquals("甲", store.load(ok).name)
    }

    @Test
    fun `duplicate 产生新 id，内容相同但名字不同`() {
        val src = store.create(sample("甲"))
        val copy = store.duplicate(src, "甲 副本")
        assertNotEquals(src, copy)
        assertEquals("甲 副本", store.load(copy).name)
        assertEquals("除名字外应当一致", store.load(src).turns, store.load(copy).turns)
    }

    @Test
    fun `seedIfEmpty 在空目录时种下并设为当前`() {
        val json = AxisParser.serialize(sample("种子轴"))
        store.seedIfEmpty(json)
        assertEquals(1, store.list().size)
        assertEquals("种子轴", store.load(checkNotNull(store.currentId())).name)
    }

    @Test
    fun `seedIfEmpty 在非空时什么都不做`() {
        store.create(sample("已有"))
        store.seedIfEmpty(AxisParser.serialize(sample("种子轴")))
        assertEquals("不该重复种", 1, store.list().size)
        assertEquals("已有", store.list().single().name)
    }

    @Test
    fun `axisStoreIn 落在 filesDir 的 axes 子目录下`() {
        val filesDir = Files.createTempDirectory("axis-store-in-test").toFile()
        try {
            val s = axisStoreIn(filesDir)
            val id = s.create(sample("甲"))
            val expectedFile = File(File(filesDir, "axes"), "$id.json")
            assertTrue("应当把文件落在 <filesDir>/axes 下：$expectedFile", expectedFile.isFile)
        } finally {
            filesDir.deleteRecursively()
        }
    }

    // ---- 手动排序 ----
    //
    // order 文件是**提示不是真相**：list() 对它的缺失、多余、残缺一律容错，
    // 最坏只是退回按名字排。下面这组测试就是在钉这条——order 永远不能
    // 成为「轴不见了」的原因。
    //
    // 这组一律用 A/B/C 当名字，不用甲乙丙：Kotlin 按**码点**比字符串，
    // 丙(U+4E19) < 乙(U+4E59) < 甲(U+7532)，与「甲乙丙」的语义顺序相反，
    // 写期望时极易搞反（本轮就搞反过一次，六条测试一起红）。A<B<C 没有这个歧义。

    /**
     * 写 order 文件。用 vararg 而不是在测试里手拼带换行的字符串：
     * 少一处转义就少一处出错。用平台换行符也顺带盖住 CRLF——本工程跑在 Windows 上，
     * 而生产代码写的是 LF，两边都得读得动。
     */
    private fun writeOrder(vararg ids: String) {
        File(dir, "order").writeText(ids.joinToString(System.lineSeparator()))
    }

    @Test
    fun `没有 order 文件时退回按名字排序`() {
        store.create(sample("C"))
        store.create(sample("A"))
        store.create(sample("B"))
        assertEquals(listOf("A", "B", "C"), store.list().map { it.name })
    }

    @Test
    fun `order 文件决定顺序，压过名字排序`() {
        val a = store.create(sample("A"))
        val b = store.create(sample("B"))
        val c = store.create(sample("C"))
        writeOrder(c, a, b)
        assertEquals(listOf("C", "A", "B"), store.list().map { it.name })
    }

    @Test
    fun `不在 order 里的轴排在已登记项之后，内部仍按名字排`() {
        store.create(sample("A"))
        store.create(sample("B"))
        val c = store.create(sample("C"))
        // 只登记 C；A/B 是「新来的」。若未登记项没被排到后面，结果会是按名字的 [A,B,C]。
        writeOrder(c)
        assertEquals(listOf("C", "A", "B"), store.list().map { it.name })
    }

    @Test
    fun `order 里有已删的 id 时被忽略，不影响其余顺序`() {
        val a = store.create(sample("A"))
        val b = store.create(sample("B"))
        writeOrder("axis-999", b, "axis-888", a)
        assertEquals(listOf("B", "A"), store.list().map { it.name })
    }

    @Test
    fun `损坏项无论 order 怎么写都排最后`() {
        val a = store.create(sample("A"))
        File(dir, "axis-99.json").writeText("坏掉的内容")
        writeOrder("axis-99", a)            // 存心把损坏项排在最前
        val list = store.list()
        assertEquals("A", list.first().name)
        assertTrue("损坏项必须排在最后", list.last().broken)
    }

    @Test
    fun `moveUp 把一条往上挪一格`() {
        store.create(sample("A"))
        val b = store.create(sample("B"))
        store.create(sample("C"))
        store.moveUp(b)
        assertEquals(listOf("B", "A", "C"), store.list().map { it.name })
    }

    @Test
    fun `moveDown 把一条往下挪一格`() {
        val a = store.create(sample("A"))
        store.create(sample("B"))
        store.create(sample("C"))
        store.moveDown(a)
        assertEquals(listOf("B", "A", "C"), store.list().map { it.name })
    }

    @Test
    fun `第一条再上移不动，最后一条再下移不动`() {
        val a = store.create(sample("A"))
        store.create(sample("B"))
        val c = store.create(sample("C"))
        val before = store.list().map { it.name }
        assertEquals(listOf("A", "B", "C"), before)   // 钉住前提，免得下面两条测了个寂寞
        store.moveUp(a)
        assertEquals("第一条上移应当无变化", before, store.list().map { it.name })
        store.moveDown(c)
        assertEquals("最后一条下移应当无变化", before, store.list().map { it.name })
    }

    @Test
    fun `move 之后 order 文件被重写，且已删轴的残留被清掉`() {
        val a = store.create(sample("A"))
        val b = store.create(sample("B"))
        writeOrder("axis-777", a, b)
        store.moveUp(b)
        val written = File(dir, "order").readLines().filter { it.isNotBlank() }
        assertEquals(listOf(b, a), written)
        assertTrue("已删轴的残留不该留在 order 里", "axis-777" !in written)
    }

    @Test
    fun `move 一个不存在的 id 不改变任何东西`() {
        store.create(sample("A"))
        store.create(sample("B"))
        val before = store.list().map { it.name }
        store.moveUp("axis-404")
        store.moveDown("axis-404")
        assertEquals(before, store.list().map { it.name })
    }

    @Test
    fun `损坏项不参与排序位置的计算`() {
        // 顺序只在「正常项」这个子序列里定义：损坏项夹在中间时，
        // moveUp 不该把正常项挪到损坏项占的那一格上去。
        val a = store.create(sample("A"))
        val b = store.create(sample("B"))
        File(dir, "axis-99.json").writeText("坏")
        store.moveUp(b)
        assertEquals(listOf("B", "A"), store.list().filter { !it.broken }.map { it.name })
        assertEquals(listOf(b, a), File(dir, "order").readLines().filter { it.isNotBlank() })
    }

    // ---- 导出 / 导入 ----

    @Test
    fun `导出再导入，轴原样回到库里，且追加在原有的后面`() {
        store.create(sample("甲"))
        store.create(sample("乙"))
        // 不写死名字的先后：未登记的轴按名字排，而「甲」U+7532 排在「乙」U+4E59 之后，
        // 写死就成了在测字符编码。要测的是「原有的在前、导入的按备份里的顺序跟在后面」。
        val before = store.list().map { it.name }
        val text = store.exportAll(exportedAt = "2026-08-30T22:10:00")

        assertEquals(2, store.importAll(text))

        assertEquals(before + before, store.list().map { it.name })
    }

    /**
     * 备份的意义是「另一台设备上什么都没有也能还原」，所以空库导入必须能建起完整的库。
     */
    @Test
    fun `空库导入备份能还原全部轴，含顺序`() {
        val other = AxisStore(Files.createTempDirectory("other").toFile())
        other.create(sample("甲"))
        val b = other.create(sample("乙"))
        other.moveUp(b)                       // 排一个与名字序不同的顺序，才测得出「顺序被还原」
        val expected = other.list().map { it.name }

        assertEquals(2, store.importAll(other.exportAll(exportedAt = "x")))

        assertEquals(expected, store.list().map { it.name })
    }

    @Test
    fun `导入非法文本时一条轴都不会新建`() {
        store.create(sample("甲"))
        val before = store.list()

        try {
            store.importAll("这不是备份")
            org.junit.Assert.fail("非法文本应当被拒绝")
        } catch (e: AxisFormatException) {
            assertTrue("报错要说得出原因：${e.message}", e.message!!.isNotEmpty())
        }

        assertEquals(before, store.list())
    }

    @Test
    fun `信封里有一条轴非法时，合法的那些也不会被建出来`() {
        val bad = """{"format":"fgobot-axes","version":1,"exportedAt":"x","axes":[""" +
            AxisParser.serialize(sample("甲")) + "," +
            """{"name":"乙","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],"turns":[{"actions":[]}]}]}"""
        try {
            store.importAll(bad)
            org.junit.Assert.fail("含非法轴的备份应当被整份拒绝")
        } catch (e: AxisFormatException) {
            assertTrue("报错要点名第几条：${e.message}", e.message!!.contains("第 2 条"))
        }
        assertEquals(emptyList<AxisStore.AxisEntry>(), store.list())
    }

    /** 导入是「加进来」，不是「切过去」——当前轴该是谁还是谁。 */
    @Test
    fun `导入不改当前轴指针`() {
        val a = store.create(sample("甲"))
        store.setCurrent(a)
        store.importAll(store.exportAll(exportedAt = "x"))
        assertEquals(a, store.currentId())
    }

    @Test
    fun `导出跳过损坏的轴，不因它失败`() {
        store.create(sample("甲"))
        File(dir, "axis-99.json").writeText("{ 这不是合法 JSON")

        val axes = fgobot.script.AxisBundle.parse(store.exportAll(exportedAt = "x"))

        assertEquals(listOf("甲"), axes.map { it.name })
    }

    /** 导出的顺序必须是列表上看到的顺序，否则还原回来的库顺序是乱的。 */
    @Test
    fun `导出按列表的显示顺序`() {
        val a = store.create(sample("甲"))
        val b = store.create(sample("乙"))
        store.moveUp(b)

        val axes = fgobot.script.AxisBundle.parse(store.exportAll(exportedAt = "x"))

        assertEquals(listOf("乙", "甲"), axes.map { it.name })
        assertEquals(listOf(b, a), store.list().map { it.id })
    }
}
