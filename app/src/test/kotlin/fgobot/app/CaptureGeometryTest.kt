package fgobot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 覆盖 [captureSizeChanged] 的边界情况——这是「屏幕朝向变化时要不要重建
 * VirtualDisplay」这个决策唯一的判断依据。
 */
class CaptureGeometryTest {

    @Test
    fun `完全没变时不需要重建`() {
        assertFalse(captureSizeChanged(currentWidth = 1080, currentHeight = 2376, newWidth = 1080, newHeight = 2376))
    }

    @Test
    fun `只有宽变化也需要重建`() {
        assertTrue(captureSizeChanged(currentWidth = 1080, currentHeight = 2376, newWidth = 2376, newHeight = 2376))
    }

    @Test
    fun `只有高变化也需要重建`() {
        assertTrue(captureSizeChanged(currentWidth = 1080, currentHeight = 2376, newWidth = 1080, newHeight = 1080))
    }

    @Test
    fun `横竖屏互换触发重建`() {
        assertTrue(captureSizeChanged(currentWidth = 1080, currentHeight = 2376, newWidth = 2376, newHeight = 1080))
    }

    @Test
    fun `初始状态0x0与任何真实尺寸都算变化`() {
        assertTrue(captureSizeChanged(currentWidth = 0, currentHeight = 0, newWidth = 1080, newHeight = 2376))
    }

    // ---- HollowWatch：透明画面持续够久才算残帧 ----

    @Test
    fun `切走时一闪而过的透明帧不算残帧`() {
        val w = HollowWatch()
        assertFalse(w.onFrame(hollow = true, nowMs = 0))
        assertFalse(w.onFrame(hollow = true, nowMs = 100))
        assertFalse(w.onFrame(hollow = true, nowMs = 200))
        assertFalse(w.stuck)
        // 5 s 后切回来，进场动画头一帧又是透明的：中间断了这么久，不能接着上一段算
        assertFalse(w.onFrame(hollow = true, nowMs = 5200))
        assertFalse(w.stuck)
    }

    @Test
    fun `透明帧连续 2 秒算残帧且只报一次`() {
        val w = HollowWatch()
        val fired = (0..25).map { w.onFrame(hollow = true, nowMs = it * 100L) }
        assertEquals("恰好在第 2 秒报一次", listOf(20), fired.indices.filter { fired[it] })
        assertTrue(w.stuck)
    }

    @Test
    fun `正常帧打断计时并解除残帧`() {
        val w = HollowWatch()
        (0..20).forEach { w.onFrame(hollow = true, nowMs = it * 100L) }
        assertTrue(w.stuck)
        assertFalse(w.onFrame(hollow = false, nowMs = 2100))
        assertFalse(w.stuck)
        val fired = (22..42).map { w.onFrame(hollow = true, nowMs = it * 100L) }
        assertEquals("从 2.2 s 重新计时，满 2 秒（4.2 s）再报", listOf(42), (22..42).filterIndexed { i, _ -> fired[i] })
    }

    @Test
    fun `重置后同一段残帧能再报一次`() {
        val w = HollowWatch()
        (0..20).forEach { w.onFrame(hollow = true, nowMs = it * 100L) }
        w.reset()
        assertFalse(w.stuck)
        val fired = (21..41).map { w.onFrame(hollow = true, nowMs = it * 100L) }
        assertEquals(listOf(41), (21..41).filterIndexed { i, _ -> fired[i] })
    }
}
