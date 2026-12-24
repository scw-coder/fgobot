package fgobot.app

import fgobot.vision.Frame
import org.junit.Assert.assertEquals
import org.junit.Test

class RgbaConverterTest {

    @Test
    fun `RGBA 字节序被正确转成 ARGB 打包整数`() {
        // 一个像素：R=0x12 G=0x34 B=0x56 A=0x78
        val bytes = byteArrayOf(0x12, 0x34, 0x56, 0x78)
        val frame = RgbaConverter.toFrame(bytes, width = 1, height = 1, rowStride = 4, pixelStride = 4)
        assertEquals(0x78123456.toInt(), frame.pixel(0, 0))
    }

    @Test
    fun `红色不会被读成蓝色`() {
        // 纯红 RGBA = FF 00 00 FF。若字节序处理错误会读成纯蓝，导致卡型识别全错。
        val bytes = byteArrayOf(0xFF.toByte(), 0, 0, 0xFF.toByte())
        val frame = RgbaConverter.toFrame(bytes, 1, 1, 4, 4)
        val p = frame.pixel(0, 0)
        assertEquals("R 通道", 0xFF, (p shr 16) and 0xFF)
        assertEquals("G 通道", 0x00, (p shr 8) and 0xFF)
        assertEquals("B 通道", 0x00, p and 0xFF)
    }

    @Test
    fun `行填充被正确跳过`() {
        // 2x2 图像，每行有 8 字节填充：rowStride = 2*4 + 8 = 16
        val width = 2
        val height = 2
        val rowStride = 16
        val bytes = ByteArray(rowStride * height)

        // 第 0 行两个像素：(1,2,3,255) 与 (4,5,6,255)
        intArrayOf(1, 2, 3, 255, 4, 5, 6, 255).forEachIndexed { i, v -> bytes[i] = v.toByte() }
        // 第 1 行两个像素：(7,8,9,255) 与 (10,11,12,255)，从 rowStride 处开始
        intArrayOf(7, 8, 9, 255, 10, 11, 12, 255).forEachIndexed { i, v -> bytes[rowStride + i] = v.toByte() }
        // 填充区填入垃圾值，若被误读会立刻暴露
        for (i in 8 until 16) bytes[i] = 0x7F
        for (i in rowStride + 8 until rowStride + 16) bytes[i] = 0x7F

        val frame = RgbaConverter.toFrame(bytes, width, height, rowStride, pixelStride = 4)

        assertEquals(0xFF010203.toInt(), frame.pixel(0, 0))
        assertEquals(0xFF040506.toInt(), frame.pixel(1, 0))
        assertEquals(0xFF070809.toInt(), frame.pixel(0, 1))
        assertEquals(0xFF0A0B0C.toInt(), frame.pixel(1, 1))
    }

    @Test
    fun `无填充时也能正确转换`() {
        val bytes = ByteArray(2 * 1 * 4)
        intArrayOf(1, 2, 3, 255, 4, 5, 6, 255).forEachIndexed { i, v -> bytes[i] = v.toByte() }
        val frame: Frame = RgbaConverter.toFrame(bytes, 2, 1, rowStride = 8, pixelStride = 4)
        assertEquals(0xFF010203.toInt(), frame.pixel(0, 0))
        assertEquals(0xFF040506.toInt(), frame.pixel(1, 0))
    }

    @Test
    fun `缓冲区过短时抛异常而非越界崩溃`() {
        try {
            RgbaConverter.toFrame(ByteArray(4), width = 2, height = 2, rowStride = 8, pixelStride = 4)
            throw AssertionError("应当抛出 IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertEquals(true, e.message!!.contains("缓冲区"))
        }
    }
}
