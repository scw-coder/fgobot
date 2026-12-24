package fgobot.script

import fgobot.vision.Card
import fgobot.vision.CardSnapshot
import fgobot.vision.CardType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CardResolverTest {

    private fun snap(
        vararg types: CardType,
        confidences: List<Float> = List(types.size) { 0.9f },
    ) = CardSnapshot(
        commandCards = types.mapIndexed { i, t ->
            Card(i + 1, t, Card.OWNER_UNKNOWN, isNoble = false, confidence = confidences[i])
        },
        nobleCards = emptyList(),
    )

    private val B = CardType.BUSTER
    private val A = CardType.ARTS
    private val Q = CardType.QUICK

    /** spec §4.3：ANY 是「真·任意」，避开已点的，按卡位从左往右取第一张。 */
    @Test
    fun `通配符取最左的未点卡`() {
        val s = snap(Q, B, A, B, A)
        assertEquals(1, CardResolver.resolve(AxisAction.Pick(PickType.ANY, null), s, emptySet()))
        assertEquals(2, CardResolver.resolve(AxisAction.Pick(PickType.ANY, null), s, setOf(1)))
        assertEquals(4, CardResolver.resolve(AxisAction.Pick(PickType.ANY, null), s, setOf(1, 2, 3)))
    }

    /** 通配符不看卡型、不看归属、不凑同色同人——行为必须完全可预测。 */
    @Test
    fun `通配符不做任何优劣判断`() {
        // 若引擎偷偷凑同色，setOf(2) 之后它会去找另一张 BUSTER（卡位 4）；
        // 正确行为是取最左未点的卡位 1（QUICK）
        val s = snap(Q, B, A, B, A)
        assertEquals(1, CardResolver.resolve(AxisAction.Pick(PickType.ANY, null), s, setOf(2)))
    }

    @Test
    fun `按卡型取最左的同型未点卡`() {
        val s = snap(Q, B, A, B, A)
        assertEquals(2, CardResolver.resolve(AxisAction.Pick(PickType.BUSTER, null), s, emptySet()))
        assertEquals(4, CardResolver.resolve(AxisAction.Pick(PickType.BUSTER, null), s, setOf(2)))
        assertEquals(3, CardResolver.resolve(AxisAction.Pick(PickType.ARTS, null), s, emptySet()))
    }

    @Test
    fun `按卡位直接返回该卡位`() {
        val s = snap(Q, B, A, B, A)
        assertEquals(5, CardResolver.resolve(AxisAction.Pick(null, 5), s, emptySet()))
    }

    /** 总 spec §7：置信度低于 0.7 的读数不得据以动作。 */
    @Test
    fun `置信度不足的卡不参与匹配`() {
        val s = snap(B, B, A, A, Q, confidences = listOf(0.5f, 0.9f, 0.9f, 0.9f, 0.9f))
        assertEquals(
            "卡位 1 置信度 0.5 低于 0.7，应当跳过",
            2,
            CardResolver.resolve(AxisAction.Pick(PickType.BUSTER, null), s, emptySet()),
        )
    }

    /** 置信度不足对通配符同样生效——否则「保证回合能推进」会变成盲点。 */
    @Test
    fun `置信度不足的卡对通配符也不参与`() {
        val s = snap(B, B, A, A, Q, confidences = listOf(0.5f, 0.9f, 0.9f, 0.9f, 0.9f))
        assertEquals(2, CardResolver.resolve(AxisAction.Pick(PickType.ANY, null), s, emptySet()))
    }

    /**
     * 边界值：spec 原文是 `confidence >= 0.7`，恰好等于下限的卡应当可用。
     * 现有用例只覆盖了 0.9/0.5/0.3，`>=` 被误改成 `>` 时这条测试是唯一会发现的。
     */
    @Test
    fun `置信度恰好等于下限的卡参与匹配`() {
        val s = snap(B, B, A, A, Q, confidences = listOf(CardResolver.MIN_CONFIDENCE, 0.9f, 0.9f, 0.9f, 0.9f))
        assertEquals(1, CardResolver.resolve(AxisAction.Pick(PickType.BUSTER, null), s, emptySet()))
    }

    /** spec §4.4/§12.3：fallback 已砍，找不到就停机，不许偷偷兜底。 */
    @Test
    fun `找不到指定卡型时抛异常而不是兜底`() {
        val s = snap(B, B, B, B, B)
        try {
            CardResolver.resolve(AxisAction.Pick(PickType.ARTS, null), s, emptySet())
            fail("找不到就该抛。自动兜底会让「轴写错了」无声滑过——spec §12.3 砍掉 fallback 的理由")
        } catch (e: CardNotFoundException) {
            assertTrue("报错要说清找的是什么：${e.message}", e.message!!.contains("ARTS"))
            assertTrue("报错要列出实际卡面才好排查：${e.message}", e.message!!.contains("BUSTER"))
        }
    }

    @Test
    fun `五张全被点过时通配符也抛异常`() {
        val s = snap(B, A, Q, B, A)
        try {
            CardResolver.resolve(AxisAction.Pick(PickType.ANY, null), s, setOf(1, 2, 3, 4, 5))
            fail("没有可点的卡时必须抛")
        } catch (e: CardNotFoundException) {
            assertTrue(e.message!!.contains("没有"))
        }
    }

    @Test
    fun `指定的卡位已被点过时抛异常`() {
        val s = snap(B, A, Q, B, A)
        try {
            CardResolver.resolve(AxisAction.Pick(null, 3), s, setOf(3))
            fail("同一张卡不能点两次——点已选中的卡在游戏里是取消选择")
        } catch (e: CardNotFoundException) {
            assertTrue(e.message!!.contains("3"))
        }
    }

    // ---- B 自查补充：brief 给的 9 条里 QUICK 分支和报错标记从未被直接验证过 ----

    /**
     * brief 给的用例只单独验证过 BUSTER/ARTS，QUICK 分支如果被写错（比如误写成
     * 匹配 CardType.BUSTER），55 个测试跑下来全绿——本类前面的 9 条没有一条会红。
     */
    @Test
    fun `按卡型取最左的同型未点卡_QUICK 分支`() {
        val s = snap(B, A, Q, B, A)
        assertEquals(3, CardResolver.resolve(AxisAction.Pick(PickType.QUICK, null), s, emptySet()))
    }

    @Test
    fun `报错信息标注已点和置信度不足的卡`() {
        val s = snap(B, A, Q, B, A, confidences = listOf(0.9f, 0.9f, 0.9f, 0.9f, 0.3f))
        try {
            // 卡位 3 是唯一的 QUICK，但已经点过；卡位 5 置信度不足——两者都该在报错里体现。
            CardResolver.resolve(AxisAction.Pick(PickType.QUICK, null), s, setOf(3))
            fail("卡位 3 是唯一的 QUICK 但已被点过，应当抛异常")
        } catch (e: CardNotFoundException) {
            assertTrue(
                "卡位 3 已点过，报错要在它后面标 [已点]：${e.message}",
                e.message!!.contains("卡位3=QUICK(置信度0.90)[已点]"),
            )
            assertTrue(
                "卡位 5 置信度不足，报错要在它后面标 [置信度不足]：${e.message}",
                e.message!!.contains("卡位5=ARTS(置信度0.30)[置信度不足]"),
            )
        }
    }

    // ---- 子项目 E：按从者选卡、按顺序兜底、试选（E spec E3、E1、E4） ----------

    private val O = Card.OWNER_OTHER
    private val AMB = Card.OWNER_AMBIGUOUS
    private val U = Card.OWNER_UNKNOWN

    /**
     * [types] 每个字符一张卡（Q/A/B），[owners] 逐张给归属：1..3 / [Card.OWNER_OTHER] /
     * [Card.OWNER_AMBIGUOUS] / [Card.OWNER_UNKNOWN]。
     *
     * 相似度照 `CardOwnerMatcher` 三段判定编一个代表值（只给 3 号取了参考图）：
     * 是他的 0.95、不是 0.10、认不准 0.70；没做归属识别时为空，与 `readCards` 一致。
     */
    private fun snapOwned(types: String, owners: List<Int>): CardSnapshot {
        require(types.length == owners.size) { "卡型与归属要一张对一张" }
        return CardSnapshot(
            commandCards = types.mapIndexed { i, ch ->
                val owner = owners[i]
                val scores = when (owner) {
                    Card.OWNER_UNKNOWN -> emptyMap()
                    Card.OWNER_AMBIGUOUS -> mapOf(3 to 0.70f)
                    Card.OWNER_OTHER -> mapOf(3 to 0.10f)
                    else -> mapOf(owner to 0.95f)
                }
                val type = when (ch) {
                    'Q' -> Q
                    'A' -> A
                    'B' -> B
                    else -> error("未知卡型字符 $ch")
                }
                Card(i + 1, type, owner, isNoble = false, confidence = 0.9f, ownerScores = scores)
            },
            nobleCards = emptyList(),
        )
    }

    private val first = AxisAction.Pick(type = PickType.BUSTER, servant = 3, orElse = listOf(PickRule(PickType.ANY, 3)))

    /** 第 3 张：主 C 的任意卡；没有就红卡（此时必然是别人的）；再没有就随便一张。 */
    private val third = AxisAction.Pick(
        type = PickType.ANY, servant = 3,
        orElse = listOf(PickRule(PickType.BUSTER), PickRule(PickType.ANY)),
    )
    private val turn = listOf(first, AxisAction.PickNoble(3), third)

    @Test
    fun `主 C 有红卡先取红卡`() {
        val s = snapOwned("QAABA", listOf(3, 3, O, 3, O))
        assertEquals(4, CardResolver.resolve(first, s, emptySet()))
        // 每条规则内部仍是从左往右：主 C 未点的卡里最左的是卡位 1
        assertEquals(1, CardResolver.resolve(third, s, setOf(4)))
    }

    @Test
    fun `主 C 没红卡取他的任意卡`() {
        val s = snapOwned("QAABQ", listOf(O, O, 3, O, O))
        assertEquals(3, CardResolver.resolve(first, s, emptySet()))
        // 主 C 已没有未点的卡，第二条 BUSTER 不带 servant，取到的是别人的红卡（E spec E3）
        assertEquals(4, CardResolver.resolve(third, s, setOf(3)))
    }

    @Test
    fun `别人也没红卡就随便一张`() {
        val s = snapOwned("QAAAQ", listOf(O, O, 3, O, O))
        assertEquals(1, CardResolver.resolve(third, s, setOf(3)))
    }

    @Test
    fun `主 C 一张都没有就落空`() {
        val s = snapOwned("QAABA", listOf(O, O, O, O, O))
        try {
            CardResolver.resolve(first, s, emptySet())
            fail("主 C 一张卡都没有，first 的两条规则都该落空")
        } catch (e: CardNotFoundException) {
            assertTrue("报错要说清按哪个从者找的：${e.message}", e.message!!.contains("servant=3"))
            assertTrue(
                "牌面每张卡要带归属判定与相似度：${e.message}",
                e.message!!.contains(
                    "卡位1=QUICK(置信度0.90)[非指名 3号:0.10], 卡位2=ARTS(置信度0.90)[非指名 3号:0.10], " +
                        "卡位3=ARTS(置信度0.90)[非指名 3号:0.10], 卡位4=BUSTER(置信度0.90)[非指名 3号:0.10], " +
                        "卡位5=ARTS(置信度0.90)[非指名 3号:0.10]；"
                ),
            )
        }

        // 判给了指名从者的卡同样带分数；没做归属识别的卡什么都不加（老轴报文不变）
        val mixed = snapOwned("QAABA", listOf(3, O, U, O, O))
        try {
            CardResolver.resolve(AxisAction.Pick(type = PickType.BUSTER), mixed, setOf(4))
            fail("唯一的 BUSTER 已点过，应当抛异常")
        } catch (e: CardNotFoundException) {
            assertTrue("是 3 号的卡也要带分数：${e.message}", e.message!!.contains("卡位1=QUICK(置信度0.90)[3号 3号:0.95],"))
            assertTrue("没做归属识别的卡不加标记：${e.message}", e.message!!.contains("卡位3=ARTS(置信度0.90),"))
        }
    }

    /** E spec E1：规则用到归属时，五张里任一张认不准就停，不猜。 */
    @Test
    fun `有一张认不准就停`() {
        val s = snapOwned("QAABA", listOf(3, 3, AMB, 3, O))
        try {
            CardResolver.resolve(first, s, emptySet())
            fail("卡位 3 认不准，按从者选卡必须停")
        } catch (e: CardNotFoundException) {
            assertTrue("消息要以「认不准」开头：${e.message}", e.message!!.startsWith("认不准"))
            assertTrue("要列出各卡的相似度：${e.message}", e.message!!.contains("3号:0.70"))
            assertTrue("要列出各卡的相似度：${e.message}", e.message!!.contains("3号:0.10"))
        }
        // R4：查的是全部五张，不只是未点的——认不准的卡已经点过也照样停
        try {
            CardResolver.resolve(first, s, setOf(3))
            fail("认不准的卡位 3 已点过，按从者选卡仍然必须停")
        } catch (e: CardNotFoundException) {
            assertTrue("消息要以「认不准」开头：${e.message}", e.message!!.startsWith("认不准"))
        }

        // 触发条件是「任一条规则带 servant」，不是只看主规则、也不是只看最后一条：
        // - 主规则不带 servant、只有「否则」带：只看主规则的写法会跳过检查，直接点卡位 4 的红卡；
        // - 只有主规则带 servant（third）：要求每条都带、或只看最后一条的写法同样会跳过检查，点卡位 1。
        // 两种都是拿一张不知道是谁的卡去赌——E spec E1 的反目标。
        val servantOnlyInOrElse = AxisAction.Pick(type = PickType.BUSTER, orElse = listOf(PickRule(PickType.ANY, 3)))
        for ((name, pick) in listOf("servant 只在否则里" to servantOnlyInOrElse, "servant 只在主规则（third）" to third)) {
            try {
                val slot = CardResolver.resolve(pick, s, emptySet())
                fail("$name：卡位 3 认不准，按从者选卡必须停，实际点了卡位 $slot")
            } catch (e: CardNotFoundException) {
                assertTrue("$name：消息要以「认不准」开头：${e.message}", e.message!!.startsWith("认不准"))
            }
        }
    }

    /** 老轴行为不变：不带 servant 的规则不看归属。 */
    @Test
    fun `认不准不影响只看卡型的规则`() {
        val s = snapOwned("QAABA", listOf(3, 3, AMB, 3, O))
        assertEquals(4, CardResolver.resolve(AxisAction.Pick(type = PickType.BUSTER), s, emptySet()))

        // 只看卡型的规则落空时照老样子报「找不到 QUICK 卡」，不报认不准；牌面照样带上归属判定
        try {
            CardResolver.resolve(AxisAction.Pick(type = PickType.QUICK), s, setOf(1))
            fail("唯一的 QUICK 已点过，应当抛异常")
        } catch (e: CardNotFoundException) {
            assertTrue("不带 servant 的规则不报认不准：${e.message}", e.message!!.startsWith("找不到 QUICK 卡"))
            assertTrue("是谁的卡要标出来：${e.message}", e.message!!.contains("卡位1=QUICK(置信度0.90)[3号 3号:0.95][已点]"))
            assertTrue("认不准的卡标出相似度：${e.message}", e.message!!.contains("卡位3=ARTS(置信度0.90)[认不准 3号:0.70]"))
        }
    }

    @Test
    fun `没做归属识别时按从者选卡要停`() {
        val s = snapOwned("QAABA", listOf(U, U, U, U, U))
        try {
            CardResolver.resolve(first, s, emptySet())
            fail("归属全是未识别，按从者选卡必须停")
        } catch (e: CardNotFoundException) {
            assertTrue("要说清是没做归属识别：${e.message}", e.message!!.contains("没有做归属识别"))
        }
    }

    /** E spec E4：先看牌按本回合三条规则模拟选一遍。 */
    @Test
    fun `试选整回合`() {
        assertNull(CardResolver.simulate(turn, snapOwned("QAABA", listOf(3, 3, O, 3, O))))
        assertNull(CardResolver.simulate(turn, snapOwned("QAABQ", listOf(O, O, 3, O, O))))

        val noMainC = snapOwned("QAABA", listOf(O, O, O, O, O))
        val miss = CardResolver.simulate(turn, noMainC)
        assertTrue("落空说明要写第几张、按什么规则：$miss", miss!!.startsWith("第 1 张（type=BUSTER servant=3 否则[ANY servant=3]）："))
        // E spec E8：先看牌落空的牌面写卡型 + 每张对主 C 的相似度 + 判定
        assertTrue("牌面要带每张卡的相似度与判定：$miss", miss.contains("卡位4=BUSTER(置信度0.90)[非指名 3号:0.10]"))
        // 只数 pick 与 pickNoble：前面混着技能和攻击，张序也从选卡数起
        val withSkills = listOf(AxisAction.Skill(servant = 3, slot = 1), AxisAction.Attack) + turn
        assertTrue(CardResolver.simulate(withSkills, noMainC)!!.startsWith("第 1 张"))
    }

    @Test
    fun `试选跳过宝具卡且不占卡位`() {
        // 第 1 张取卡 3，宝具卡跳过，第 3 张取卡 4
        assertNull(CardResolver.simulate(turn, snapOwned("QAABQ", listOf(O, O, 3, O, O))))

        // R3：上面那手五张只用掉两张，宝具卡多占一个卡位照样选得出，抓不住「宝具卡占卡位」。
        // 这一手主 C 只有卡 1、2，第 1、3 张都只认他：宝具卡不占卡位时刚好够用；
        // 宝具卡若多占一个卡位——不论占的是最左的未点卡，还是与其 servant 同号的卡位，都是卡 2——第 3 张就落空。
        val tight = listOf(
            AxisAction.Pick(type = PickType.ANY, servant = 3),
            AxisAction.PickNoble(2),
            AxisAction.Pick(type = PickType.ANY, servant = 3),
        )
        assertNull(CardResolver.simulate(tight, snapOwned("QAABA", listOf(3, 3, O, O, O))))

        // 宝具卡不占卡位，但占张序：落空的是第 3 张，不是第 2 张
        val miss = CardResolver.simulate(tight, snapOwned("QAABA", listOf(3, O, O, O, O)))
        assertTrue("张序要把宝具卡数进去：$miss", miss!!.startsWith("第 3 张"))
    }
}
