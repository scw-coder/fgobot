package fgobot.vision

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class TemplateIOTest {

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
