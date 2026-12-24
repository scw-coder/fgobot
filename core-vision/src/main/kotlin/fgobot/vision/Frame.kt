package fgobot.vision

/**
 * 一帧屏幕图像。
 *
 * @param pixels ARGB_8888 打包整数，行主序，长度必须等于 width * height。
 */
class Frame(val width: Int, val height: Int, val pixels: IntArray) {

    init {
        require(width > 0 && height > 0) { "尺寸必须为正：${width}x$height" }
        require(pixels.size == width * height) {
            "pixels.size=${pixels.size} 与 ${width}x${height}=${width * height} 不符"
        }
    }

    fun pixel(x: Int, y: Int): Int = pixels[y * width + x]
}

/** 归一化矩形，各分量取值 0.0~1.0，与分辨率无关。 */
data class Roi(val x: Float, val y: Float, val w: Float, val h: Float) {

    fun toPixels(frameW: Int, frameH: Int): PixelRect = PixelRect(
        left = (x * frameW).toInt(),
        top = (y * frameH).toInt(),
        // 极窄的 ROI 向下取整会变成 0，导致 Frame 构造失败；至少保留 1 像素
        width = (w * frameW).toInt().coerceAtLeast(1),
        height = (h * frameH).toInt().coerceAtLeast(1),
    )
}

data class PixelRect(val left: Int, val top: Int, val width: Int, val height: Int)

/**
 * 按归一化 ROI 裁出子图。
 *
 * 越界时抛异常而非静默裁剪——静默裁剪会让 ROI 常量写错时悄悄产出错误结果，
 * 而这类错误在识别层极难排查。
 */
fun Frame.crop(roi: Roi): Frame {
    // 先在归一化空间校验：小尺寸 frame 上，像素坐标做 toInt() 截断会掩盖
    // "x+w > 1.0" 这类越界（例如 0.9+0.5=1.4，但截断后可能恰好落在像素边界内）。
    // EPSILON 用于容忍浮点误差，避免 0.5f+0.5f 这类本应合法的边界值被误判。
    // 负的 w/h 同样必须显式拒绝：否则 (w * frameW).toInt() 得到负数，会被
    // coerceAtLeast(1) 钳成 1，产出一个方向错误但"看起来合法"的 1 像素区域，
    // 属于本函数文档注释明确要防止的"静默裁剪"。
    val epsilon = 1e-4f
    require(
        roi.x >= -epsilon && roi.y >= -epsilon &&
            roi.w >= -epsilon && roi.h >= -epsilon &&
            roi.x + roi.w <= 1f + epsilon && roi.y + roi.h <= 1f + epsilon
    ) { "ROI $roi 超出归一化范围 [0,1]" }

    val r = roi.toPixels(width, height)
    require(r.left >= 0 && r.top >= 0 && r.left + r.width <= width && r.top + r.height <= height) {
        "ROI $roi 换算后为 $r，超出 ${width}x$height 边界"
    }
    val out = IntArray(r.width * r.height)
    for (row in 0 until r.height) {
        System.arraycopy(pixels, (r.top + row) * width + r.left, out, row * r.width, r.width)
    }
    return Frame(r.width, r.height, out)
}

/**
 * 按像素矩形裁出子图（助战列表这类随滚动移动、按像素偏移表达的元素用；见 `Rois`「助战列表」一节）。
 * 越界同 [crop] 一样抛异常，不静默裁剪。
 */
internal fun Frame.crop(r: PixelRect): Frame {
    require(r.width > 0 && r.height > 0 && r.left >= 0 && r.top >= 0 && r.left + r.width <= width && r.top + r.height <= height) {
        "像素矩形 $r 超出 ${width}x$height 边界"
    }
    val out = IntArray(r.width * r.height)
    for (row in 0 until r.height) {
        System.arraycopy(pixels, (r.top + row) * width + r.left, out, row * r.width, r.width)
    }
    return Frame(r.width, r.height, out)
}

/**
 * 最近邻缩放到指定像素尺寸。宽高各自独立换算，不假设缩放前后长宽比不变。
 *
 * 用途：模板是在参考分辨率（2376x1080）下裁出的定长像素图，换到其它分辨率的帧上
 * 匹配前必须先按该帧实际的宽高比例缩放，否则要么在小分辨率帧上出现「搜索区小于
 * 模板」的越界异常，要么在两轴缩放比例不同（长宽比与参考分辨率不同）时产出
 * 形状被拉伸的模板、拖累匹配分数。宽高分别缩放（而非按单一比例）能同时处理
 * 这两种情况。
 *
 * 最近邻足够：模板本来就是低分辨率下的粗粒度图案，NCC 也不要求像素级平滑插值。
 */
fun Frame.scaledTo(targetWidth: Int, targetHeight: Int): Frame {
    require(targetWidth > 0 && targetHeight > 0) { "目标尺寸必须为正：${targetWidth}x$targetHeight" }
    if (targetWidth == width && targetHeight == height) return this

    val out = IntArray(targetWidth * targetHeight)
    for (ty in 0 until targetHeight) {
        val srcY = (ty.toLong() * height / targetHeight).toInt().coerceIn(0, height - 1)
        val srcRow = srcY * width
        val dstRow = ty * targetWidth
        for (tx in 0 until targetWidth) {
            val srcX = (tx.toLong() * width / targetWidth).toInt().coerceIn(0, width - 1)
            out[dstRow + tx] = pixels[srcRow + srcX]
        }
    }
    return Frame(targetWidth, targetHeight, out)
}
