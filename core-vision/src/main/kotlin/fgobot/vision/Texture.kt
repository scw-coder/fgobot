package fgobot.vision

import kotlin.math.abs

/**
 * 横向梯度能量：相邻像素灰度差的区域平均值，取值范围 0..255。
 *
 * 边缘密集的区域（卡框、文字、地形轮廓）梯度能量高；大面积平坦区域
 * （虚化背景、纯色弹窗底）梯度能量低。这比亮度或颜色更稳——换背景配色
 * 亮度/色相全变，但「这块区域有没有密集边缘」的差异不变。
 *
 * 从 [NobleCardReader] 抽取到这里供 [SceneDetector] 共用（见其
 * `hasBlockingOverlay` 的说明）。抽取只是搬动代码，不改算术：
 * `step=1`（[NobleCardReader] 沿用的默认值）下逐像素扫描，行为与抽取前
 * 逐字节相同——`EDGE_THRESHOLD=10.0` 是在这个具体算法（含分母取
 * `width*height` 而非「差值个数」这个细节）上标定的，换一种归一化方式
 * 就要重新标定，因此这里不做「看起来更合理」的改写。
 *
 * @param step 像素步进，含义同 [meanValue]：横向、纵向都按此步进采样。
 *   `step=1` 时分母恰好是 `width*height`（与抽取前的 `NobleCardReader`
 *   逐像素实现完全一致）；`step>1` 时按同样的规则泛化——分母是「实际采样到
 *   的列数 × 行数」，而不是简单的 `width*height/step²`（区域宽高不一定整除
 *   step，用真实采样计数才不会引入舍入误差）。
 */
fun Frame.horizontalGradientEnergy(step: Int = 1): Float {
    require(step >= 1) { "步长必须为正，实际 $step" }
    if (width <= step) return 0f

    var total = 0.0
    var samplesPerRow = 0
    var sampledRows = 0
    var y = 0
    while (y < height) {
        var prev = luma(pixel(0, y))
        var cols = 1 // x=0 已取样
        var x = step
        while (x < width) {
            val cur = luma(pixel(x, y))
            total += abs(cur - prev)
            prev = cur
            cols++
            x += step
        }
        if (sampledRows == 0) samplesPerRow = cols
        sampledRows++
        y += step
    }

    val denom = samplesPerRow.toLong() * sampledRows
    return if (denom == 0L) 0f else (total / denom).toFloat()
}

/** 灰度 0.299R + 0.587G + 0.114B，0..255。[CardOwnerMatcher] 的梯度特征用同一公式。 */
internal fun luma(p: Int): Float =
    0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)
