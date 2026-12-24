package fgobot.vision

data class NameTemplate(val officialName: String, val image: Frame)

class NameMatcher(templates: List<NameTemplate>) {

    /** 一条模板的特征，构造时算一次；[match] 只算帧侧。坏模板（见 [templateFeature]）为 null，永不命中。 */
    private class Prepared(val officialName: String, val feature: GradientTemplate?)

    private val prepared: List<Prepared> = templates.map { Prepared(it.officialName, templateFeature(it.image)) }

    fun match(frame: Frame, slot: Int): String? {
        val s = scores(frame, slot)
        var best = -1
        var bestScore = Float.NEGATIVE_INFINITY
        for (i in s.indices) {
            if (s[i] > bestScore) {
                bestScore = s[i]
                best = i
            }
        }
        return if (best >= 0 && bestScore >= MIN_SCORE) prepared[best].officialName else null
    }

    /**
     * 每条模板（按构造时的顺序）在第 [slot] 个槽上的分数，−1..1。库为空时不碰画面。
     * 坏模板——太小没有内部，或内部比搜索窗还大——记 −1（永不命中），不抛异常。
     */
    internal fun scores(frame: Frame, slot: Int): FloatArray {
        if (prepared.isEmpty()) return FloatArray(0)
        val field = searchField(frame, slot)
        return FloatArray(prepared.size) {
            val t = prepared[it].feature
            if (t == null || t.width > field.width || t.height > field.height) NEVER else t.bestScore(field)
        }
    }

    companion object {

        const val MIN_SCORE = 0.80f

        /** 模板内部的采样步长（行、列都跳）。 */
        private const val STRIDE = 3

        /** 模板四边各裁掉的像素数 = 梯度特征的影响半径（模糊 4 + Sobel 1）。 */
        private const val TRIM = Gradients.PAD

        /** 白字三个通道都高，彩色底总有一个通道低。 */
        private val MIN_CHANNEL = PixelValue { p ->
            minOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF).toFloat()
        }

        /** 坏模板的分数：NCC 的下界，任何阈值都过不了。 */
        private const val NEVER = -1f

        /**
         * 模板内部（四边各裁 [TRIM]px）的梯度，按 [STRIDE] 取网格、各通道减均值。
         *
         * 宽或高 ≤ 2×[TRIM]（裁完没有内部）的模板返回 null，**不抛异常**：模板库里一条坏模板
         * （能解码但尺寸不对）不能让开打前的构造失败——与 `NameTemplateStore.load`「坏条目跳过、
         * 不挡运行」同一个方向，认不出就退回按槽位跑。core-vision 没有日志通道，所以只在这里记一笔。
         */
        private fun templateFeature(image: Frame): GradientTemplate? {
            if (image.width <= 2 * TRIM || image.height <= 2 * TRIM) return null
            val inner = PixelRect(TRIM, TRIM, image.width - 2 * TRIM, image.height - 2 * TRIM)
            val g = Gradients.field(image, inner, MIN_CHANNEL, what = "名字模板内部")
            val keep = ArrayList<Int>()
            for (y in 0 until g.height step STRIDE) for (x in 0 until g.width step STRIDE) keep += y * g.width + x
            return GradientTemplate.of(g, keep.toIntArray())
        }

        /**
         * 第 [slot] 个槽的搜索窗内缩 [TRIM]px 那块的梯度场：它外扩 [TRIM]px 恰好就是搜索窗本身。
         * 模板内部在偏移 (dx, dy) 处对的是搜索窗的 `[dx+5, dx+5+内部宽) × [dy+5, dy+5+内部高)`。
         */
        private fun searchField(frame: Frame, slot: Int): GradientField {
            val roi = TeamBarNames.searchRoi(slot)
            val a = roi.toPixels(frame.width, frame.height)
            val inner = PixelRect(a.left + TRIM, a.top + TRIM, a.width - 2 * TRIM, a.height - 2 * TRIM)
            return Gradients.field(frame, inner, MIN_CHANNEL, what = "名字搜索窗 $roi 内缩 ${TRIM}px")
        }
    }
}
