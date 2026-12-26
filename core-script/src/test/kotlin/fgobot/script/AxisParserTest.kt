package fgobot.script

import fgobot.vision.EssenceSlot
import fgobot.vision.ServantClass
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AxisParserTest {

    private fun referenceJson(): String =
        checkNotNull(javaClass.classLoader.getResourceAsStream("reference-axis.json")) {
            "reference-axis.json 不在测试资源里"
        }.bufferedReader().readText()

    /** 参考轴是验收用例（spec §4.1），必须能原样加载。 */
    @Test
    fun `参考轴能原样解析`() {
        val axis = AxisParser.parse(referenceJson())
        assertEquals("参考轴", axis.name)
        assertEquals(3, axis.servants.size)
        // 全角连字符 U+FF0D，与 servants.tsv id 444 的正式名逐字一致。
        // 本分支把 label 的语义从「只进日志」改成「阵容核对的比较键」之后，
        // 参考轴的 label 必须是正式名——ASCII 连字符版会在开打前 Mismatch 停机。
        assertEquals("U－奥尔加玛丽", axis.servants.first { it.pos == 3 }.label)
        assertEquals(3, axis.turns.size)

        // 回合 1 的七个动作逐个核对，含内嵌 target 与通配符
        assertEquals(
            listOf(
                AxisAction.Skill(servant = 3, slot = 2, target = null),
                AxisAction.Skill(servant = 1, slot = 3, target = 3),
                AxisAction.Skill(servant = 2, slot = 3, target = 3),
                AxisAction.Attack,
                AxisAction.PickNoble(servant = 3),
                AxisAction.Pick(type = PickType.ANY, slot = null),
                AxisAction.Pick(type = PickType.ANY, slot = null),
            ),
            axis.turns[0].actions,
        )

        // 回合 3 有御主技能，且同一从者同回合用了两个技能
        assertEquals(AxisAction.MasterSkill(slot = 1, target = null), axis.turns[2].actions[2])
        assertEquals(AxisAction.Skill(3, 2, null), axis.turns[2].actions[0])
        assertEquals(AxisAction.Skill(3, 1, null), axis.turns[2].actions[1])
    }

    private fun assertRejected(json: String, expectSubstring: String) {
        try {
            AxisParser.parse(json)
            fail("这份轴应当被拒绝：期待报错含「$expectSubstring」")
        } catch (e: AxisFormatException) {
            assertTrue("报错要指出问题所在，实际是：${e.message}", e.message!!.contains(expectSubstring))
        }
    }

    private fun oneTurn(actionsJson: String): String = """
        {"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
         "turns":[{"actions":[$actionsJson]}]}
    """.trimIndent()

    @Test
    fun `没有 attack 的回合被拒绝`() {
        assertRejected(oneTurn("""{"op":"skill","servant":1,"slot":1}"""), "实际 0 个")
    }

    @Test
    fun `一个回合两个 attack 被拒绝`() {
        assertRejected(oneTurn("""{"op":"attack"},{"op":"attack"}"""), "实际 2 个")
    }

    @Test
    fun `attack 之后出现非 pick 动作被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"skill","servant":1,"slot":1},{"op":"pick","type":"ANY"}"""),
            "只能跟",
        )
    }

    @Test
    fun `选卡指令不是三条被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""),
            "恰好 3",
        )
    }

    @Test
    fun `servant 越界被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"skill","servant":4,"slot":1},{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""),
            "servant 必须在 1..3",
        )
    }

    @Test
    fun `技能 slot 越界被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"skill","servant":1,"slot":4},{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""),
            "技能 slot 必须在 1..3",
        )
    }

    @Test
    fun `技能 target 越界被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"skill","servant":1,"slot":1,"target":4},{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""),
            "target 必须在 1..3",
        )
    }

    @Test
    fun `御主技能 slot 越界被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"masterSkill","slot":0},{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""),
            "御主技能 slot 必须在 1..3",
        )
    }

    @Test
    fun `御主技能 target 越界被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"masterSkill","slot":1,"target":0},{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""),
            "target 必须在 1..3",
        )
    }

    @Test
    fun `宝具卡 servant 越界被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"attack"},{"op":"pickNoble","servant":4},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""),
            "servant 必须在 1..3",
        )
    }

    @Test
    fun `卡位越界被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"attack"},{"op":"pick","slot":6},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""),
            "卡位 slot 必须在 1..5",
        )
    }

    @Test
    fun `servants 的 pos 越界被拒绝`() {
        assertRejected(
            """{"name":"t","servants":[{"pos":0,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
               "turns":[{"actions":[{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}]}]}""",
            "pos 必须在 1..3",
        )
    }

    @Test
    fun `一个回合都没有的轴被拒绝`() {
        assertRejected(
            """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
               "turns":[]}""",
            "一个回合都没有",
        )
    }

    @Test
    fun `pick 同时给 type 和 slot 被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"attack"},{"op":"pick","type":"ANY","slot":1},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""),
            "二选一",
        )
    }

    @Test
    fun `pick 既没有 type 也没有 slot 被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"attack"},{"op":"pick"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""),
            "二选一",
        )
    }

    /**
     * 钉住 #6 的裁定：轴写坏（从者数不是 3）是配置问题，该在加载时就被挡下，
     * 报文要说清真实原因——不能漏到 `resolveByName` 变成一句听起来像
     * 「阵容不符」的 `Mismatch`。
     */
    @Test
    fun `servants 声明 0 个被拒绝`() {
        assertRejected(
            """{"name":"t","servants":[],
               "turns":[{"actions":[{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}]}]}""",
            "servants 必须恰好 3 个，实际 0 个",
        )
    }

    @Test
    fun `servants 声明 1 个被拒绝`() {
        assertRejected(
            """{"name":"t","servants":[{"pos":1,"label":"a"}],
               "turns":[{"actions":[{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}]}]}""",
            "servants 必须恰好 3 个，实际 1 个",
        )
    }

    @Test
    fun `servants 声明 2 个被拒绝`() {
        assertRejected(
            """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"}],
               "turns":[{"actions":[{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}]}]}""",
            "servants 必须恰好 3 个，实际 2 个",
        )
    }

    @Test
    fun `servants 的 pos 重复被拒绝`() {
        // 凑够 3 个（否则会先撞上「servants 必须恰好 3 个」，测不到 pos 重复这条）
        assertRejected(
            """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":1,"label":"b"},{"pos":3,"label":"c"}],
               "turns":[{"actions":[{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}]}]}""",
            "重复",
        )
    }

    @Test
    fun `报错带上回合号与动作下标`() {
        try {
            AxisParser.parse(oneTurn("""{"op":"skill","servant":9,"slot":1},{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}"""))
            fail("应当被拒绝")
        } catch (e: AxisFormatException) {
            assertTrue("要带回合号：${e.message}", e.message!!.contains("回合 1"))
            assertTrue("要带动作下标：${e.message}", e.message!!.contains("动作 1"))
        }
    }

    /**
     * 序列化必须与解析共用同一个 Json 实例（`classDiscriminator = "op"`）。
     * 用默认的 `type` 作判别键会产出一份自己解析不回来的 JSON——
     * 而那种错误只在真正往返时才暴露，所以这里直接测往返。
     */
    @Test
    fun `序列化之后能原样解析回来`() {
        val text = checkNotNull(javaClass.classLoader.getResourceAsStream("reference-axis.json"))
            .bufferedReader().readText()
        val axis = AxisParser.parse(text)
        assertEquals(axis, AxisParser.parse(AxisParser.serialize(axis)))
    }

    @Test
    fun `序列化用 op 作判别键，不是默认的 type`() {
        // 钉住判别键。改成默认值时上面那条往返测试也会红，但报错会指向解析失败，
        // 不会告诉你根因是判别键——这一条让根因直接可见。
        val axis = AxisParser.parse(
            """{"name":"t","servants":[{"pos":1,"label":"a"},{"pos":2,"label":"b"},{"pos":3,"label":"c"}],
               "turns":[{"actions":[{"op":"attack"},{"op":"pick","type":"ANY"},
                 {"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}]}]}"""
        )
        val json = AxisParser.serialize(axis)
        assertTrue("应当含 \"op\":\"attack\"，实际：$json", json.contains("\"op\":\"attack\""))
    }

    // ---- 子项目 C：orderChange ------------------------------------------------

    /** 凑够「回合里恰好一个 attack、attack 之后恰好三条选卡」这两条校验，好让被测的动作单独出问题。 */
    private val tail = """{"op":"attack"},{"op":"pick","slot":1},{"op":"pick","slot":2},{"op":"pick","slot":3}"""

    @Test
    fun `orderChange 能解析且 slot 默认 3`() {
        val axis = AxisParser.parse(oneTurn("""{"op":"orderChange","field":2,"bench":1},$tail"""))
        assertEquals(AxisAction.OrderChange(field = 2, bench = 1, slot = 3), axis.turns[0].actions[0])
    }

    @Test
    fun `orderChange 的 slot 可以覆盖并能往返序列化`() {
        val axis = AxisParser.parse(oneTurn("""{"op":"orderChange","field":1,"bench":3,"slot":2},$tail"""))
        assertEquals(AxisAction.OrderChange(1, 3, 2), axis.turns[0].actions[0])
        val again = AxisParser.parse(AxisParser.serialize(axis))
        assertEquals(axis, again)
    }

    @Test
    fun `orderChange 的 field 越界被拒绝`() {
        assertRejected(oneTurn("""{"op":"orderChange","field":4,"bench":1},$tail"""), "field")
        assertRejected(oneTurn("""{"op":"orderChange","field":0,"bench":1},$tail"""), "field")
    }

    @Test
    fun `orderChange 的 bench 越界被拒绝`() {
        assertRejected(oneTurn("""{"op":"orderChange","field":1,"bench":4},$tail"""), "bench")
    }

    @Test
    fun `orderChange 的御主技能 slot 越界被拒绝`() {
        assertRejected(oneTurn("""{"op":"orderChange","field":1,"bench":1,"slot":4},$tail"""), "slot")
    }

    /** 既有规则「attack 之后只能跟 pick / pickNoble」自动把换人限制在技能区，报文要点名 orderChange。 */
    @Test
    fun `attack 之后的 orderChange 被拒绝`() {
        assertRejected(
            oneTurn(
                """{"op":"attack"},{"op":"orderChange","field":1,"bench":1},{"op":"pick","slot":1},{"op":"pick","slot":2}"""
            ),
            "orderChange",
        )
    }

    // ---- 子项目 E：pick 的 servant / orElse（E spec E3） -----------------------

    @Test
    fun `选卡规则带从者与否则可读可写`() {
        val axis = AxisParser.parse(
            oneTurn(
                """{"op": "attack"},
                {"op": "pick", "servant": 3, "type": "BUSTER", "orElse": [{"servant": 3, "type": "ANY"}]},
                {"op": "pickNoble", "servant": 3},
                {"op": "pick", "servant": 3, "type": "ANY", "orElse": [{"type": "BUSTER"}, {"type": "ANY"}]}"""
            )
        )
        assertEquals(
            listOf(
                AxisAction.Attack,
                AxisAction.Pick(type = PickType.BUSTER, servant = 3, orElse = listOf(PickRule(PickType.ANY, 3))),
                AxisAction.PickNoble(servant = 3),
                AxisAction.Pick(
                    type = PickType.ANY, servant = 3,
                    orElse = listOf(PickRule(PickType.BUSTER), PickRule(PickType.ANY)),
                ),
            ),
            axis.turns[0].actions,
        )
        assertEquals(axis, AxisParser.parse(AxisParser.serialize(axis)))
    }

    /** 新字段带默认值、`Json` 不编码默认值：老轴读进来再写出去，JSON 结构一字不变。 */
    @Test
    fun `老轴编码结果不变`() {
        val original = referenceJson()
        val encoded = AxisParser.serialize(AxisParser.parse(original))
        assertEquals(Json.parseToJsonElement(original), Json.parseToJsonElement(encoded))
        assertFalse("老轴不该冒出 orElse 键：$encoded", encoded.contains("orElse"))
    }

    @Test
    fun `按卡位选卡带从者或否则被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"attack"},{"op":"pick","slot":1,"servant":3},{"op":"pick","slot":2},{"op":"pick","slot":3}"""),
            "按卡位选卡不能再带",
        )
        assertRejected(
            oneTurn("""{"op":"attack"},{"op":"pick","slot":1,"orElse":[{"type":"ANY"}]},{"op":"pick","slot":2},{"op":"pick","slot":3}"""),
            "按卡位选卡不能再带",
        )
    }

    @Test
    fun `pick 的 servant 越界被拒绝`() {
        assertRejected(
            oneTurn("""{"op":"attack"},{"op":"pick","type":"BUSTER","servant":4},{"op":"pick","slot":2},{"op":"pick","slot":3}"""),
            "servant 必须在 1..3",
        )
    }

    @Test
    fun `orElse 里的 servant 越界被拒绝`() {
        assertRejected(
            oneTurn(
                """{"op":"attack"},{"op":"pick","type":"BUSTER","servant":3,"orElse":[{"type":"ANY","servant":0}]},""" +
                    """{"op":"pick","slot":2},{"op":"pick","slot":3}"""
            ),
            "servant 必须在 1..3",
        )
    }

    // ---- 子项目 E：先看牌（E spec E4） ---------------------------------------

    /**
     * 一个回合只放一次「攻击 → 读牌 → 返回」：写两个只会白白多开一次选卡界面，
     * 而两次之间什么都没放，第二次看到的必然是同一手牌——只能是写错了。
     *
     * 先钉住「一个是合法的、读出来就是 [AxisAction.PeekCards]」，否则下面的拒绝
     * 断言在 op 根本不存在时（JSON 解析失败）也可能因为报文碰巧含 `peekCards` 而通过。
     */
    @Test
    fun `每回合至多一个先看牌`() {
        val tail = """{"op":"attack"},{"op":"pick","slot":1},{"op":"pick","slot":2},{"op":"pick","slot":3}"""
        val ok = AxisParser.parse(oneTurn("""{"op":"peekCards"},{"op":"skill","servant":1,"slot":1},$tail"""))
        assertEquals(AxisAction.PeekCards, ok.turns[0].actions[0])
        assertEquals(ok, AxisParser.parse(AxisParser.serialize(ok)))
        assertTrue(
            "序列化后的判别键是 peekCards：${AxisParser.serialize(ok)}",
            AxisParser.serialize(ok).contains("\"op\":\"peekCards\""),
        )

        assertRejected(
            oneTurn("""{"op":"peekCards"},{"op":"skill","servant":1,"slot":1},{"op":"peekCards"},$tail"""),
            "回合 1：peekCards 每回合至多一个，实际 2 个",
        )
    }

    /** 先看牌要在放技能之前点「攻击」，写在 attack 之后没有意义；既有的「attack 之后只能跟 pick」检查要点名它。 */
    @Test
    fun `先看牌不能写在攻击之后`() {
        assertRejected(
            oneTurn("""{"op":"attack"},{"op":"peekCards"},{"op":"pick","slot":1},{"op":"pick","slot":2},{"op":"pick","slot":3}"""),
            "回合 1 动作 2：attack 之后只能跟 pick / pickNoble，实际是 peekCards",
        )
    }

    // ---- 从者的 cls / rarity / support（子项目 A 决定 11「轴」）----

    /** 老轴不带新字段：读进来再写出去不多出任何键（encodeDefaults=false），助战标记更不能凭空出现。 */
    @Test
    fun `旧轴逐字往返不变`() {
        val old = File("../app/src/main/assets/axes/reference.json").readText()
        val parsed = AxisParser.parse(old)
        val out = AxisParser.serialize(parsed)
        assertEquals(parsed, AxisParser.parse(out))
        assertNull(parsed.supportRef)
        assertFalse(out.contains("benchSupport"))
        assertFalse("老轴序列化不该多出 support：$out", out.contains("support"))
        assertFalse("老轴序列化不该多出 cls：$out", out.contains("cls"))
        assertFalse("老轴序列化不该多出 rarity：$out", out.contains("rarity"))
        assertFalse("老轴序列化不该多出 minLevel：$out", out.contains("minLevel"))
        assertFalse("老轴序列化不该多出 minNp：$out", out.contains("minNp"))
        assertEquals(listOf(null, null, null), parsed.servants.map { it.cls })
        assertEquals(listOf(null, null, null), parsed.servants.map { it.rarity })
        assertEquals(listOf(false, false, false), parsed.servants.map { it.support })
    }

    private fun servantsJson(vararg servants: String): String = """
        {"name":"t","servants":[${servants.joinToString(",")}],
         "turns":[{"actions":[{"op":"attack"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"},{"op":"pick","type":"ANY"}]}]}
    """.trimIndent()

    @Test
    fun `新字段往返`() {
        val axis = AxisParser.parse(
            servantsJson(
                """{"pos":1,"label":"a","cls":"CASTER","rarity":5,"support":true}""",
                """{"pos":2,"label":"b"}""",
                """{"pos":3,"label":"c","rarity":0}""",
            )
        )
        assertEquals(ServantRef(1, "a", cls = ServantClass.CASTER, rarity = 5, support = true), axis.servants[0])
        assertEquals(ServantRef(2, "b"), axis.servants[1])
        assertEquals(ServantRef(3, "c", rarity = 0), axis.servants[2])
        assertEquals(axis.servants[0], axis.supportRef)
        val out = AxisParser.serialize(axis)
        assertFalse(out.contains("benchSupport"))
        assertFalse(out.contains("supportRef"))
        assertTrue("职介按枚举名序列化：$out", out.contains("\"cls\":\"CASTER\""))
        assertEquals(axis, AxisParser.parse(out))
    }

    @Test
    fun `两位助战被拒`() {
        val twoSupportsJson = servantsJson(
            """{"pos":1,"label":"a","support":true}""",
            """{"pos":2,"label":"b","support":true}""",
            """{"pos":3,"label":"c"}""",
        )
        val e = assertThrows(AxisFormatException::class.java) { AxisParser.parse(twoSupportsJson) }
        assertTrue("报错要说明助战至多一位：${e.message}", e.message!!.contains("support 至多一位，实际 2 位"))
    }

    @Test
    fun `后排助战不占用首发位置也不要求换人动作`() {
        val original = AxisParser.parse(referenceJson())
        for (pos in 4..6) {
            val support = ServantRef(pos, "太公望", ServantClass.RIDER, support = true)
            val text = AxisParser.serialize(original.copy(benchSupport = support))
            assertFalse(text.contains("supportRef"))
            val parsed = AxisParser.parse(text)
            assertEquals(support, parsed.supportRef)
            assertEquals(original, parsed.copy(benchSupport = null))
        }
    }

    @Test
    fun `前排和后排助战互斥`() {
        val original = AxisParser.parse(referenceJson())
        val axis = original.copy(
            servants = original.servants.map { it.copy(support = it.pos == 3) },
            benchSupport = ServantRef(4, "太公望", support = true),
        )
        assertRejected(AxisParser.serialize(axis), "前排和后排不能同时指定助战")
    }

    @Test
    fun `后排助战须有合法编队位置名字助战标记和筛选条件`() {
        val original = AxisParser.parse(referenceJson())
        val support = ServantRef(4, "太公望", support = true)
        fun rejected(ref: ServantRef, message: String) =
            assertRejected(AxisParser.serialize(original.copy(benchSupport = ref)), message)

        rejected(support.copy(pos = 3), "benchSupport: pos 必须在 4..6")
        rejected(support.copy(pos = 7), "benchSupport: pos 必须在 4..6")
        rejected(support.copy(label = "  "), "后排助战名字不能为空")
        rejected(support.copy(support = false), "support = true")
        rejected(support.copy(rarity = 6), "benchSupport: rarity 必须在 0..5")
        rejected(support.copy(minLevel = 121), "minLevel 必须在 1..120")
        rejected(support.copy(minNp = 0), "minNp 必须在 1..5")
        rejected(support.copy(essences = mapOf(EssenceSlot.MAIN to setOf("无效"))), "概念礼装模板无效")
    }

    @Test
    fun `星级超出范围被拒`() {
        assertRejected(
            servantsJson("""{"pos":1,"label":"a","rarity":6}""", """{"pos":2,"label":"b"}""", """{"pos":3,"label":"c"}"""),
            "servants[0]: rarity 必须在 0..5，实际 6",
        )
        assertRejected(
            servantsJson("""{"pos":1,"label":"a"}""", """{"pos":2,"label":"b","rarity":-1}""", """{"pos":3,"label":"c"}"""),
            "servants[1]: rarity 必须在 0..5，实际 -1",
        )
    }

    // ---- 助战的最低等级 / 宝具（子项目 A 决定 12「轴」）----

    @Test
    fun `下限字段往返`() {
        val axis = AxisParser.parse(
            servantsJson(
                """{"pos":1,"label":"a"}""",
                """{"pos":2,"label":"b","cls":"LANCER","rarity":5,"support":true,"minLevel":100,"minNp":2}""",
                """{"pos":3,"label":"c"}""",
            )
        )
        assertEquals(
            ServantRef(2, "b", cls = ServantClass.LANCER, rarity = 5, support = true, minLevel = 100, minNp = 2),
            axis.servants[1],
        )
        assertEquals(listOf(null, 100, null), axis.servants.map { it.minLevel })
        assertEquals(listOf(null, 2, null), axis.servants.map { it.minNp })
        val out = AxisParser.serialize(axis)
        assertTrue(out, out.contains("\"minLevel\":100") && out.contains("\"minNp\":2"))
        assertEquals(axis, AxisParser.parse(out))

        // 只设一项：另一项不写出来、读回仍是 null（不限）
        val onlyNp = AxisParser.parse(
            servantsJson("""{"pos":1,"label":"a","support":true,"minNp":5}""", """{"pos":2,"label":"b"}""", """{"pos":3,"label":"c"}"""),
        )
        assertEquals(ServantRef(1, "a", support = true, minNp = 5), onlyNp.servants[0])
        assertFalse(AxisParser.serialize(onlyNp).contains("minLevel"))
    }

    @Test
    fun `下限越界被拒`() {
        fun support(extra: String) =
            servantsJson("""{"pos":1,"label":"a"}""", """{"pos":2,"label":"b","support":true,$extra}""", """{"pos":3,"label":"c"}""")
        assertRejected(support("\"minLevel\":0"), "servants[1]「b」: minLevel 必须在 1..120，实际 0")
        assertRejected(support("\"minLevel\":121"), "servants[1]「b」: minLevel 必须在 1..120，实际 121")
        assertRejected(support("\"minNp\":0"), "servants[1]「b」: minNp 必须在 1..5，实际 0")
        assertRejected(support("\"minNp\":6"), "servants[1]「b」: minNp 必须在 1..5，实际 6")
        // 两端本身合法
        AxisParser.parse(support("\"minLevel\":1,\"minNp\":1"))
        AxisParser.parse(support("\"minLevel\":120,\"minNp\":5"))
    }

    @Test
    fun `下限标在非助战上被拒`() {
        assertRejected(
            servantsJson("""{"pos":1,"label":"a","minLevel":100}""", """{"pos":2,"label":"b","support":true}""", """{"pos":3,"label":"c"}"""),
            "servants[0]「a」: minLevel 只能标在助战（support = true）的从者上",
        )
        assertRejected(
            servantsJson("""{"pos":1,"label":"a"}""", """{"pos":2,"label":"b"}""", """{"pos":3,"label":"c","minNp":2}"""),
            "servants[2]「c」: minNp 只能标在助战（support = true）的从者上",
        )
    }

    @Test
    fun `冠位字段往返`() {
        val axis = AxisParser.parse(
            servantsJson("""{"pos":1,"label":"a"}""", """{"pos":2,"label":"b","support":true,"grand":true}""", """{"pos":3,"label":"c"}"""),
        )
        assertEquals(ServantRef(2, "b", support = true, grand = true), axis.servants[1])
        val out = AxisParser.serialize(axis)
        assertTrue(out, out.contains("\"grand\":true"))
        assertEquals(axis, AxisParser.parse(out))
        // 默认不要求：老轴读进来是 false，写出去不出现这个字段
        val old = AxisParser.parse(servantsJson("""{"pos":1,"label":"a","support":true}""", """{"pos":2,"label":"b"}""", """{"pos":3,"label":"c"}"""))
        assertFalse(old.servants[0].grand)
        assertFalse(AxisParser.serialize(old).contains("grand"))
    }

    @Test
    fun `冠位标在非助战上被拒`() {
        assertRejected(
            servantsJson("""{"pos":1,"label":"a","grand":true}""", """{"pos":2,"label":"b","support":true}""", """{"pos":3,"label":"c"}"""),
            "servants[0]「a」: grand 只能标在助战（support = true）的从者上",
        )
    }
}
