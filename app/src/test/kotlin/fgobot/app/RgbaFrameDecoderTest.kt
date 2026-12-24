package fgobot.app

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class RgbaFrameDecoderTest {
    @Test
    fun sameSizeFramesReuseScratchButKeepIndependentPixels() {
        val allocations = mutableListOf<Int>()
        val decoder = RgbaFrameDecoder { size -> allocations += size; ByteArray(size) }
        val first = decoder.decode(ByteBuffer.wrap(byteArrayOf(1, 2, 3, -1)), 1, 1, 4, 4)
        repeat(100) { i ->
            val next = decoder.decode(ByteBuffer.wrap(byteArrayOf(i.toByte(), 5, 6, -1)), 1, 1, 4, 4)
            assertNotSame(first.pixels, next.pixels)
            assertEquals(0xff010203.toInt(), first.pixel(0, 0))
            assertEquals(i, (next.pixel(0, 0) ushr 16) and 255)
        }
        assertEquals(listOf(4), allocations)
    }

    @Test
    fun paddedRowsAndPositionMatchOriginalConversion() {
        val bytes = ByteArray(40) { (it * 7).toByte() }
        val buffer = ByteBuffer.wrap(bytes).apply { position(4); limit(28) }
        val expected = RgbaConverter.toFrame(bytes.copyOfRange(4, 28), 2, 2, 16, 4)
        val actual = RgbaFrameDecoder().decode(buffer, 2, 2, 16, 4)
        assertArrayEquals(expected.pixels, actual.pixels)
        assertEquals(28, buffer.position())
    }

    @Test
    fun growthShrinkAndClearDoNotRetainWrongFrameOrHideTruncation() {
        val allocations = mutableListOf<Int>()
        val decoder = RgbaFrameDecoder { size -> allocations += size; ByteArray(size) }
        decoder.decode(ByteBuffer.wrap(ByteArray(8)), 2, 1, 8, 4)
        val smaller = decoder.decode(ByteBuffer.wrap(byteArrayOf(1, 2, 3, -1)), 1, 1, 4, 4)
        assertEquals(0xff010203.toInt(), smaller.pixel(0, 0))
        assertEquals(listOf(8), allocations)
        assertThrows(IllegalArgumentException::class.java) {
            decoder.decode(ByteBuffer.wrap(ByteArray(4)), 2, 1, 8, 4)
        }
        decoder.clear()
        decoder.decode(ByteBuffer.wrap(ByteArray(4)), 1, 1, 4, 4)
        decoder.decode(ByteBuffer.wrap(ByteArray(16)), 2, 2, 8, 4)
        assertEquals(listOf(8, 4, 16), allocations)
        assertEquals(0xff010203.toInt(), smaller.pixel(0, 0))
    }

    @Test
    fun fullResolutionOutputMatchesOriginalForBothOrientations() {
        val decoder = RgbaFrameDecoder()
        for ((w, h) in listOf(2376 to 1080, 1080 to 2376)) {
            val stride = w * 4 + 32
            val bytes = ByteArray(stride * h) { (it * 31).toByte() }
            val expected = RgbaConverter.toFrame(bytes, w, h, stride, 4)
            val actual = decoder.decode(ByteBuffer.wrap(bytes), w, h, stride, 4)
            assertArrayEquals(expected.pixels, actual.pixels)
        }
    }
}
