package fgobot.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FrameTest {

    @Test
    fun `Frame 拒绝像素数与宽高不符的输入`() {
        assertThrows(IllegalArgumentException::class.java) {
            Frame(width = 2, height = 2, pixels = IntArray(3))
        }
    }

    @Test
    fun `pixel 按行主序取值`() {
        // 2x2：左上 0xFF000001，右上 0xFF000002，左下 0xFF000003，右下 0xFF000004
        val f = Frame(2, 2, intArrayOf(0xFF000001.toInt(), 0xFF000002.toInt(), 0xFF000003.toInt(), 0xFF000004.toInt()))
        assertEquals(0xFF000001.toInt(), f.pixel(0, 0))
        assertEquals(0xFF000002.toInt(), f.pixel(1, 0))
        assertEquals(0xFF000003.toInt(), f.pixel(0, 1))
        assertEquals(0xFF000004.toInt(), f.pixel(1, 1))
    }

    @Test
    fun `Roi 归一化坐标换算成像素矩形`() {
        val r = Roi(x = 0.5f, y = 0.25f, w = 0.25f, h = 0.5f).toPixels(frameW = 2376, frameH = 1080)
        assertEquals(1188, r.left)
        assertEquals(270, r.top)
        assertEquals(594, r.width)
        assertEquals(540, r.height)
    }

    @Test
    fun `Roi 宽高向下取整为 0 时至少保留 1 像素`() {
        val r = Roi(0f, 0f, 0.0001f, 0.0001f).toPixels(100, 100)
        assertEquals(1, r.width)
        assertEquals(1, r.height)
    }

    @Test
    fun `crop 取出左上角 1x1`() {
        val f = Frame(2, 2, intArrayOf(11, 12, 13, 14))
        val sub = f.crop(Roi(0f, 0f, 0.5f, 0.5f))
        assertEquals(1, sub.width)
        assertEquals(1, sub.height)
        assertEquals(11, sub.pixel(0, 0))
    }

    @Test
    fun `crop 取出右下角 1x1`() {
        val f = Frame(2, 2, intArrayOf(11, 12, 13, 14))
        val sub = f.crop(Roi(0.5f, 0.5f, 0.5f, 0.5f))
        assertEquals(14, sub.pixel(0, 0))
    }

    @Test
    fun `crop 越界时抛异常而非静默裁剪`() {
        val f = Frame(2, 2, IntArray(4))
        assertThrows(IllegalArgumentException::class.java) {
            f.crop(Roi(0.9f, 0.9f, 0.5f, 0.5f))
        }
    }

    @Test
    fun `crop 对负的 x 抛异常`() {
        val f = Frame(100, 100, IntArray(100 * 100))
        assertThrows(IllegalArgumentException::class.java) {
            f.crop(Roi(-0.1f, 0f, 0.5f, 0.5f))
        }
    }

    @Test
    fun `crop 对负的 y 抛异常`() {
        val f = Frame(100, 100, IntArray(100 * 100))
        assertThrows(IllegalArgumentException::class.java) {
            f.crop(Roi(0f, -0.1f, 0.5f, 0.5f))
        }
    }

    @Test
    fun `crop 对负的 w 抛异常`() {
        val f = Frame(100, 100, IntArray(100 * 100))
        assertThrows(IllegalArgumentException::class.java) {
            f.crop(Roi(0.5f, 0.5f, -0.1f, 0.1f))
        }
    }

    @Test
    fun `crop 对负的 h 抛异常`() {
        val f = Frame(100, 100, IntArray(100 * 100))
        assertThrows(IllegalArgumentException::class.java) {
            f.crop(Roi(0.5f, 0.5f, 0.1f, -0.1f))
        }
    }
}
