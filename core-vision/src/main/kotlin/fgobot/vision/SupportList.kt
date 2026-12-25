package fgobot.vision

import kotlin.math.abs

/** 助战列表右侧滑块的位置。看不到滑块时不能据此判断到底。 */
enum class SupportScrollPosition { TOP, MIDDLE, BOTTOM, UNKNOWN }

/**
 * 助战列表里一个完整可见的条目。
 *
 * @param labelY 「从者」标签模板匹配到的顶边像素 y（2376x1080）；条目里其它元素都按它偏移（`Rois`「助战列表」一节）。
 * @param npc 蓝底「客将从者」（系统助战），见 [SupportList.NPC_MIN_SATURATION]。冠位条目恒为 false（游戏没有冠位客将）。
 * @param grandLayout 戴冠战专用排版（头像右边多一列礼装栏）。名字框、宝具行和星条的位置随排版变化。
 * @param grand 冠位身份。普通关卡的冠位从者沿用普通排版，头像为天蓝色边框。
 */
data class SupportEntry(
    val labelY: Int,
    val npc: Boolean,
    val grandLayout: Boolean = false,
    val grand: Boolean = grandLayout,
)

object SupportList {

    const val LABEL_MIN_SCORE = 0.90f

    const val NPC_MIN_SATURATION = 0.367f

    /** 同一条目的峰压掉的半径（px）。 */
    private const val PEAK_SUPPRESS = 120

    private val labelTemplate: Frame by TemplateIO.cached { TemplateIO.loadResource("fgobot/templates/support_label.tpl") }
    private val grandLabelTemplate: Frame by TemplateIO.cached { TemplateIO.loadResource("fgobot/templates/support_label_grand.tpl") }

    /** 名字框完整落在视口内的条目，自上而下。 */
    fun entries(frame: Frame): List<SupportEntry> {
        if (!isReference(frame)) return emptyList()
        return labelHits(frame).filter { (y, _) -> nameBoxInViewport(y) }.map { (y, grandLayout) ->
            val npc = !grandLayout && npcSaturation(frame, y) >= NPC_MIN_SATURATION
            SupportEntry(y, npc, grandLayout, grand = grandLayout || (!npc && hasGrandBorder(frame, y)))
        }
    }

    /** 取名字行附近头像右边框的内部三列，避开立绘与礼装。 */
    private fun hasGrandBorder(frame: Frame, labelY: Int): Boolean {
        val top = maxOf(labelY - 45, Rois.SUPPORT_VIEWPORT_TOP)
        val bottom = minOf(labelY + 45, Rois.SUPPORT_VIEWPORT_BOTTOM)
        var cyan = 0
        for (y in top until bottom) for (x in 573..575) {
            val pixel = frame.pixel(x, y)
            val red = (pixel shr 16) and 0xFF
            val green = (pixel shr 8) and 0xFF
            val blue = pixel and 0xFF
            if (blue >= 115 && blue - red >= 45 && green - red >= 40) cyan++
        }
        return cyan * 2 >= (bottom - top) * 3
    }

    /** [labelHits] 的 labelY。 */
    internal fun labelPeaks(frame: Frame): List<Int> = labelHits(frame).map { it.first }

    /**
     * 「从者」标签的峰（≥ [LABEL_MIN_SCORE]，±[PEAK_SUPPRESS] 内只留一个），自上而下，配上「是冠位排版」；还没按视口筛。
     * 每一行取普通、冠位两个模板里分高的那个（类注释「冠位从者条目」）。非参考分辨率返回空。
     */
    internal fun labelHits(frame: Frame): List<Pair<Int, Boolean>> {
        if (!isReference(frame)) return emptyList()
        val area = Rois.SUPPORT_LABEL_SEARCH
        val grandArea = Rois.SUPPORT_GRAND_LABEL_SEARCH
        check(grandArea.top == area.top) { "两个标签搜索区的顶边须相同（行号才对得上）" }
        val normal = rowBestScores(frame, labelTemplate, area)
        val grandRows = rowBestScores(frame, grandLabelTemplate, grandArea)
        val scores = FloatArray(maxOf(normal.size, grandRows.size)) { i ->
            maxOf(normal.getOrElse(i) { Float.NEGATIVE_INFINITY }, grandRows.getOrElse(i) { Float.NEGATIVE_INFINITY })
        }
        val isGrand = BooleanArray(scores.size) { i -> grandRows.getOrElse(i) { Float.NEGATIVE_INFINITY } > normal.getOrElse(i) { Float.NEGATIVE_INFINITY } }
        val peaks = ArrayList<Pair<Int, Boolean>>()
        while (true) {
            var best = -1
            for (i in scores.indices) if (best < 0 || scores[i] > scores[best]) best = i
            if (best < 0 || scores[best] < LABEL_MIN_SCORE) break
            peaks += (area.top + best) to isGrand[best]
            for (i in maxOf(0, best - PEAK_SUPPRESS)..minOf(scores.size - 1, best + PEAK_SUPPRESS)) scores[i] = Float.NEGATIVE_INFINITY
        }
        return peaks.sortedBy { it.first }
    }

    /** [Rois.supportNpcProbe] 那块的平均饱和度，0..1。 */
    internal fun npcSaturation(frame: Frame, labelY: Int): Float {
        val r = Rois.supportNpcProbe(labelY)
        var sum = 0.0
        for (y in r.top until r.top + r.height) for (x in r.left until r.left + r.width) {
            val p = frame.pixel(x, y)
            val max = maxOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)
            val min = minOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)
            if (max > 0) sum += (max - min).toDouble() / max
        }
        return (sum / (r.width * r.height)).toFloat()
    }

    /** 名字裁图：x 790–1340，y labelY−18 … labelY+34（550×52，与 Task 0 探针裁图同口径）；冠位条目 x 950–1470（[Rois.supportNameCrop]）。 */
    fun nameCrop(frame: Frame, e: SupportEntry): Frame = frame.crop(Rois.supportNameCrop(e.labelY, e.grandLayout))

    /** 选这个助战的点击点，归一化：x = 1000/2376，y = (labelY+20)/1080——名字板中部，不点头像。 */
    fun tapPoint(e: SupportEntry): Pair<Float, Float> =
        Rois.SUPPORT_TAP_X.toFloat() / Rois.REFERENCE_WIDTH to (e.labelY + Rois.SUPPORT_TAP_DY).toFloat() / Rois.REFERENCE_HEIGHT

    /**
     * 往下看（看**后面的**条目）的拖动：nx1, ny1, nx2, ny2——手指 y 950 → 350（[Rois.SUPPORT_DRAG_X] 那一节有出处）。
     * 拖动时长与停顿时长由调用方给（Task 8 复核用的是 800 / 400 ms）。
     */
    val DRAG_DOWN: List<Float> = drag(Rois.SUPPORT_DRAG_LOW_Y, Rois.SUPPORT_DRAG_HIGH_Y)

    /** 往上看（回顶方向）的拖动：手指 y 350 → 950，与 [DRAG_DOWN] 两端对调。 */
    val DRAG_UP: List<Float> = drag(Rois.SUPPORT_DRAG_HIGH_Y, Rois.SUPPORT_DRAG_LOW_Y)

    fun scrollPosition(frame: Frame): SupportScrollPosition {
        if (!isReference(frame)) return SupportScrollPosition.UNKNOWN
        val x = Rois.SUPPORT_SCROLLBAR_X
        val track = Rois.SUPPORT_SCROLLBAR_Y
        fun bright(y: Int): Boolean {
            val p = frame.pixel(x, y)
            return minOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF) >= 210
        }
        if ((track.first until track.first + 12).all(::bright)) return SupportScrollPosition.TOP
        val top = frame.pixel(x, track.first)
        if (maxOf((top shr 16) and 0xFF, (top shr 8) and 0xFF, top and 0xFF) >= 130) return SupportScrollPosition.UNKNOWN
        val tip = frame.pixel(x, Rois.SUPPORT_SCROLLBAR_TIP_Y)
        if (abs(((tip shr 16) and 0xFF) - 213) <= 16 && abs(((tip shr 8) and 0xFF) - 194) <= 16 &&
            abs((tip and 0xFF) - 147) <= 16 && (track.last - 11..track.last).all(::bright)
        ) return SupportScrollPosition.BOTTOM
        var streak = 0
        for (y in track) {
            streak = if (bright(y)) streak + 1 else 0
            if (streak >= 12) return SupportScrollPosition.MIDDLE
        }
        return SupportScrollPosition.UNKNOWN
    }

    const val LIST_UNCHANGED_MAX_DIFF = 1.0

    /**
     * 两帧列表区逐像素 R、G、B 三通道绝对差的平均（与 `cv2.absdiff(a, b).mean()` 同口径），0..255。
     * 不是参考分辨率的帧没法按像素框比，返回正无穷（当成「变了」）。
     */
    fun listDiff(a: Frame, b: Frame): Double {
        if (!isReference(a) || !isReference(b)) return Double.POSITIVE_INFINITY
        val r = Rois.SUPPORT_LIST_REGION
        var sum = 0L
        for (y in r.top until r.top + r.height) {
            val base = y * a.width
            for (x in r.left until r.left + r.width) {
                val p = a.pixels[base + x]
                val q = b.pixels[base + x]
                sum += abs(((p shr 16) and 0xFF) - ((q shr 16) and 0xFF)) +
                    abs(((p shr 8) and 0xFF) - ((q shr 8) and 0xFF)) +
                    abs((p and 0xFF) - (q and 0xFF))
            }
        }
        return sum.toDouble() / (3L * r.width * r.height)
    }

    /** [listDiff] 低于 [LIST_UNCHANGED_MAX_DIFF]：拖了一下（或刷新了一下）列表没变。 */
    fun listUnchanged(a: Frame, b: Frame): Boolean = listDiff(a, b) < LIST_UNCHANGED_MAX_DIFF

    private fun drag(fromY: Int, toY: Int): List<Float> = listOf(
        Rois.SUPPORT_DRAG_X.toFloat() / Rois.REFERENCE_WIDTH,
        fromY.toFloat() / Rois.REFERENCE_HEIGHT,
        Rois.SUPPORT_DRAG_X.toFloat() / Rois.REFERENCE_WIDTH,
        toY.toFloat() / Rois.REFERENCE_HEIGHT,
    )

    private fun nameBoxInViewport(labelY: Int): Boolean {
        val r = Rois.supportNameCrop(labelY)
        return r.top >= Rois.SUPPORT_VIEWPORT_TOP && r.top + r.height <= Rois.SUPPORT_VIEWPORT_BOTTOM
    }

    internal fun isReference(frame: Frame): Boolean =
        frame.width == Rois.REFERENCE_WIDTH && frame.height == Rois.REFERENCE_HEIGHT
}
