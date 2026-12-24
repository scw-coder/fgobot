package fgobot.app

import fgobot.script.ServantRef
import fgobot.vision.ServantClass
import fgobot.vision.SupportScrollPosition
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SupportScan] 的阶段机（spec 决定 1、2）：当前屏 → 回顶（途中也认）→ 往下 → 刷新 → 回当前屏；刷新满 3 次停机。
 * 目标与名录用**真实的** `servants.tsv`：伊丽莎白·巴托里 枪 5★（457）与 4★（18）同名同职介，要认出星级才算命中。
 */
class SupportScanTest {

    private val all = parseServantIndex(File("src/main/assets/servants.tsv").readText())
    private val byId = all.associateBy { it.id }
    private val eli = resolveSupportTarget(ServantRef(1, "伊丽莎白·巴托里", ServantClass.LANCER, 5, support = true), all)
        as SupportTarget.Ok

    private fun scan() = SupportScan(eli, byId, eli.display)

    private fun entry(y: Float, candidates: Set<Int>, cls: ServantClass?, rarity: Int?, npc: Boolean = false, text: String = "") =
        ScreenEntry(EntryReading(candidates, cls, rarity, npc), 0.42f to y, text)

    /** 目标那一条（读出了 枪·5★）。 */
    private fun hit(y: Float) = entry(y, setOf(18, 457), ServantClass.LANCER, 5, text = "伊丽莎白·巴托里")

    /** 别人：太公望（术）。 */
    private fun other(y: Float) = entry(y, setOf(331), ServantClass.CASTER, 5, text = "太公望")

    private fun miss(unchanged: Boolean = false, scroll: SupportScrollPosition = SupportScrollPosition.MIDDLE) =
        ScreenReading(listOf(other(0.3f), other(0.6f)), unchanged, scroll)

    @Test
    fun `当前屏命中直接点`() {
        val a = scan().next(ScreenReading(listOf(other(0.3f), hit(0.6f)), unchangedSinceLastDrag = false))
        assertEquals(ScanAction.Tap(0.42f, 0.6f), a)
    }

    @Test
    fun `顶部未命中直接往下且刷新后也不试探回顶`() {
        val s = scan()
        val top = miss(scroll = SupportScrollPosition.TOP)
        assertEquals(ScanAction.DragDown, s.next(top))
        assertEquals(ScanAction.DragDown, s.next(miss()))
        assertEquals(ScanAction.Refresh, s.next(miss(unchanged = true)))
        assertEquals(ScanAction.DragDown, s.next(top))
    }

    @Test
    fun `从中段回到顶部即转向不多拖一次`() {
        val s = scan()
        assertEquals(ScanAction.DragUp, s.next(miss()))
        assertEquals(ScanAction.DragDown, s.next(miss(scroll = SupportScrollPosition.TOP)))
    }

    @Test
    fun `看不清滚动条时先往下找再用画面不变判底`() {
        val s = scan()
        val unknown = miss(scroll = SupportScrollPosition.UNKNOWN)
        assertEquals(ScanAction.DragDown, s.next(unknown))
        assertEquals(ScanAction.DragDown, s.next(unknown))
        assertEquals(ScanAction.Refresh, s.next(unknown.copy(unchangedSinceLastDrag = true)))
    }

    @Test
    fun `滑块到底先查最后一屏有目标就点否则立即刷新`() {
        val top = miss(scroll = SupportScrollPosition.TOP)
        val bottom = miss(scroll = SupportScrollPosition.BOTTOM)
        val s = scan()
        assertEquals(ScanAction.DragDown, s.next(top))
        assertEquals(ScanAction.Refresh, s.next(bottom))
        assertEquals(ScanAction.DragDown, s.next(top))
        assertEquals(ScanAction.Tap(0.42f, 0.8f), s.next(bottom.copy(entries = bottom.entries + hit(0.8f))))
    }

    @Test
    fun `滚动条仍在中段但拖不动也转向往下`() {
        val s = scan()
        val actions = listOf(
            s.next(miss()),                 // 当前屏没有 → 回顶
            s.next(miss()),                 // 还在动 → 继续往上
            s.next(miss(unchanged = true)), // 拖了没变 = 到顶 → 往下
            s.next(miss()),                 // 往下途中
        )
        assertEquals(listOf(ScanAction.DragUp, ScanAction.DragUp, ScanAction.DragDown, ScanAction.DragDown), actions)
    }

    @Test
    fun `回顶途中命中也点`() {
        val s = scan()
        assertEquals(ScanAction.DragUp, s.next(miss()))
        assertEquals(ScanAction.Tap(0.42f, 0.5f), s.next(ScreenReading(listOf(hit(0.5f)), unchangedSinceLastDrag = false)))
    }

    @Test
    fun `到底后刷新`() {
        val s = scan()
        s.next(miss())                 // DragUp
        s.next(miss(unchanged = true)) // 到顶 → DragDown
        s.next(miss())                 // DragDown
        assertEquals("到底", ScanAction.Refresh, s.next(miss(unchanged = true)))
        // 刷新之后回到「先认当前屏」：没有 → 又去回顶
        assertEquals(ScanAction.DragUp, s.next(miss()))
    }

    @Test
    fun `刷新三次停机且报文带最后一屏`() {
        val s = scan()
        val refreshes = (1..4).map {
            s.next(miss())                 // 当前屏 → DragUp
            s.next(miss(unchanged = true)) // 到顶 → DragDown
            s.next(miss(unchanged = true)) // 到底
        }
        assertEquals(List(3) { ScanAction.Refresh }, refreshes.take(3))
        val halt = refreshes[3]
        check(halt is ScanAction.Halt) { "第 4 次需要刷新时应停机，实际 $halt" }
        val lines = halt.message.lines()
        assertEquals("刷新 3 次未见 伊丽莎白·巴托里（枪·5★）", lines[0])
        val rest = lines.drop(1).joinToString("\n")
        assertTrue("要附最后一屏读到的名字与职介：$rest", rest.contains("太公望（术·5★）"))
    }

    @Test
    fun `最后一屏里认不出的项照实写`() {
        val s = scan()
        val last = ScreenReading(
            listOf(entry(0.3f, emptySet(), null, null, text = ""), entry(0.6f, emptySet(), null, null, npc = true)),
            unchangedSinceLastDrag = true,
        )
        repeat(3) { s.next(miss()); s.next(miss(unchanged = true)); s.next(miss(unchanged = true)) }
        s.next(miss())
        s.next(miss(unchanged = true))
        val halt = s.next(last) as ScanAction.Halt
        assertTrue(halt.message, halt.message.contains("名字未读出（职介未认出）"))
        assertTrue(halt.message, halt.message.contains("客将从者"))
    }

    @Test
    fun `未标助战点第一条非客将`() {
        val s = SupportScan(null, byId, "非客将的助战")
        val npc = entry(0.3f, emptySet(), null, null, npc = true)
        val player = entry(0.6f, emptySet(), null, null)
        val player2 = entry(0.85f, emptySet(), null, null)
        assertEquals(ScanAction.Tap(0.42f, 0.6f), s.next(ScreenReading(listOf(npc, player, player2), false)))
    }

    @Test
    fun `未标助战而当前屏全是客将就往下找不回顶`() {
        val s = SupportScan(null, byId, "非客将的助战")
        val npcs = ScreenReading(listOf(entry(0.3f, emptySet(), null, null, npc = true)), false, SupportScrollPosition.MIDDLE)
        assertEquals(ScanAction.DragDown, s.next(npcs))
    }

    @Test
    fun `空屏停机`() {
        assertEquals(ScanAction.Halt("助战列表上找不到条目"), scan().next(ScreenReading(emptyList(), false)))
    }

    /** 裁定 R45：列表一直在变（「拖了没变」永不成立）时，回顶、往下各拖 40 下就停机，不无限拖。 */
    @Test
    fun `一直拖不到头就停机`() {
        val s2 = scan()
        repeat(40) { assertEquals(ScanAction.DragUp, s2.next(miss())) }
        assertEquals(ScanAction.Halt("助战列表拖了 40 次仍未到头"), s2.next(miss()))

        val s3 = scan()
        s3.next(miss())                 // DragUp（回顶第 1 下）
        assertEquals(ScanAction.DragDown, s3.next(miss(unchanged = true))) // 到顶，往下第 1 下
        repeat(39) { assertEquals(ScanAction.DragDown, s3.next(miss())) }
        assertEquals(ScanAction.Halt("助战列表拖了 40 次仍未到底"), s3.next(miss()))
    }

    /**
     * 决定 12 第 7 步：设了下限，名字职介星级都对、但等级 / 宝具不够（或读不出）的那位不点——宁可找不到，
     * 照常往下、刷新，刷新满 3 次停机；报文写明见过的那几位读到几级几宝（读过的才写）。
     */
    @Test
    fun `不够格的那位不点、刷新三次后停机报文带读到的等级宝具`() {
        val strict = resolveSupportTarget(
            ServantRef(1, "伊丽莎白·巴托里", ServantClass.LANCER, 5, support = true, minLevel = 100, minNp = 2),
            all,
        ) as SupportTarget.Ok
        val s = SupportScan(strict, byId, strict.display)
        fun eli(y: Float, level: Int?, np: Int?) = ScreenEntry(
            EntryReading(setOf(18, 457), ServantClass.LANCER, 5, npc = false, level = level, np = np),
            0.42f to y,
            "伊丽莎白·巴托里",
        )
        fun screen(unchanged: Boolean) = ScreenReading(listOf(eli(0.3f, 90, 1), eli(0.6f, null, 3), other(0.85f)), unchanged)

        val actions = mutableListOf<ScanAction>()
        repeat(4) {
            actions += s.next(screen(false)) // 首屏 → DragDown
            actions += s.next(screen(true))  // 到底 → 刷新 / 第 4 次停机
        }
        assertTrue("一条都不点：$actions", actions.none { it is ScanAction.Tap })
        assertEquals(3, actions.count { it == ScanAction.Refresh })
        val halt = actions.last()
        check(halt is ScanAction.Halt) { "第 4 次需要刷新时应停机，实际 $halt" }
        val lines = halt.message.lines()
        assertEquals("刷新 3 次未见 伊丽莎白·巴托里（枪·5★·Lv≥100·宝具≥2）", lines[0])
        val rest = lines.drop(1).joinToString("\n")
        assertTrue(rest, rest.contains("伊丽莎白·巴托里（枪·5★）Lv90 宝具1"))
        assertTrue(rest, rest.contains("伊丽莎白·巴托里（枪·5★）Lv未读出 宝具3"))
        // 太公望按名字就不是，没读等级宝具，不写
        assertTrue(rest, rest.contains("太公望（术·5★）"))
        assertFalse(rest, rest.contains("太公望（术·5★）Lv"))
    }

    @Test
    fun `要求冠位时普通条目不点、停机报文标出冠位`() {
        val ciel = resolveSupportTarget(ServantRef(1, "谜之代行者C.I.E.L", support = true, grand = true), all) as SupportTarget.Ok
        assertEquals("谜之代行者C.I.E.L（月癌·冠位）", ciel.display)
        fun cielEntry(y: Float, grand: Boolean) = ScreenEntry(
            EntryReading(setOf(418), ServantClass.MOON_CANCER, 5, npc = false, grand = grand),
            0.42f to y,
            "星之希耶尔",
        )
        assertEquals(
            ScanAction.Tap(0.42f, 0.6f),
            SupportScan(ciel, byId, ciel.display).next(ScreenReading(listOf(cielEntry(0.3f, false), cielEntry(0.6f, true)), false)),
        )

        val s = SupportScan(ciel, byId, ciel.display)
        fun screen(unchanged: Boolean) = ScreenReading(listOf(cielEntry(0.3f, false), other(0.6f).let { it.copy(reading = it.reading.copy(grand = true)) }), unchanged)
        val actions = mutableListOf<ScanAction>()
        repeat(4) {
            actions += s.next(screen(false))
            actions += s.next(screen(true))
        }
        assertTrue(actions.none { it is ScanAction.Tap })
        val halt = actions.last()
        check(halt is ScanAction.Halt) { "应停机，实际 $halt" }
        assertTrue(halt.message, halt.message.contains("星之希耶尔（月癌·5★）；"))
        assertTrue(halt.message, halt.message.contains("太公望（术·5★·冠位）"))
    }
}
