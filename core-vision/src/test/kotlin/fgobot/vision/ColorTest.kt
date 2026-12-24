package fgobot.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorTest {

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun `纯红的色相为 0`() {
        val hsv = argbToHsv(argb(255, 0, 0))
        assertEquals(0f, hsv.h, 0.01f)
        assertEquals(1f, hsv.s, 0.01f)
        assertEquals(1f, hsv.v, 0.01f)
    }

    @Test
    fun `纯绿的色相为 120`() {
        assertEquals(120f, argbToHsv(argb(0, 255, 0)).h, 0.01f)
    }

    @Test
    fun `纯蓝的色相为 240`() {
        assertEquals(240f, argbToHsv(argb(0, 0, 255)).h, 0.01f)
    }

    @Test
    fun `灰色的饱和度为 0`() {
        assertEquals(0f, argbToHsv(argb(128, 128, 128)).s, 0.01f)
    }

    @Test
    fun `纯黑的明度为 0`() {
        assertEquals(0f, argbToHsv(argb(0, 0, 0)).v, 0.01f)
    }

    @Test
    fun `meanHsv 对单色区域返回该色`() {
        val f = Frame(4, 4, IntArray(16) { argb(0, 0, 255) })
        val m = f.meanHsv(Roi(0f, 0f, 1f, 1f))
        assertEquals(240f, m.h, 0.5f)
        assertEquals(1f, m.s, 0.01f)
    }

    @Test
    fun `meanHsv 跨越色相 0 度边界时不会得到互补色`() {
        // 一半 359 度、一半 1 度，正确答案是 0 度附近；算术平均会错成 180 度
        val a = argb(255, 0, 4)   // 约 359 度
        val b = argb(255, 4, 0)   // 约 1 度
        val f = Frame(2, 1, intArrayOf(a, b))
        val m = f.meanHsv(Roi(0f, 0f, 1f, 1f))
        val distanceToZero = minOf(m.h, 360f - m.h)
        assertTrue("色相应落在 0 度附近，实际 ${m.h}", distanceToZero < 5f)
    }

    @Test
    fun `meanValue 返回区域平均明度`() {
        val f = Frame(4, 4, IntArray(16) { argb(128, 128, 128) })
        assertEquals(128f / 255f, f.meanValue(Roi(0f, 0f, 1f, 1f)), 0.01f)
    }

    @Test
    fun `meanValue 对全黑与全白给出 0 与 1`() {
        assertEquals(0f, Frame(2, 2, IntArray(4) { argb(0, 0, 0) }).meanValue(Roi(0f, 0f, 1f, 1f)), 0.001f)
        assertEquals(1f, Frame(2, 2, IntArray(4) { argb(255, 255, 255) }).meanValue(Roi(0f, 0f, 1f, 1f)), 0.001f)
    }

    @Test
    fun `meanValue 拒绝非正的步长`() {
        val f = Frame(2, 2, IntArray(4))
        assertThrows(IllegalArgumentException::class.java) { f.meanValue(Roi(0f, 0f, 1f, 1f), step = 0) }
    }

    @Test
    fun `meanHsv 忽略低饱和像素对色相的干扰`() {
        // 三个灰像素 + 一个纯蓝像素，色相应由蓝主导
        val gray = argb(128, 128, 128)
        val blue = argb(0, 0, 255)
        val f = Frame(2, 2, intArrayOf(gray, gray, gray, blue))
        val m = f.meanHsv(Roi(0f, 0f, 1f, 1f))
        assertEquals(240f, m.h, 5f)
    }

    @Test
    fun `meanValue 步长参数确实影响采样结果`() {
        // 交替黑白列：step=1 采样全部像素，step=2 仅采样黑列
        // step=1: pixels[0,1,2,3] = [black, white, black, white] => 平均 0.5
        // step=2: pixels[0,2] = [black, black] => 平均 0.0
        val black = argb(0, 0, 0)
        val white = argb(255, 255, 255)
        val f = Frame(4, 1, intArrayOf(black, white, black, white))
        val full = f.meanValue(Roi(0f, 0f, 1f, 1f), step = 1)
        val sampled = f.meanValue(Roi(0f, 0f, 1f, 1f), step = 2)
        assertEquals(0.5f, full, 0.001f)
        assertEquals(0.0f, sampled, 0.001f)
        assertTrue("step 参数必须影响采样", full != sampled)
    }

    @Test
    fun `meanSaturation 返回区域平均饱和度`() {
        val f = Frame(2, 2, IntArray(4) { argb(0, 0, 255) }) // 纯蓝，S=1
        assertEquals(1f, f.meanSaturation(Roi(0f, 0f, 1f, 1f)), 0.01f)
    }

    @Test
    fun `meanSaturation 对灰色与黑色给出 0`() {
        assertEquals(0f, Frame(2, 2, IntArray(4) { argb(128, 128, 128) }).meanSaturation(Roi(0f, 0f, 1f, 1f)), 0.001f)
        // 纯黑 max=0，需避免除零：定义为 0 而非 NaN
        assertEquals(0f, Frame(2, 2, IntArray(4) { argb(0, 0, 0) }).meanSaturation(Roi(0f, 0f, 1f, 1f)), 0.001f)
    }

    @Test
    fun `meanSaturation 拒绝非正的步长`() {
        val f = Frame(2, 2, IntArray(4))
        assertThrows(IllegalArgumentException::class.java) { f.meanSaturation(Roi(0f, 0f, 1f, 1f), step = -1) }
    }

    @Test
    fun `meanSaturation 步长参数确实影响采样结果`() {
        // 交替纯色列：step=1 采样全部像素，step=2 仅采样第一列颜色
        // 第一列纯蓝 S=1，第二列灰色 S=0
        // step=1: [蓝,灰,蓝,灰] => 平均 0.5；step=2: [蓝,蓝] => 平均 1.0
        val blue = argb(0, 0, 255)
        val gray = argb(128, 128, 128)
        val f = Frame(4, 1, intArrayOf(blue, gray, blue, gray))
        val full = f.meanSaturation(Roi(0f, 0f, 1f, 1f), step = 1)
        val sampled = f.meanSaturation(Roi(0f, 0f, 1f, 1f), step = 2)
        assertEquals(0.5f, full, 0.001f)
        assertEquals(1.0f, sampled, 0.001f)
        assertTrue("step 参数必须影响采样", full != sampled)
    }
}
