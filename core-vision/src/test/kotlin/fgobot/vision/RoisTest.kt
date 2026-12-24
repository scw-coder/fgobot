package fgobot.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 卡位函数各自独立的越界校验测试。
 *
 * Task 5 review 指出：CardTypeReader.readSlot 的 require(slot in 1..5) 被
 * Rois.cardTypeProbe 内部同款 require 兜底，单独改坏前者不会有任何测试变红。
 * 这里给 Rois 的每个卡位函数各钉一条独立测试，让每层校验各有各的测试盯着。
 */
class RoisTest {

    @Test
    fun `commandCard slot 为 0 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.commandCard(0) }
    }

    @Test
    fun `commandCard slot 为 6 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.commandCard(6) }
    }

    @Test
    fun `cardTypeProbe slot 为 0 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.cardTypeProbe(0) }
    }

    @Test
    fun `cardTypeProbe slot 为 6 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.cardTypeProbe(6) }
    }

    @Test
    fun `cardPortrait slot 为 0 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.cardPortrait(0) }
    }

    @Test
    fun `cardPortrait slot 为 6 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.cardPortrait(6) }
    }

    @Test
    fun `nobleCard slot 为 0 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.nobleCard(0) }
    }

    @Test
    fun `nobleCard slot 为 4 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.nobleCard(4) }
    }

    @Test
    fun `nobleCardProbe slot 为 0 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.nobleCardProbe(0) }
    }

    @Test
    fun `nobleCardProbe slot 为 4 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.nobleCardProbe(4) }
    }

    @Test
    fun `nobleCardTypeProbe slot 为 0 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.nobleCardTypeProbe(0) }
    }

    @Test
    fun `nobleCardTypeProbe slot 为 4 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.nobleCardTypeProbe(4) }
    }

    @Test
    fun `servantSkill servant 为 0 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.servantSkill(0, 1) }
    }

    @Test
    fun `servantSkill servant 为 4 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.servantSkill(4, 1) }
    }

    @Test
    fun `servantSkill slot 为 0 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.servantSkill(1, 0) }
    }

    @Test
    fun `servantSkill slot 为 4 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.servantSkill(1, 4) }
    }

    @Test
    fun `masterSkill slot 为 0 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.masterSkill(0) }
    }

    @Test
    fun `masterSkill slot 为 4 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.masterSkill(4) }
    }

    @Test
    fun `npGauge servant 为 0 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.npGauge(0) }
    }

    @Test
    fun `npGauge servant 为 4 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.npGauge(4) }
    }

    @Test
    fun `命令卡中心与实测卡框中心一致`() {
        val measured = listOf(419.5f, 803.5f, 1186f, 1573.5f, 1963f)
        for (s in 1..5) {
            val r = Rois.commandCard(s)
            assertEquals("卡 $s", measured[s - 1], (r.x + r.w / 2) * 2376, 3f)
        }
    }

    @Test
    fun `宝具卡中心与实测立绘中心一致`() {
        val measured = listOf(845f, 1191f, 1538f)
        for (s in 1..3) {
            val r = Rois.nobleCard(s)
            assertEquals("宝具槽 $s", measured[s - 1], (r.x + r.w / 2) * 2376, 3f)
        }
    }

    @Test
    fun `目标框三个槽位横向等距且不重叠`() {
        val boxes = (1..3).map { Rois.targetBox(it) }
        val centers = boxes.map { it.x + it.w / 2 }
        val gap1 = centers[1] - centers[0]
        val gap2 = centers[2] - centers[1]
        assertEquals("三个目标框应当等距", gap1, gap2, 0.002f)
        // 相邻框不能重叠，否则点第 2 个可能落在第 1 个上
        assertTrue("相邻目标框不得重叠", boxes[0].x + boxes[0].w < boxes[1].x)
        assertTrue("相邻目标框不得重叠", boxes[1].x + boxes[1].w < boxes[2].x)
    }

    @Test
    fun `目标框全部落在画面内`() {
        (1..3).forEach { t ->
            val r = Rois.targetBox(t)
            assertTrue("目标框 $t 越界: $r", r.x >= 0f && r.y >= 0f && r.x + r.w <= 1f && r.y + r.h <= 1f)
        }
    }

    @Test
    fun `目标框三个槽位钉在实测坐标字面量上`() {
        val r1 = Rois.targetBox(1)
        assertEquals(0.2399f, r1.x, 1e-4f)
        assertEquals(0.3620f, r1.y, 1e-4f)
        assertEquals(0.1200f, r1.w, 1e-4f)
        assertEquals(0.3300f, r1.h, 1e-4f)

        val r2 = Rois.targetBox(2)
        assertEquals(0.4373f, r2.x, 1e-4f)
        assertEquals(0.3620f, r2.y, 1e-4f)

        val r3 = Rois.targetBox(3)
        assertEquals(0.6347f, r3.x, 1e-4f)
        assertEquals(0.3620f, r3.y, 1e-4f)
    }

    @Test
    fun `目标框越界的槽位号被拒绝`() {
        listOf(0, 4).forEach { t ->
            try {
                Rois.targetBox(t)
                fail("槽位 $t 应当被拒绝")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.contains("1..3"))
            }
        }
    }

    // ---- 子项目 C：换人面板几何 ------------------------------------------

    /** 口径：两张 fixture 差分量出先发 2 标记中心 x=734、候补 1 标记中心 x=1334（2376 宽）。 */
    @Test
    fun `换人面板六张卡的中心在 2376 宽上落回实测像素`() {
        val expectedCx = listOf(434, 734, 1034, 1334, 1634, 1934)
        for (card in 1..6) {
            val r = Rois.orderCard(card).toPixels(2376, 1080)
            val cx = r.left + r.width / 2
            assertTrue("第 $card 张中心 $cx 应在 ${expectedCx[card - 1]}±3", kotlin.math.abs(cx - expectedCx[card - 1]) <= 3)
        }
    }

    @Test
    fun `选取标记窗与卡同中心且落在标题带`() {
        for (card in 1..6) {
            val m = Rois.orderPickMarker(card)
            val c = Rois.orderCard(card)
            assertEquals("第 $card 张标记与卡中心 x 不一致", c.x + c.w / 2, m.x + m.w / 2, 0.001f)
            assertTrue("标记窗顶边应在 0.20~0.22", m.y in 0.20f..0.22f)
        }
    }

    @Test
    fun `换人面板的几何函数拒绝越界卡号`() {
        listOf(0, 7).forEach { bad ->
            assertTrue(runCatching { Rois.orderCard(bad) }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { Rois.orderPickMarker(bad) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    /**
     * **比值判据成立的前提**：`OrderChangePanel.isConfirmEnabled` 拿
     * [Rois.ANCHOR_ORDER_TITLE] 区的平均 V 当分母，前提是任何一张卡被选中时
     * 「选取」标记都压不到这块标题上——压住了分母就跟着亮，比值失真。
     *
     * 为什么必须用纯算术钉：四张面板 fixture 里**没有一张选了先发 3**，
     * 而先发 3 的标记正是离锚点右沿最近的那一个（间隙 15px）。这道间隙从未被
     * 任何一张图观测过，只有算术能证明它还在。
     *
     * 判据用**轴分离**（x 区间不重叠 **或** y 区间不重叠），不能只比 x：
     * 标记窗纵向 ny 0.2083..0.3435 本来就盖住标题带 ny 0.212..0.242，
     * 这里的分离全部来自 x 轴，只比 x 的写法碰巧对、但立不住。
     * 归一化与 `toPixels(2376, 1080)` 两个空间各断言一遍。归一化上分离的两块，`toInt()`
     * 截断后在像素上必然也分离（floor 单调），像素那一遍单独变红的唯一可能是
     * `PixelRect` 对极窄 ROI 的 `coerceAtLeast(1)` 把宽度撑出去——留着它就是盯这一条。
     *
     * 测的是「标题 vs 每个标记」六对，不测标记彼此。
     */
    @Test
    fun `标题锚点与六个选取标记窗逐个不相交`() {
        val title = Rois.ANCHOR_ORDER_TITLE
        val pTitle = title.toPixels(2376, 1080)
        for (card in 1..6) {
            val marker = Rois.orderPickMarker(card)
            // 闭开区间：a 的右沿正好等于 b 的左沿算不相交
            val sepX = title.x + title.w <= marker.x || marker.x + marker.w <= title.x
            val sepY = title.y + title.h <= marker.y || marker.y + marker.h <= title.y
            assertTrue(
                "第 $card 张的选取标记窗与标题锚点在归一化空间相交：标题 $title，标记 $marker",
                sepX || sepY,
            )

            val pMarker = marker.toPixels(2376, 1080)
            val pSepX = pTitle.left + pTitle.width <= pMarker.left || pMarker.left + pMarker.width <= pTitle.left
            val pSepY = pTitle.top + pTitle.height <= pMarker.top || pMarker.top + pMarker.height <= pTitle.top
            assertTrue(
                "第 $card 张的选取标记窗与标题锚点在 2376x1080 像素空间相交：标题 $pTitle，标记 $pMarker",
                pSepX || pSepY,
            )
        }
    }

    // ---- 子项目 E：从者状态窗几何 ----------------------------------------

    @Test
    fun `servantPortrait servant 为 0 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.servantPortrait(0) }
    }

    @Test
    fun `servantPortrait servant 为 4 时抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { Rois.servantPortrait(4) }
    }

    @Test
    fun `头像点击区、状态窗关闭按钮与卡图参考区都落在画面内`() {
        val rois = (1..3).map { "头像 $it" to Rois.servantPortrait(it) } +
            listOf("DETAIL_CLOSE" to Rois.DETAIL_CLOSE, "DETAIL_ART_REF" to Rois.DETAIL_ART_REF)
        rois.forEach { (name, r) ->
            assertTrue("$name 越界: $r", r.x >= 0f && r.y >= 0f && r.x + r.w <= 1f && r.y + r.h <= 1f)
        }
    }

    @Test
    fun `三个头像点击区的中心在 2376x1080 上落回实测点击点`() {
        val measuredX = listOf(295, 771, 1247)
        for (s in 1..3) {
            val r = Rois.servantPortrait(s).toPixels(2376, 1080)
            val cx = r.left + r.width / 2
            val cy = r.top + r.height / 2
            assertTrue("头像 $s 中心 x $cx 应在 ${measuredX[s - 1]}±3", kotlin.math.abs(cx - measuredX[s - 1]) <= 3)
            assertTrue("头像 $s 中心 y $cy 应在 600±3", kotlin.math.abs(cy - 600) <= 3)
        }
    }

    // ---- 子项目 E：技能加速几何 ----------------------------------------------

    @Test
    fun `加速标记锚点与搜索窗钉在实测像素上且锚点在窗内`() {
        val a = Rois.ANCHOR_SPEEDUP_INDICATOR.toPixels(2376, 1080)
        val s = Rois.SEARCH_SPEEDUP_INDICATOR.toPixels(2376, 1080)
        assertEquals(PixelRect(left = 100, top = 235, width = 129, height = 45), a)
        assertEquals(PixelRect(left = 39, top = 189, width = 279, height = 139), s)
        assertTrue(
            "锚点 $a 必须整个落在搜索窗 $s 里",
            s.left <= a.left && s.top <= a.top &&
                a.left + a.width <= s.left + s.width && a.top + a.height <= s.top + s.height,
        )
        listOf(Rois.SPEED_UP_TAP, Rois.ANCHOR_SPEEDUP_INDICATOR, Rois.SEARCH_SPEEDUP_INDICATOR).forEach { r ->
            assertTrue("越界: $r", r.x >= 0f && r.y >= 0f && r.x + r.w <= 1f && r.y + r.h <= 1f)
        }
    }

    /**
     * E6：加速点早了、点晚了都会落在技能界面上，这时落点不能压着任何会打开界面、放出技能的框——
     * 三个头像、九个技能图标、攻击按钮、御主技能按钮与展开后的三个图标。纯算术钉住，防有人把落点
     * 挪到图标上。判据用轴分离（同 `标题锚点与六个选取标记窗逐个不相交`）。
     *
     * 只管得到 `Rois` 里有框的元素：战斗菜单按钮、攻击按钮旁的手牌预览扇没有框，它们离落点多远
     * 由 [Rois.SPEED_UP_TAP] 注释里的裁图核对说明。头像框也只是脸部的一小块点击区，不是整张立绘。
     */
    @Test
    fun `加速落点不压技能界面上会打开界面或放技能的框`() {
        val tap = Rois.SPEED_UP_TAP
        val clickable = (1..3).map { "头像 $it" to Rois.servantPortrait(it) } +
            (1..3).flatMap { s -> (1..3).map { k -> "技能 $s-$k" to Rois.servantSkill(s, k) } } +
            (1..3).map { "御主技能 $it" to Rois.masterSkill(it) } +
            listOf("攻击按钮" to Rois.ANCHOR_ATTACK, "御主技能按钮" to Rois.MASTER_BUTTON)
        clickable.forEach { (name, r) ->
            val sepX = tap.x + tap.w <= r.x || r.x + r.w <= tap.x
            val sepY = tap.y + tap.h <= r.y || r.y + r.h <= tap.y
            assertTrue("加速落点与$name 相交：落点 $tap，$name $r", sepX || sepY)
        }
    }
}
