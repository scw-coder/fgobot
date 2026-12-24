package fgobot.app

import fgobot.vision.Frame
import java.nio.ByteBuffer

/** 只复用拷贝图像的中间字节区；输出 Frame 的像素始终独立，前帧/异步读图不会被覆盖。 */
internal class RgbaFrameDecoder(private val allocate: (Int) -> ByteArray = { ByteArray(it) }) {
    private var scratch = ByteArray(0)

    @Synchronized
    fun decode(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): Frame {
        val size = buffer.remaining()
        val required = rowStride * (height - 1) + pixelStride * width
        // 必须检查本帧真实字节数，不能让旧的大缓冲区掩盖截断帧。
        require(size >= required) { "缓冲区过短：$size 字节，需要至少 $required" }
        if (scratch.size < size) scratch = allocate(size)
        buffer.get(scratch, 0, size)
        return RgbaConverter.toFrame(scratch, width, height, rowStride, pixelStride)
    }

    /** 采集停止或画布重建时释放容量，不跨采集会话持有整屏字节区。 */
    @Synchronized
    fun clear() { scratch = ByteArray(0) }
}
