package fgobot.vision

/**
 * 星条的一种版式（坐标在 [Rois.RARITY_STAR_LAYOUTS]）。
 *
 * @param slotX 每颗星中心的屏幕 x（2376 宽像素），自左向右。
 * @param grail 星条右边有没有圣杯 / 奖杯图标（有的话星条整体左移、4~5★ 挤在一起）。
 * @param nextX 同一族再多一颗星时那颗星的中心 x；5★ 为 null。
 */
internal class StarLayout(val rarity: Int, val grail: Boolean, val slotX: IntArray, val nextX: Int?)

/** 一种版式在某条目上的分数：[starMin] = 各星位分数的最小值，[empty] = 「再多一颗」那一位的分数（5★ 为 null）。 */
internal class LayoutScore(val layout: StarLayout, val starMin: Float, val empty: Float?)

object RarityReader {

    const val STAR_MIN_SCORE = 0.53f

    const val EMPTY_MAX_SCORE = 0.51f

    /** 模板内部半边长：20×20。 */
    private const val HALF = 10

    private const val STRIDE = 2

    private const val TRIM = Gradients.PAD

    /** 星位 / 空位取分时横向、纵向的容差（px）。 */
    private const val SLOT_DX = 1
    private const val SLOT_DY = 2

    private val LUMA = PixelValue { luma(it) }

    /** 分数图横向覆盖的星中心 x：全部星位与「再多一颗」位，各留 [SLOT_DX]。 */
    private val CENTER_X: IntRange = run {
        val xs = Rois.RARITY_STAR_LAYOUTS.flatMap { l -> l.slotX.toList() + listOfNotNull(l.nextX) }
        (xs.min() - SLOT_DX)..(xs.max() + SLOT_DX)
    }

    private val star: GradientTemplate by TemplateIO.cached {
        val image = TemplateIO.loadResource("fgobot/templates/rarity_star.tpl")
        require(image.width == 2 * (HALF + TRIM) && image.height == 2 * (HALF + TRIM)) {
            "星模板尺寸 ${image.width}x${image.height}，应为 ${2 * (HALF + TRIM)} 见方"
        }
        val g = Gradients.field(image, PixelRect(TRIM, TRIM, 2 * HALF, 2 * HALF), LUMA, what = "星模板")
        val keep = ArrayList<Int>()
        for (y in 0 until g.height step STRIDE) for (x in 0 until g.width step STRIDE) keep += y * g.width + x
        GradientTemplate.of(g, keep.toIntArray())
    }

    fun read(frame: Frame, e: SupportEntry): Int? {
        if (!SupportList.isReference(frame)) return null
        return readIn(frame, left = 0, top = 0, labelY = e.labelY, grand = e.grandLayout)
    }

    /** [image] 是屏幕上以 ([left], [top]) 为左上角的一块（整帧 0, 0；测试拿 Task 8 的星条裁图读）。 */
    internal fun readIn(image: Frame, left: Int, top: Int, labelY: Int, grand: Boolean = false): Int? {
        val fits = layoutScores(image, left, top, labelY, grand).filter {
            it.starMin >= STAR_MIN_SCORE && (it.empty == null || it.empty <= EMPTY_MAX_SCORE)
        }
        return fits.singleOrNull()?.layout?.rarity
    }

    /** 十种版式各自的分数；星条那一带按视口裁完没有位置时返回空表（→ null）。 */
    internal fun layoutScores(image: Frame, left: Int, top: Int, labelY: Int, grand: Boolean = false): List<LayoutScore> {
        val map = scoreMap(image, left, top, labelY, if (grand) Rois.RARITY_STAR_CENTER_DY_GRAND else Rois.RARITY_STAR_CENTER_DY) ?: return emptyList()
        return Rois.RARITY_STAR_LAYOUTS.map { l ->
            LayoutScore(l, l.slotX.minOf { map.slot(it) }, l.nextX?.let { map.slot(it) })
        }
    }

    /** 星中心落在 ([x0], [y0]) 起、`w × h` 范围内每个位置的分数，行主序；[row] = 全图最高分所在行。 */
    private class ScoreMap(val x0: Int, val y0: Int, val w: Int, val h: Int, val s: FloatArray, val row: Int) {
        /** 屏幕 x 处的星位分数：[row] ±[SLOT_DY]、x ±[SLOT_DX] 里的最高分。 */
        fun slot(x: Int): Float {
            var best = -1f
            for (y in maxOf(0, row - SLOT_DY)..minOf(h - 1, row + SLOT_DY)) {
                for (cx in maxOf(0, x - SLOT_DX - x0)..minOf(w - 1, x + SLOT_DX - x0)) best = maxOf(best, s[y * w + cx])
            }
            return best
        }
    }

    private fun scoreMap(image: Frame, left: Int, top: Int, labelY: Int, dy: IntRange): ScoreMap? {
        val cyMin = maxOf(labelY + dy.first, Rois.SUPPORT_VIEWPORT_TOP + TRIM + HALF)
        val cyMax = minOf(labelY + dy.last, Rois.SUPPORT_VIEWPORT_BOTTOM - TRIM - HALF)
        if (cyMin > cyMax) return null
        val w = CENTER_X.last - CENTER_X.first + 1
        val h = cyMax - cyMin + 1
        val rect = PixelRect(CENTER_X.first - HALF - left, cyMin - HALF - top, w - 1 + 2 * HALF, h - 1 + 2 * HALF)
        val field = Gradients.field(image, rect, LUMA, what = "星条搜索窗（labelY $labelY）")
        val offsets = star.offsetsIn(field)
        val s = FloatArray(w * h)
        var best = 0
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            s[i] = star.ncc(offsets, field, y * field.width + x)
            if (s[i] > s[best]) best = i
        }
        return ScoreMap(CENTER_X.first, cyMin, w, h, s, best / w)
    }
}
