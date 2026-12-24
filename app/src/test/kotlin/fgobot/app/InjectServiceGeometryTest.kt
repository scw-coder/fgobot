package fgobot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class InjectServiceGeometryTest {

    @Test
    fun `归一化坐标按屏幕尺寸换算`() {
        val (x, y) = InjectGeometry.toPixels(0.5f, 0.25f, 2376, 1080)
        assertEquals(1187.5f, x, 0.01f)
        assertEquals(269.75f, y, 0.01f)
    }

    /** 横竖屏换算必须各自用对应的边，用错会整体偏移（Plan 1 的朝向 bug 是同类问题）。 */
    @Test
    fun `竖屏尺寸下换算同样正确`() {
        val (x, y) = InjectGeometry.toPixels(0.5f, 0.25f, 1080, 2376)
        assertEquals(539.5f, x, 0.01f)
        assertEquals(593.75f, y, 0.01f)
    }

    @Test
    fun `边界坐标不越界`() {
        val (x0, y0) = InjectGeometry.toPixels(0f, 0f, 2376, 1080)
        assertEquals(0f, x0, 0.01f)
        assertEquals(0f, y0, 0.01f)
        val (x1, y1) = InjectGeometry.toPixels(1f, 1f, 2376, 1080)
        // 最后一个像素是 w-1，不能是 w——落在屏幕外的手势会被系统丢弃。
        // 容差原为 1.01f：那个量级刚好能放过"多算了 1px"（即误用 nx*w）的回归，
        // 这条测试本该是专门防这个错的，容差比它要防的错还宽就失去意义了，
        // 收紧到 0.01f（两个期望值本就是整数，float 精确表示，不会因此变脆）。
        assertEquals(2375f, x1, 0.01f)
        assertEquals(1079f, y1, 0.01f)
    }

    /**
     * 四个方向都要有一条，否则把 `require` 削成单边（如只留 `nx >= 0f`）能存活——
     * 那正是本项目「假测试」形态里最常见的一种：测试绿着，它声称守的那半条边没人守。
     */
    @Test
    fun `越界的归一化坐标被拒绝`() {
        listOf(
            -0.1f to 0.5f, // nx 下界
            1.1f to 0.5f, // nx 上界
            0.5f to -0.1f, // ny 下界
            0.5f to 1.5f, // ny 上界
        ).forEach { (nx, ny) ->
            try {
                InjectGeometry.toPixels(nx, ny, 2376, 1080)
                fail("($nx, $ny) 应当被拒绝——越界坐标打出去会被系统静默丢弃，很难查")
            } catch (e: IllegalArgumentException) {
                // ok
            }
        }
        // tapStroke 是真正的调用入口，必须确认这道拦截没在它那一层被绕过去。
        try {
            InjectGeometry.tapStroke(1.1f, 0.5f, 2376, 1080)
            fail("tapStroke 也必须拒绝越界坐标")
        } catch (e: IllegalArgumentException) {
            // ok
        }
    }

    @Test
    fun `笔画起点就是落点`() {
        val s = InjectGeometry.tapStroke(0.5f, 0.25f, 2376, 1080)
        assertEquals(1187.5f, s.startX, 0.01f)
        assertEquals(269.75f, s.startY, 0.01f)
    }

    /**
     * 屏幕中部：1px 朝外画即可，两端都离边界远得很。
     * 这条钉住"默认方向是 +1"，防止有人为了省事把方向逻辑整体倒过来。
     */
    @Test
    fun `屏幕中部的笔画朝外画`() {
        val s = InjectGeometry.tapStroke(0.5f, 0.25f, 2376, 1080)
        assertEquals(1188.5f, s.endX, 0.01f)
        assertEquals(270.75f, s.endY, 0.01f)
        assertStrokeIsOnePixelInside(s, 2376, 1080)
    }

    /**
     * 右下角是这条规则唯一存在的理由：落点已经被钉在 `w-1`（屏内最后一列），
     * 终点再 +1 就落到 `w`——屏外，整个手势会被系统静默丢弃，症状与"游戏在过滤
     * 注入事件"一模一样。所以贴边时必须朝屏内画。
     */
    @Test
    fun `右下角的笔画朝屏内画`() {
        val s = InjectGeometry.tapStroke(1f, 1f, 2376, 1080)
        assertEquals(2375f, s.startX, 0.01f)
        assertEquals(1079f, s.startY, 0.01f)
        assertEquals(2374f, s.endX, 0.01f)
        assertEquals(1078f, s.endY, 0.01f)
        assertStrokeIsOnePixelInside(s, 2376, 1080)
    }

    /** 夹取必须双向：左上角若照搬"朝屏内 = 减 1"就会落到 -1，同样出屏。 */
    @Test
    fun `左上角的笔画不落到负数`() {
        val s = InjectGeometry.tapStroke(0f, 0f, 2376, 1080)
        assertEquals(0f, s.startX, 0.01f)
        assertEquals(0f, s.startY, 0.01f)
        assertEquals(1f, s.endX, 0.01f)
        assertEquals(1f, s.endY, 0.01f)
        assertStrokeIsOnePixelInside(s, 2376, 1080)
    }

    /**
     * 紧挨边界的前一格：终点正好落在 `w-1` 上，仍在屏内，所以应当照常朝外画。
     * 用 5x5 这种小尺寸是为了让 `w-1=4`、`0.75*4=3` 都是 float 能精确表示的整数，
     * 边界情形不被大数的浮点误差糊掉（2376 那边 `nx` 取不到能精确落在 w-2 的值）。
     */
    @Test
    fun `贴边前一格仍朝外画`() {
        val s = InjectGeometry.tapStroke(0.75f, 0.75f, 5, 5)
        assertEquals(3f, s.startX, 0.01f)
        assertEquals(4f, s.endX, 0.01f)
        assertEquals(4f, s.endY, 0.01f)
        assertStrokeIsOnePixelInside(s, 5, 5)
    }

    /**
     * 两条不变量一起断言：两个端点都在屏内，且笔画长度恰为 1px。
     * 长度这一半同样重要——放大到 touch slop 以上，游戏收到的就是拖拽而不是点击了。
     */
    private fun assertStrokeIsOnePixelInside(s: InjectGeometry.TapStroke, w: Int, h: Int) {
        listOf("起点X" to s.startX, "终点X" to s.endX).forEach { (name, v) ->
            assertTrue("$name=$v 出屏（允许 0..${w - 1}）", v >= 0f && v <= w - 1)
        }
        listOf("起点Y" to s.startY, "终点Y" to s.endY).forEach { (name, v) ->
            assertTrue("$name=$v 出屏（允许 0..${h - 1}）", v >= 0f && v <= h - 1)
        }
        assertEquals("笔画 X 方向长度必须是 1px", 1f, kotlin.math.abs(s.endX - s.startX), 0.01f)
        assertEquals("笔画 Y 方向长度必须是 1px", 1f, kotlin.math.abs(s.endY - s.startY), 0.01f)
    }

    // ---- 滑动（spec 决定 5）----

    /** 两端各自走 toPixels，期望值同上按 n*(size-1) 手算。 */
    @Test
    fun `滑动两端换算成像素`() {
        val s = InjectGeometry.swipeStroke(0.5f, 0.75f, 0.25f, 0.25f, 2376, 1080)
        assertEquals(1187.5f, s.x1, 0.01f) // 0.5*2375
        assertEquals(809.25f, s.y1, 0.01f) // 0.75*1079
        assertEquals(593.75f, s.x2, 0.01f) // 0.25*2375
        assertEquals(269.75f, s.y2, 0.01f) // 0.25*1079
        // 两端都要过越界拦截，只拦一端的话另一端出屏照样被系统静默丢弃。
        listOf(
            floatArrayOf(1.1f, 0.5f, 0.5f, 0.2f),
            floatArrayOf(0.5f, 0.8f, 0.5f, -0.1f),
        ).forEach { (a, b, c, d) ->
            try {
                InjectGeometry.swipeStroke(a, b, c, d, 2376, 1080)
                fail("($a, $b)→($c, $d) 有一端越界，应当被拒绝")
            } catch (e: IllegalArgumentException) {
                // ok
            }
        }
    }

    @Test
    fun `零位移的滑动被拒`() {
        listOf(
            floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f), // 零位移
            floatArrayOf(0.5f, 0.5f, 0.5f, 0.5625f), // 纵向 8 px
        ).forEach { (a, b, c, d) ->
            try {
                InjectGeometry.swipeStroke(a, b, c, d, 97, 129)
                fail("($a, $b)→($c, $d) 位移不足 20 px，等于一次点击，必须被拒")
            } catch (e: IllegalArgumentException) {
                // ok
            }
        }
        val s = InjectGeometry.swipeStroke(0.5f, 0.5f, 0.625f, 0.625f, 97, 129)
        assertEquals(48f, s.x1, 0.01f)
        assertEquals(60f, s.x2, 0.01f)
        assertEquals(64f, s.y1, 0.01f)
        assertEquals(80f, s.y2, 0.01f)
    }
}
