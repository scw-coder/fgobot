package fgobot.app

import fgobot.vision.Frame

object RgbaConverter {

    fun toFrame(
        bytes: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
    ): Frame {
        val required = rowStride * (height - 1) + pixelStride * width
        require(bytes.size >= required) {
            "缓冲区过短：${bytes.size} 字节，需要至少 $required"
        }

        val pixels = IntArray(width * height)
        var out = 0
        for (y in 0 until height) {
            var offset = y * rowStride
            for (x in 0 until width) {
                // ImageReader 的 RGBA_8888 是 R,G,B,A 的字节顺序；Frame 要的是 ARGB 打包整数。
                // 弄反会把红蓝通道调换，色相判定全盘失效。
                val r = bytes[offset].toInt() and 0xFF
                val g = bytes[offset + 1].toInt() and 0xFF
                val b = bytes[offset + 2].toInt() and 0xFF
                val a = bytes[offset + 3].toInt() and 0xFF
                pixels[out++] = (a shl 24) or (r shl 16) or (g shl 8) or b
                offset += pixelStride
            }
            // 每行末尾的 rowStride - pixelStride * width 个字节是填充，跳过。
            // 不跳会导致画面逐行斜切。
        }
        return Frame(width, height, pixels)
    }
}
