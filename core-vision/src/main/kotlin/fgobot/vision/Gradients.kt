package fgobot.vision

import kotlin.math.exp
import kotlin.math.sqrt

/** 一块区域的梯度场：gx、gy 两个通道，行主序，`width × height`。 */
internal class GradientField(val width: Int, val height: Int, val gx: FloatArray, val gy: FloatArray)

/** 算梯度前逐像素取的标量：ARGB → 0..255。[CardOwnerMatcher] 用 [luma]，[NameMatcher] 用 min(R,G,B)。 */
internal fun interface PixelValue {
    fun of(argb: Int): Float
}

internal object Gradients {

    const val BLUR_RADIUS = 4

    /** 梯度场里一个值依赖的像素离它最远的距离：模糊半径 4 + Sobel 半径 1。 */
    const val PAD = BLUR_RADIUS + 1

    /** σ=1 的 9 抽头高斯核，归一化。 */
    private val KERNEL: FloatArray = run {
        val w = DoubleArray(2 * BLUR_RADIUS + 1) { val x = (it - BLUR_RADIUS).toDouble(); exp(-x * x / 2) }
        val sum = w.sum()
        FloatArray(w.size) { (w[it] / sum).toFloat() }
    }

    /**
     * [frame] 上像素矩形 [r] 那块的梯度场：在外扩 [PAD] 的区域上算，只保留不受边界影响的部分，
     * 尺寸与 [r] 相同。外扩后越出画面直接抛异常（[what] 只用于异常信息）。
     */
    fun field(frame: Frame, r: PixelRect, value: PixelValue, what: Any = r): GradientField {
        val left = r.left - PAD
        val top = r.top - PAD
        val w = r.width + 2 * PAD
        val h = r.height + 2 * PAD
        require(left >= 0 && top >= 0 && left + w <= frame.width && top + h <= frame.height) {
            "$what 换算后为 $r，外扩 ${PAD}px 后超出 ${frame.width}x${frame.height} 边界"
        }

        val plane = FloatArray(w * h)
        for (y in 0 until h) {
            val row = (top + y) * frame.width + left
            for (x in 0 until w) plane[y * w + x] = value.of(frame.pixels[row + x])
        }

        // 横向模糊，只保留整个核都落在区域内的列
        val taps = KERNEL.size
        val bw = w - 2 * BLUR_RADIUS
        val horiz = FloatArray(bw * h)
        for (y in 0 until h) {
            for (x in 0 until bw) {
                var s = 0f
                for (k in 0 until taps) s += KERNEL[k] * plane[y * w + x + k]
                horiz[y * bw + x] = s
            }
        }
        // 纵向模糊，同理只保留完整的行
        val bh = h - 2 * BLUR_RADIUS
        val blur = FloatArray(bw * bh)
        for (y in 0 until bh) {
            for (x in 0 until bw) {
                var s = 0f
                for (k in 0 until taps) s += KERNEL[k] * horiz[(y + k) * bw + x]
                blur[y * bw + x] = s
            }
        }
        // Sobel 3×3 互相关（同 OpenCV Sobel ksize=3）：再各收 1px，正好是 r.width × r.height
        val ow = bw - 2
        val oh = bh - 2
        val gx = FloatArray(ow * oh)
        val gy = FloatArray(ow * oh)
        for (y in 0 until oh) {
            val r0 = y * bw
            val r1 = (y + 1) * bw
            val r2 = (y + 2) * bw
            for (x in 0 until ow) {
                gx[y * ow + x] = (blur[r0 + x + 2] + 2 * blur[r1 + x + 2] + blur[r2 + x + 2]) -
                    (blur[r0 + x] + 2 * blur[r1 + x] + blur[r2 + x])
                gy[y * ow + x] = (blur[r2 + x] + 2 * blur[r2 + x + 1] + blur[r2 + x + 2]) -
                    (blur[r0 + x] + 2 * blur[r0 + x + 1] + blur[r0 + x + 2])
            }
        }
        return GradientField(ow, oh, gx, gy)
    }
}

/**
 * 稀疏的梯度模板：只存参与比较的像素——坐标与各通道减过均值的梯度。[energy] = Σ(T′x² + T′y²)。
 *
 * 哪些像素参与由调用方定：[CardOwnerMatcher] 掩掉卡面底色，[NameMatcher] 按步长取网格。
 */
internal class GradientTemplate private constructor(
    val width: Int,
    val height: Int,
    private val xs: IntArray,
    private val ys: IntArray,
    private val tx: FloatArray,
    private val ty: FloatArray,
    private val energy: Double,
) {

    /** 参与比较的像素在 [f] 里相对模板左上角的下标偏移。 */
    fun offsetsIn(f: GradientField): IntArray = IntArray(xs.size) { ys[it] * f.width + xs[it] }

    /**
     * 模板左上角放在 [f] 下标 [base] 处的双通道皮尔逊相关：每通道在参与像素上各自减均值，
     * `Σ(T′·I′) / sqrt(ΣT′² · ΣI′²)`，两个通道合起来求和（同 OpenCV `TM_CCOEFF_NORMED` 双通道）；
     * 分母为 0 记 −1。[offsets] 是 [offsetsIn] 的结果。
     */
    fun ncc(offsets: IntArray, f: GradientField, base: Int): Float {
        val n = offsets.size
        if (n == 0 || energy <= 0.0) return -1f
        val gx = f.gx
        val gy = f.gy
        var cross = 0.0
        var sx = 0.0
        var sy = 0.0
        var qx = 0.0
        var qy = 0.0
        for (k in 0 until n) {
            val p = base + offsets[k]
            val a = gx[p].toDouble()
            val b = gy[p].toDouble()
            // ΣT′ = 0，所以 Σ T′·(I − Ī) = Σ T′·I，不必先减搜索块的均值
            cross += tx[k] * a + ty[k] * b
            sx += a
            sy += b
            qx += a * a
            qy += b * b
        }
        val varI = (qx - sx * sx / n) + (qy - sy * sy / n)
        val denom = sqrt(energy * varI)
        return if (denom > 0.0) (cross / denom).toFloat() else -1f
    }

    /** 模板在 [f] 里逐位置滑动的最高分。 */
    fun bestScore(f: GradientField): Float {
        val nx = f.width - width + 1
        val ny = f.height - height + 1
        require(nx >= 1 && ny >= 1) { "模板 ${width}x$height 大于搜索区 ${f.width}x${f.height}" }
        val offsets = offsetsIn(f)
        var best = -1f
        for (oy in 0 until ny) for (ox in 0 until nx) {
            best = maxOf(best, ncc(offsets, f, oy * f.width + ox))
        }
        return best
    }

    companion object {
        /** [g] 里下标 [keep]（行主序，按此顺序）那些像素组成的模板，各通道在这些像素上减均值。 */
        fun of(g: GradientField, keep: IntArray): GradientTemplate {
            val n = keep.size
            var mx = 0.0
            var my = 0.0
            for (i in keep) {
                mx += g.gx[i]
                my += g.gy[i]
            }
            if (n > 0) {
                mx /= n
                my /= n
            }
            val xs = IntArray(n)
            val ys = IntArray(n)
            val tx = FloatArray(n)
            val ty = FloatArray(n)
            var energy = 0.0
            keep.forEachIndexed { k, i ->
                xs[k] = i % g.width
                ys[k] = i / g.width
                val a = g.gx[i] - mx
                val b = g.gy[i] - my
                tx[k] = a.toFloat()
                ty[k] = b.toFloat()
                energy += a * a + b * b
            }
            return GradientTemplate(g.width, g.height, xs, ys, tx, ty, energy)
        }
    }
}
