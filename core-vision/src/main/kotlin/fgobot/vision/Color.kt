package fgobot.vision

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** @param h 色相，[0, 360)。@param s 饱和度，[0,1]。@param v 明度，[0,1]。 */
data class Hsv(val h: Float, val s: Float, val v: Float)

/** ARGB 打包整数 → HSV。忽略 alpha 通道。 */
fun argbToHsv(argb: Int): Hsv {
    val r = ((argb shr 16) and 0xFF) / 255f
    val g = ((argb shr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f

    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min

    val h = when {
        delta == 0f -> 0f
        max == r -> (60f * ((g - b) / delta) + 360f) % 360f
        max == g -> 60f * ((b - r) / delta) + 120f
        else -> 60f * ((r - g) / delta) + 240f
    }
    val s = if (max == 0f) 0f else delta / max
    return Hsv(h, s, max)
}

/**
 * 区域平均 HSV。
 *
 * 色相是角度量，直接算术平均会在 0/360 边界出错（359 度与 1 度平均成 180 度的青色）。
 * 因此把每个像素的色相当作单位向量、以其饱和度为权重求和，再取合向量的角度。
 * 用饱和度加权还顺带解决了另一个问题：灰色像素的色相是无意义的噪声，不该等权参与。
 */
fun Frame.meanHsv(roi: Roi): Hsv {
    val sub = crop(roi)
    var vecX = 0.0
    var vecY = 0.0
    var sumS = 0.0
    var sumV = 0.0

    for (p in sub.pixels) {
        val hsv = argbToHsv(p)
        val rad = Math.toRadians(hsv.h.toDouble())
        vecX += cos(rad) * hsv.s
        vecY += sin(rad) * hsv.s
        sumS += hsv.s
        sumV += hsv.v
    }

    val n = sub.pixels.size
    var h = Math.toDegrees(atan2(vecY, vecX)).toFloat()
    if (h < 0f) h += 360f
    return Hsv(h, (sumS / n).toFloat(), (sumV / n).toFloat())
}

/**
 * 区域平均明度，取值 [0,1]。
 *
 * 与 meanHsv 相比，这里**完全不碰三角函数**——判断亮暗不需要知道色相。
 * 场景判定要对整帧（约 250 万像素）测亮度，走 meanHsv 会吃光整帧的时间预算。
 *
 * @param step 像素步进。step=4 表示每隔 4 个像素取一个，运算量降到 1/16。
 *   大面积均匀区域的亮度对采样密度不敏感，用它换速度是划算的。
 */
fun Frame.meanValue(roi: Roi, step: Int = 1): Float {
    require(step >= 1) { "步长必须为正，实际 $step" }
    val r = roi.toPixels(width, height)
    require(r.left >= 0 && r.top >= 0 && r.left + r.width <= width && r.top + r.height <= height) {
        "ROI $roi 换算后为 $r，超出 ${width}x$height 边界"
    }

    var sum = 0L
    var count = 0
    var y = r.top
    while (y < r.top + r.height) {
        val row = y * width
        var x = r.left
        while (x < r.left + r.width) {
            val p = pixels[row + x]
            // 明度即 HSV 的 V，定义为 max(r,g,b)。整数运算，无浮点无三角。
            val rr = (p shr 16) and 0xFF
            val gg = (p shr 8) and 0xFF
            val bb = p and 0xFF
            sum += maxOf(rr, gg, bb)
            count++
            x += step
        }
        y += step
    }
    return if (count == 0) 0f else sum.toFloat() / count / 255f
}

fun Frame.meanSaturation(roi: Roi, step: Int = 1): Float {
    require(step >= 1) { "步长必须为正，实际 $step" }
    val r = roi.toPixels(width, height)
    require(r.left >= 0 && r.top >= 0 && r.left + r.width <= width && r.top + r.height <= height) {
        "ROI $roi 换算后为 $r，超出 ${width}x$height 边界"
    }

    var sum = 0.0
    var count = 0
    var y = r.top
    while (y < r.top + r.height) {
        val row = y * width
        var x = r.left
        while (x < r.left + r.width) {
            val p = pixels[row + x]
            val rr = (p shr 16) and 0xFF
            val gg = (p shr 8) and 0xFF
            val bb = p and 0xFF
            val max = maxOf(rr, gg, bb)
            val min = minOf(rr, gg, bb)
            sum += if (max == 0) 0.0 else (max - min).toDouble() / max
            count++
            x += step
        }
        y += step
    }
    return if (count == 0) 0f else (sum / count).toFloat()
}
