package fgobot.vision

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class TemplateIOTest {

    @Test
    fun `切换数据源后同一识别器重载原图和缩放缓存`() {
        val template = ScaledTemplate("test.tpl")
        val half = Frame(Rois.REFERENCE_WIDTH / 2, Rois.REFERENCE_HEIGHT / 2,
            IntArray(Rois.REFERENCE_WIDTH * Rois.REFERENCE_HEIGHT / 4))
        try {
            for (pixel in listOf(0xff000000.toInt(), 0xffffffff.toInt())) {
                val data = ByteArrayOutputStream()
                TemplateIO.write(data, Frame(4, 4, IntArray(16) { pixel }))
                TemplateIO.setResourceOpener { data.toByteArray().inputStream() }
                assertEquals(pixel, template.forFrame(half).pixels.first())
            }
        } finally {
            TemplateIO.setResourceOpener { path -> checkNotNull(javaClass.classLoader.getResourceAsStream(path)) }
        }
    }

    @Test
    fun `写出再读回得到相同的 Frame`() {
        val original = Frame(3, 2, intArrayOf(1, 2, 3, 4, 5, 6))
        val buf = ByteArrayOutputStream()
        TemplateIO.write(buf, original)

        val restored = TemplateIO.read(ByteArrayInputStream(buf.toByteArray()))

        assertEquals(3, restored.width)
        assertEquals(2, restored.height)
        assertArrayEquals(original.pixels, restored.pixels)
    }

    @Test
    fun `读取非法魔数时抛异常`() {
        val garbage = ByteArrayInputStream(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 1))
        assertThrows(IllegalArgumentException::class.java) {
            TemplateIO.read(garbage)
        }
    }
}
