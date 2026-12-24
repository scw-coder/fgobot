package fgobot.vision

import kotlin.math.sqrt

/**
 * 一次模板匹配的结果。
 *
 * @param x 模板左上角在整帧中的像素横坐标。
 * @param y 模板左上角在整帧中的像素纵坐标。
 * @param score 归一化互相关系数，取值 [-1, 1]，1 表示完全吻合。
 */
data class Match(val x: Int, val y: Int, val score: Float)

/**
 * 在 frame 的 searchRoi 范围内滑窗搜索 template，返回 NCC 最高的位置。
 *
 * 用归一化互相关而非绝对差和，是因为游戏画面的亮度会随技能特效大幅波动，
 * NCC 对整体亮度和对比度的线性变化免疫。
 *
 * 复杂度为 O(搜索面积 × 模板面积 / stride²)，因此 searchRoi 必须小。
 * 本项目所有锚点位置已知（见 Rois.kt），只在其附近做小窗口验证。
 *
 * @param stride 模板与帧块内部计算 NCC 时的采样步长（行、列都跳），必须 >= 1。
 *   锚点是位置固定的 UI 元素，候选位置本身仍逐像素滑窗，只是每个候选窗口内部
 *   用 1/stride² 的像素估计均值/方差/互相关——两万像素级别的锚点，1/9 采样
 *   （缺省 stride=3）判别力仍然充足。
 */
fun matchTemplate(frame: Frame, template: Frame, searchRoi: Roi, stride: Int = 3): Match =
    bestMatch(frame, template, searchRoi.toPixels(frame.width, frame.height), stride)

/**
 * 同上，搜索区直接给像素矩形（补 AP 果实行这类只在参考分辨率下按像素表达的元素用；见 `Rois`「战斗外」一节）。
 * 越界抛异常，不静默裁剪。
 */
internal fun matchTemplate(frame: Frame, template: Frame, area: PixelRect, stride: Int = 3): Match {
    require(area.left >= 0 && area.top >= 0 && area.left + area.width <= frame.width && area.top + area.height <= frame.height) {
        "搜索区 $area 超出 ${frame.width}x${frame.height} 边界"
    }
    return bestMatch(frame, template, area, stride)
}

private fun bestMatch(frame: Frame, template: Frame, area: PixelRect, stride: Int): Match {
    require(stride >= 1) { "stride 必须 >= 1，实际为 $stride" }
    val maxDx = area.width - template.width
    val maxDy = area.height - template.height
    require(maxDx >= 0 && maxDy >= 0) {
        "搜索区 ${area.width}x${area.height} 小于模板 ${template.width}x${template.height}"
    }

    val t = GrayTemplate.of(template, stride)

    // NCC ∈ [-1, 1]：初值必须低于该值域下界，否则当搜索区内真实最高分 <= 0 时
    // （低对比度或负相关场景），循环永远不会更新 best，会静默返回错误的占位位置和假分数。
    var best = Match(area.left, area.top, Float.NEGATIVE_INFINITY)
    for (dy in 0..maxDy) {
        for (dx in 0..maxDx) {
            val score = t.ncc(frame, area.left + dx, area.top + dy)
            if (score > best.score) best = Match(area.left + dx, area.top + dy, score)
        }
    }
    return best
}

/**
 * 逐行最高分：模板左上角放在 [area]（像素矩形，模板左上角可落的范围是 `area` 内模板放得下的位置）里，
 * 第 i 个元素 = 左上角 y 为 `area.top + i` 的那一行上、各横向位置里的最高 NCC。
 *
 * 打分与 [matchTemplate] 是同一个函数（灰度、[stride] 采样、纯色记 0）；[matchTemplate] 只要全局最高的一个，
 * 助战列表一屏有好几个「从者」标签，要逐行的分数自己取峰（见 `SupportList`）。
 */
internal fun rowBestScores(frame: Frame, template: Frame, area: PixelRect, stride: Int = 3): FloatArray {
    require(stride >= 1) { "stride 必须 >= 1，实际为 $stride" }
    require(area.left >= 0 && area.top >= 0 && area.left + area.width <= frame.width && area.top + area.height <= frame.height) {
        "搜索区 $area 超出 ${frame.width}x${frame.height} 边界"
    }
    val maxDx = area.width - template.width
    val maxDy = area.height - template.height
    require(maxDx >= 0 && maxDy >= 0) {
        "搜索区 ${area.width}x${area.height} 小于模板 ${template.width}x${template.height}"
    }
    val t = GrayTemplate.of(template, stride)
    return FloatArray(maxDy + 1) { dy ->
        var best = Float.NEGATIVE_INFINITY
        for (dx in 0..maxDx) best = maxOf(best, t.ncc(frame, area.left + dx, area.top + dy))
        best
    }
}

/** ITU-R BT.601 亮度权重。 */
internal fun Frame.toGray(): FloatArray {
    val out = FloatArray(pixels.size)
    for (i in pixels.indices) {
        val p = pixels[i]
        out[i] = 0.299f * ((p shr 16) and 0xFF) +
                 0.587f * ((p shr 8) and 0xFF) +
                 0.114f * (p and 0xFF)
    }
    return out
}

private fun gray(p: Int): Float =
    0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)

/** 灰度模板在 stride 网格上的取样：均值、范数与采样数在这里算一次，逐位置打分只算帧块那一侧。 */
private class GrayTemplate(
    val width: Int,
    val height: Int,
    val tGray: FloatArray,
    val tMean: Float,
    val tNorm: Float,
    val stride: Int,
    val sampleCount: Int,
) {
    /** 模板左上角放在 frame 的 (originX, originY) 处的 NCC。 */
    fun ncc(frame: Frame, originX: Int, originY: Int): Float {
        var sum = 0.0
        for (y in 0 until height step stride) {
            val row = (originY + y) * frame.width + originX
            for (x in 0 until width step stride) sum += gray(frame.pixels[row + x])
        }
        val fMean = (sum / sampleCount).toFloat()

        var numerator = 0.0
        var fVar = 0.0
        for (y in 0 until height step stride) {
            val frameRow = (originY + y) * frame.width + originX
            val tplRow = y * width
            for (x in 0 until width step stride) {
                val d = gray(frame.pixels[frameRow + x]) - fMean
                numerator += d * (tGray[tplRow + x] - tMean)
                fVar += d * d
            }
        }

        val denominator = sqrt(fVar).toFloat() * tNorm
        // 纯色区域方差为 0，NCC 无定义。返回 0 表示「无信息」，而不是让它变成 NaN 污染比较。
        return if (denominator < 1e-6f) 0f else (numerator / denominator).toFloat()
    }

    companion object {
        fun of(template: Frame, stride: Int): GrayTemplate {
            val tGray = template.toGray()
            var tSum = 0.0
            var sampleCount = 0
            for (y in 0 until template.height step stride) {
                val row = y * template.width
                for (x in 0 until template.width step stride) {
                    tSum += tGray[row + x]
                    sampleCount++
                }
            }
            val tMean = (tSum / sampleCount).toFloat()

            var tVar = 0.0
            for (y in 0 until template.height step stride) {
                val row = y * template.width
                for (x in 0 until template.width step stride) {
                    val d = tGray[row + x] - tMean
                    tVar += d * d
                }
            }
            return GrayTemplate(template.width, template.height, tGray, tMean, sqrt(tVar).toFloat(), stride, sampleCount)
        }
    }
}
