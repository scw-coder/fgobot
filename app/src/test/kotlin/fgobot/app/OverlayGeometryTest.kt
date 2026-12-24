package fgobot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 覆盖 [clampOverlayPosition] 的边界收敛逻辑。纯 Kotlin 函数，不需要设备/模拟器，
 * 也是本任务里「悬浮窗不会被拖出屏幕」这条手工验证预期背后唯一能在本机跑起来的证据。
 */
class OverlayGeometryTest {

    @Test
    fun avoidSideCameraWithoutMovingClearHandles() {
        fun y(top: Int) = dockY(top, 174, 1080, 508, 572, 18)
        assertEquals(200, y(200))
        assertEquals(316, y(410))
        assertEquals(590, y(465))
        assertEquals(830, y(830))
    }

    @Test
    fun dockOnlyWhenReleasedNearASide() {
        assertEquals(DockSide.LEFT, dockSide(54, 180, 2256, 54))
        assertEquals(null, dockSide(55, 180, 2256, 54))
        assertEquals(DockSide.RIGHT, dockSide(2022, 180, 2256, 54))
        assertEquals(null, dockSide(2021, 180, 2256, 54))
    }

    @Test
    fun handleCanMoveVerticallyOrBackIntoScreen() {
        assertEquals(DockSide.LEFT, dockSide(0, 78, 1080, 54))
        assertEquals(DockSide.RIGHT, dockSide(1002, 78, 1080, 54))
        assertEquals(null, dockSide(839, 78, 1080, 54))
        assertEquals(null, dockSide(0, 0, 1080, 54))
        assertEquals(null, dockSide(0, 900, 840, 54))
    }

    @Test
    fun `屏幕内的正常拖动位置原样返回`() {
        val (x, y) = clampOverlayPosition(
            x = 100, y = 200, viewWidth = 150, viewHeight = 80,
            screenWidth = 1080, screenHeight = 2400,
        )
        assertEquals(100, x)
        assertEquals(200, y)
    }

    @Test
    fun `拖到左上角外侧夹到零`() {
        val (x, y) = clampOverlayPosition(
            x = -500, y = -300, viewWidth = 150, viewHeight = 80,
            screenWidth = 1080, screenHeight = 2400,
        )
        assertEquals(0, x)
        assertEquals(0, y)
    }

    @Test
    fun `拖到右下角外侧夹到屏幕减去自身尺寸`() {
        val (x, y) = clampOverlayPosition(
            x = 5000, y = 9000, viewWidth = 150, viewHeight = 80,
            screenWidth = 1080, screenHeight = 2400,
        )
        assertEquals(1080 - 150, x)
        assertEquals(2400 - 80, y)
    }

    @Test
    fun `恰好贴边不改变坐标`() {
        val (x, y) = clampOverlayPosition(
            x = 1080 - 150, y = 2400 - 80, viewWidth = 150, viewHeight = 80,
            screenWidth = 1080, screenHeight = 2400,
        )
        assertEquals(1080 - 150, x)
        assertEquals(2400 - 80, y)
    }

    @Test
    fun `视图尺寸未知时退化为只保证非负与不超出屏幕整体`() {
        val (x, y) = clampOverlayPosition(
            x = -50, y = 9000, viewWidth = 0, viewHeight = 0,
            screenWidth = 1080, screenHeight = 2400,
        )
        assertEquals(0, x)
        assertEquals(2400, y)
    }

    @Test
    fun `视图比屏幕本身还大时钳到零而不是负数`() {
        val (x, y) = clampOverlayPosition(
            x = 300, y = 300, viewWidth = 2000, viewHeight = 3000,
            screenWidth = 1080, screenHeight = 2400,
        )
        assertEquals(0, x)
        assertEquals(0, y)
    }

    // ---- isTapNotDrag ----
    //
    // 悬浮窗的圆点既要能拖、又要能点开。两者共用同一串触摸事件，区别只在
    // 「手指有没有真的移动过」——判别写错的症状是「想点它却把它拖走了」，
    // 或者「拖完手一松面板就展开了」，两种都很烦人且不易复现。

    @Test
    fun `手指没动是点击`() {
        assertTrue(isTapNotDrag(dx = 0, dy = 0, slop = 24))
    }

    @Test
    fun `位移小于阈值仍算点击`() {
        assertTrue("手抖几像素不该被当成拖动", isTapNotDrag(dx = 10, dy = -10, slop = 24))
    }

    @Test
    fun `横向超过阈值算拖动`() {
        assertFalse(isTapNotDrag(dx = 25, dy = 0, slop = 24))
    }

    @Test
    fun `纵向超过阈值算拖动`() {
        assertFalse(isTapNotDrag(dx = 0, dy = -25, slop = 24))
    }

    @Test
    fun `恰好等于阈值算点击而不是拖动`() {
        // 边界归属必须钉死：`>` 和 `>=` 写反了，恰好挪动 slop 像素时行为相反，
        // 而这正是"轻点时手指微动"最常落到的位移。
        assertTrue(isTapNotDrag(dx = 24, dy = 24, slop = 24))
        assertFalse(isTapNotDrag(dx = 25, dy = 24, slop = 24))
    }

    @Test
    fun `两个方向都小但合起来很大仍算点击`() {
        // 判据是「每个轴各自不超过 slop」，不是欧氏距离。写成距离判据会让
        // 对角线方向的容差莫名其妙地比横竖方向小，这里把选择钉住。
        assertTrue(isTapNotDrag(dx = 24, dy = 24, slop = 24))
    }

    // ---- nextMarqueeScroll ----
    //
    // 圆点里那行轴名自己滚，不用 TextView 的 MARQUEE——后者的速度是系统写死的，
    // 在 40dp 的圆里一格一格跳，看着像抽搐。自己滚就得自己管回卷，
    // 而回卷写错的症状恰恰也是"抽搐"（滚一半突然跳回去），所以钉在这里。

    @Test
    fun `文字放得下时不滚动，并用负偏移居中`() {
        // -(100-50)/2 = -25：scrollX 为负等于把内容往右推 25px，正好居中。
        // 不能靠 View 的水平 gravity 来居中——那会撞上 VERY_WIDE 那个坑，见实现注释。
        assertEquals(-25, nextMarqueeScroll(current = 0, textWidth = 50, viewWidth = 100, step = 1))
    }

    @Test
    fun `文字放得下时即使当前有偏移也回到居中位置`() {
        // 轴名从长换成短时会走到这里：不复位的话短名字会停在一个偏掉的位置上。
        assertEquals(-25, nextMarqueeScroll(current = 37, textWidth = 50, viewWidth = 100, step = 1))
    }

    @Test
    fun `文字放不下时按步长前进`() {
        assertEquals(11, nextMarqueeScroll(current = 10, textWidth = 300, viewWidth = 100, step = 1))
    }

    @Test
    fun `滚到文字末尾后从右边重新进入`() {
        // 回卷到 -viewWidth：文字整体挪到视图右侧之外，于是从右边缘再走进来。
        assertEquals(-100, nextMarqueeScroll(current = 299, textWidth = 300, viewWidth = 100, step = 1))
    }

    @Test
    fun `恰好到达文字宽度就回卷`() {
        // 边界归属：`>=` 写成 `>` 时会多滚一帧才回卷，肉眼看就是"顿一下"。
        assertEquals(-100, nextMarqueeScroll(current = 299, textWidth = 300, viewWidth = 100, step = 1))
        assertEquals(299, nextMarqueeScroll(current = 298, textWidth = 300, viewWidth = 100, step = 1))
    }

    @Test
    fun `步长大于一格也不会冲过回卷点`() {
        assertEquals(-100, nextMarqueeScroll(current = 295, textWidth = 300, viewWidth = 100, step = 8))
    }

    @Test
    fun `视图宽度还没量出来时不滚动`() {
        // 首帧布局完成之前 width 是 0，此时 textWidth > viewWidth 恒成立，
        // 不挡掉的话会拿一个没有意义的 0 宽度去算回卷点。
        assertEquals(0, nextMarqueeScroll(current = 5, textWidth = 300, viewWidth = 0, step = 1))
    }
}
