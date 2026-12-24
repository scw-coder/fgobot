package fgobot.app

import fgobot.vision.Frame
import fgobot.vision.NameTemplate
import fgobot.vision.TemplateIO
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NameTemplateStoreTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun frame(seed: Int) = Frame(4, 2, IntArray(8) { seed * 100 + it })

    private fun store() = NameTemplateStore(File(tmp.root, "name-templates"))

    @Test
    fun `空目录读出空列表`() {
        assertEquals(emptyList<NameTemplate>(), store().load())
    }

    @Test
    fun `存进去再读出来内容一致`() {
        val s = store()
        s.add("太公望", frame(1))
        val loaded = s.load()
        assertEquals(1, loaded.size)
        assertEquals("太公望", loaded[0].officialName)
        assertEquals(4, loaded[0].image.width)
        assertTrue(frame(1).pixels.contentEquals(loaded[0].image.pixels))
    }

    @Test
    fun `同一个角色可以有多条模板`() {
        val s = store()
        s.add("谜之代行者C.I.E.L", frame(1))
        s.add("谜之代行者C.I.E.L", frame(2))
        val loaded = s.load()
        assertEquals(2, loaded.size)
        assertEquals(setOf("谜之代行者C.I.E.L"), loaded.map { it.officialName }.toSet())
    }

    @Test
    fun `索引指向不存在的文件时跳过该条而不是崩溃`() {
        val s = store()
        s.add("太公望", frame(1))
        s.add("布狄卡", frame(2))
        File(tmp.root, "name-templates/tpl-2.tpl").delete()
        val loaded = s.load()
        assertEquals(1, loaded.size)
        assertEquals("太公望", loaded[0].officialName)
    }

    @Test
    fun `模板文件损坏时跳过该条而不是崩溃`() {
        val s = store()
        s.add("太公望", frame(1))
        File(tmp.root, "name-templates/tpl-1.tpl").writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(emptyList<NameTemplate>(), s.load())
    }

    @Test
    fun `文件名不重用，删掉再加不会覆盖既有条目`() {
        val s = store()
        s.add("太公望", frame(1))
        s.add("布狄卡", frame(2))
        s.add("萨奇", frame(3))
        val loaded = s.load()
        assertEquals(3, loaded.size)
        assertEquals(setOf("太公望", "布狄卡", "萨奇"), loaded.map { it.officialName }.toSet())
        // 光比对名字和条数堵不住"重用同一个文件名"这种坏——三条名字都在、
        // 数量也对，但若三次 add 全写到了同一个文件，内容会被后写的悄悄覆盖。
        // 这里按名字取回各自的图像内容，钉住"每条各自独立"而不是"凑巧对得上"。
        val byName = loaded.associateBy { it.officialName }
        assertTrue(frame(1).pixels.contentEquals(byName.getValue("太公望").image.pixels))
        assertTrue(frame(2).pixels.contentEquals(byName.getValue("布狄卡").image.pixels))
        assertTrue(frame(3).pixels.contentEquals(byName.getValue("萨奇").image.pixels))
    }

    @Test
    fun `索引里的空行和缺制表符的行都被跳过而不是让整个 load 崩溃`() {
        // 此前 7 条测试一条都没盖到 index.tsv 出现"坏行"的情况：删掉
        // isBlank() 和 cols.size 小于 2 这两道检查，7 条依然全绿。真正的风险是
        // cols[1] 在只有一列时越界，会让 IndexOutOfBoundsException 从
        // mapNotNull 里直接冒出来，炸穿本该"坏条目各自跳过"的整个 load()，
        // 殃及同一批里其他正常的条目。
        //
        // 注意：这条测试里的空行（"" 经 split 后也是单元素列表）本身就会被
        // cols.size < 2 单独拦住，不需要 isBlank() 出手——它没有单独验证
        // isBlank() 这道检查存在的必要性。isBlank() 单独的必要性由下面
        // 「整行都是空白但引用的文件真实存在」那条测试钉住。
        val s = store()
        s.add("太公望", frame(1))
        File(tmp.root, "name-templates/index.tsv").appendText("\n没有制表符的一行\n")
        val loaded = s.load()
        assertEquals(1, loaded.size)
        assertEquals("太公望", loaded[0].officialName)
    }

    @Test
    fun `整行都是空白但引用的文件真实存在时依然当空行跳过`() {
        val s = store()
        s.add("太公望", frame(1))
        File(tmp.root, "name-templates/　").outputStream().use { TemplateIO.write(it, frame(9)) }
        File(tmp.root, "name-templates/index.tsv").appendText("　\t　\n")
        val loaded = s.load()
        assertEquals(1, loaded.size)
        assertEquals("太公望", loaded[0].officialName)
    }

    @Test
    fun `正式名里含制表符会被拒绝`() {
        // index.tsv 是制表符分隔的，名字里混进制表符会把索引写坏
        try {
            store().add("太\t公望", frame(1))
            throw AssertionError("应当抛异常")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("制表符"))
        }
    }
}
