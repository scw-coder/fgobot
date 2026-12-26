package fgobot.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayNameIndexTest {

    private val index = DisplayNameIndex(
        servantsTsv = File("src/main/assets/servants.tsv").readText(),
        displayNamesTsv = File("src/main/assets/display-names.tsv").readText(),
    )

    @Test
    fun `正式名直接命中`() {
        assertEquals("太公望", index.officialNameOf("太公望"))
    }

    @Test
    fun `队伍栏的终结的伊丽莎白和尼禄新娘各自唯一命中`() {
        for (name in listOf("终结的伊丽莎白", "终结的伊丽莎自")) {
            assertEquals("终结的伊丽莎白", index.officialNameOf(name))
            assertEquals(setOf(458), index.candidatesOf(name))
        }
        for (name in listOf("尼禄·新娘", ")尼禄。新娘", ")尼禄·新娘", "尼禄,新娘", "90尼禄新娘")) {
            assertEquals("尼禄·克劳狄乌斯〔新娘〕", index.officialNameOf(name))
            assertEquals(setOf(90), index.candidatesOf(name))
        }
        assertEquals(setOf(5, 175), index.candidatesOf("尼禄"))
        assertNull(index.officialNameOf("伊丽莎白"))
        assertNull(index.officialNameOf("终结的伊丽莎"))
    }

    @Test
    fun `别名命中并解析为正式名`() {
        // servants.tsv 里「丹驹」是「赤兔马」的别名
        assertEquals("赤兔马", index.officialNameOf("丹驹"))
    }

    @Test
    fun `补充表把显示名解析为正式名`() {
        assertEquals("伟大的石像神", index.officialNameOf("伽内什"))
        assertEquals("巴沙洛缪·罗伯茨", index.officialNameOf("巴沙洛缪"))
    }

    @Test
    fun `同一角色的两种形态显示名都解析到同一个正式名`() {
        assertEquals("谜之代行者C.I.E.L", index.officialNameOf("希耶尔"))
        assertEquals("谜之代行者C.I.E.L", index.officialNameOf("C.I.E.L"))
    }

    @Test
    fun `规范化抹掉等级与数字`() {
        assertEquals("伟大的石像神", index.officialNameOf("伽内什90"))
        assertEquals("谜之代行者C.I.E.L", index.officialNameOf("120希耶尔"))
    }

    @Test
    fun `规范化抹掉标点`() {
        // OCR 会掉中点：「斯卡哈·斯卡蒂」读成「斯卡哈斯卡蒂」；
        // 名录里「尼莫〔圣诞〕」带方括号而游戏内不带
        assertEquals("斯卡哈·斯卡蒂", index.officialNameOf("斯卡哈斯卡蒂"))
        assertEquals("尼莫〔圣诞〕", index.officialNameOf("尼莫圣诞"))
    }

    @Test
    fun `绝不做前缀匹配`() {
        assertNull("两仪不是任何条目，必须返回 null 而不是最像的那个", index.officialNameOf("两仪"))
        assertNull(index.officialNameOf("光之高扬"))
        assertNull(index.officialNameOf("斯卡哈斯"))
        assertNull(index.officialNameOf("太"))
    }

    @Test
    fun `游戏内显示名与正式名字面无交集时也能解析`() {
        assertEquals("爱德华·蒂奇", index.officialNameOf("爱迪·萨奇"))
        assertEquals("爱德华·蒂奇", index.officialNameOf("萨奇"))
        // 别名列本来就有的那条仍然走名录，不受补充表影响
        assertEquals("爱德华·蒂奇", index.officialNameOf("黑胡子"))
    }

    @Test
    fun `读不出名字时返回 null`() {
        assertNull(index.officialNameOf(""))
        assertNull(index.officialNameOf("120"))
        assertNull(index.officialNameOf("！@#"))
    }

    @Test
    fun `补充表补上 OCR 掉字头的奥尔加玛丽`() {
        // id 444 正式名是「U－奥尔加玛丽」，本来就在名录里；OCR 把「U－」前缀读丢了，
        // 规范化后对不上，Task 7 补了这一行显示名映射。钉住它，防止有人以为
        // 「奥尔加玛丽」命不中是预期行为而把这行删掉。
        assertEquals("U－奥尔加玛丽", index.officialNameOf("奥尔加玛丽"))
    }

    @Test
    fun `补充表优先于名录`() {
        // 「C.I.E.L」规范化后是「CIEL」，名录里没有这个键；
        // 补充表必须把它带到正式名上。
        assertEquals("谜之代行者C.I.E.L", index.officialNameOf("C.I.E.L"))
    }

    // 以下两条用合成的最小 TSV 字符串，不依赖真实 assets 数据。
    //
    // 起因：给 display-names.tsv 现有 5 行内容里，没有一行的规范化键会撞上
    // servants.tsv 里*另一个*从者的正式名/别名——用真实数据测「补充表优先于
    // 名录」（M4：put 改 putIfAbsent）和「别名不覆盖正式名」（M5：别名的
    // putIfAbsent 改 put），两个变异都不会让上面任何测试变红（值恰好落在
    // 两套命名都覆盖不到的盲区）。这正是本项目反复栽过的坑，故补两条合成数据
    // 的测试，直接钉住这两处的 put/putIfAbsent 语义。

    @Test
    fun `补充表能覆盖名录里已存在的同名键`() {
        // 合成数据：servants.tsv 里已有键「小红」（某从者的正式名）；
        // 补充表也拿「小红」当显示名，指向另一个正式名「小红（真）」。
        // 正确实现（补充表用 put）必须让后写的补充表赢。
        val syntheticServants = "1\t小红\tjp\ten\t小红\t\t备注\n"
        val syntheticDisplayNames = "显示名\t正式名\n小红\t小红（真）\n"
        val idx = DisplayNameIndex(syntheticServants, syntheticDisplayNames)
        assertEquals("小红（真）", idx.officialNameOf("小红"))
    }

    @Test
    fun `别名不会覆盖已存在的正式名`() {
        // 合成数据：id1 正式名「小红」先写入；id2 的别名字面也是「小红」，
        // 后写入。正确实现（别名用 putIfAbsent）必须保留先到的正式名「小红」，
        // 不能被 id2 的别名顶替成「小蓝」。
        val syntheticServants =
            "1\t小红\tjp\ten\t小红\t\t备注\n" +
                "2\t小蓝\tjp\ten\t小蓝\t小红\t备注\n"
        val idx = DisplayNameIndex(syntheticServants, "显示名\t正式名\n")
        assertEquals("小红", idx.officialNameOf("小红"))
    }

    private val idx = index

    @Test fun `一名多人的显示名给出两位候选`() { assertEquals(setOf(390, 312), idx.candidatesOf("梅柳齐娜")) }

    @Test fun `一名多人的显示名对 B 来说认不出`() { assertNull(idx.officialNameOf("梅柳齐娜")) }

    @Test fun `同正式名多职介给出全部 id 但正式名照常返回`() {
        assertEquals(setOf(215, 357), idx.candidatesOf("斯卡哈·斯卡蒂")); assertEquals("斯卡哈·斯卡蒂", idx.officialNameOf("斯卡哈·斯卡蒂"))
    }

    @Test fun `括号与全角经规范化后命中`() {
        assertEquals(setOf(241), idx.candidatesOf("司马懿［莱妮丝］")); assertEquals(setOf(241), idx.candidatesOf("司马懿[莱妮丝]"))
        // 「黄金BB」本就是 BB迪拜（id 421）的 Mooncell 别名，全角「黄金ＢＢ」靠 NFKC 命中，不进补充表
        assertEquals(idx.candidatesOf("BB迪拜"), idx.candidatesOf("黄金ＢＢ")); assertEquals(setOf(241), idx.candidatesOf("莱妮丝"))
        assertEquals(setOf(421), idx.candidatesOf("黄金ＢＢ"))
    }

    @Test fun `补齐的显示名`() {
        assertEquals(setOf(385), idx.candidatesOf("救世主梣")); assertEquals(setOf(385), idx.candidatesOf("水妃摩根"))
        assertEquals(setOf(310, 391), idx.candidatesOf("巴格斯特")); assertEquals(setOf(311, 392), idx.candidatesOf("芭万·希"))
    }

    /**
     * 裁定 R52：候选取三层并集。显示的字是 A 的正式名、又是 B 的别名时两位都是候选——只取最高一层会只给 A，
     * 列表上那一条其实是 B 时就点错人。[DisplayNameIndex.officialNameOf]（子项目 B）仍只取最高一层。
     */
    @Test fun `正式名与别人的别名撞车时两位都是候选`() {
        // 290 巴御前（剑）的正式名 = 184 Archer Inferno（弓）的别名 / 游戏内名字
        assertEquals(setOf(290, 184), idx.candidatesOf("巴御前"))
        // 358 武则天（术）的正式名 = 170 不夜城的Assassin 的别名
        assertEquals(setOf(358, 170), idx.candidatesOf("武则天"))
        // 346 詹姆斯·莫里亚蒂（裁）的正式名 = 156 新宿的Archer 的别名
        assertEquals(setOf(346, 156), idx.candidatesOf("詹姆斯·莫里亚蒂"))
        // 子项目 B 的口径不变：正式名压过别人的别名
        assertEquals("巴御前", idx.officialNameOf("巴御前"))
        assertEquals("武则天", idx.officialNameOf("武则天"))
        assertEquals("詹姆斯·莫里亚蒂", idx.officialNameOf("詹姆斯·莫里亚蒂"))
    }

    @Test fun `补充表与名录撞车时也取并集`() {
        // 「梅柳齐娜」在补充表里写了两行（390、312），又是 390 的正式名；并集不丢、不多
        assertEquals(setOf(390, 312), idx.candidatesOf("梅柳齐娜"))
        // 合成数据：补充表把「小红」指到「小红（真）」（id 2），名录里「小红」是 id 1 的正式名
        val synthetic = DisplayNameIndex(
            "1\t小红\tjp\ten\t小红\t\t备注\n2\t小红（真）\tjp\ten\t小红（真）\t\t备注\n",
            "显示名\t正式名\n小红\t小红（真）\n",
        )
        assertEquals(setOf(1, 2), synthetic.candidatesOf("小红"))
        assertEquals("小红（真）", synthetic.officialNameOf("小红"))
    }

    @Test fun `别名层多位从者累加`() {
        // 「妖兰」同时是 312 妖精骑士兰斯洛特与 390 梅柳齐娜的别名
        assertEquals(setOf(312, 390), idx.candidatesOf("妖兰"))
        assertNull(idx.officialNameOf("妖兰"))
        // 「雏罂」是 230 的别名，经它的正式名「虞美人」展开：虞美人 230（杀）/ 288（枪）都是候选
        assertEquals(setOf(230, 288), idx.candidatesOf("雏罂"))
        assertEquals("虞美人", idx.officialNameOf("雏罂"))
    }

    @Test fun `补充表的正式名不在名录里时不造出候选`() {
        val synthetic = DisplayNameIndex("1\t小红\tjp\ten\t小红\t\t备注\n", "显示名\t正式名\n小绿\t名录里没有的人\n")
        assertTrue(synthetic.candidatesOf("小绿").isEmpty())
        assertEquals("名录里没有的人", synthetic.officialNameOf("小绿"))
    }

    @Test fun `奥尔加玛丽全名解析到 444`() {
        assertEquals(setOf(444), idx.candidatesOf("奥尔加玛丽·阿尼姆斯菲亚"))
        assertEquals("U－奥尔加玛丽", idx.officialNameOf("奥尔加玛丽·阿尼姆斯菲亚"))
    }

    @Test fun `不认识的给空集`() { assertTrue(idx.candidatesOf("不存在的人").isEmpty()) }

    @Test
    fun `补充表每一行的正式名都在名录里`() {
        // 补充表写错一个字（如全角/半角横杠），那一行就静默失效、显示名退化成别的层的结果。
        // 逐行钉住：正式名本身能解析出 id，且这些 id 都落进该显示名的候选集合。
        val rows = File("src/main/assets/display-names.tsv").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split("\t") }
            .filter { it[0] != "显示名" }
        assertTrue("解析出的行数不对，循环可能什么都没校验", rows.size >= 17)
        for ((shown, official) in rows) {
            val ofOfficial = idx.candidatesOf(official)
            assertTrue("「$official」不在名录里", ofOfficial.isNotEmpty())
            assertTrue("「$shown」的候选应含「$official」的全部 id", idx.candidatesOf(shown).containsAll(ofOfficial))
        }
    }
}
