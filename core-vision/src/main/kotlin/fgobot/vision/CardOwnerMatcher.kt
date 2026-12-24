package fgobot.vision

/**
 * 一个上场从者的参考图：状态窗「宝具详细」栏卡图上 [Rois.DETAIL_ART_REF] 那块的梯度特征。
 *
 * 只能由 [CardOwnerMatcher.captureReference] 产生。不可变——特征数组只在模块内可见，
 * 本模块里也没有任何写它的路径。
 *
 * @property servant 场上位置 1..3（画面从左到右）。
 */
class OwnerReference internal constructor(
    val servant: Int,
    internal val field: GradientField,
)

object CardOwnerMatcher {

    /** 恰好一张参考图 ≥ 它（且其余都 ≤ [REJECT_THRESHOLD]）才算「是他的卡」。来历见类注释。 */
    const val MATCH_THRESHOLD = 0.80f

    /** 全部参考图都 ≤ 它才算「不是任何被指名从者的卡」。来历见类注释。 */
    const val REJECT_THRESHOLD = 0.55f

    const val REFERENCE_MIN_TEXTURE = 8.0f

    /** 卡底色掩码：饱和度高于它、且色相离卡型基准色相 ≤ [MASK_HUE_RADIUS] 的像素不参与。 */
    private const val MASK_MIN_SATURATION = 110f / 255f
    private const val MASK_HUE_RADIUS = 24f

    /** 梯度特征的取值：灰度。 */
    private val LUMA = PixelValue { luma(it) }

    /**
     * 在状态窗帧上截 [servant] 的参考图。卡图区纹理不足（还在转圈、被悬浮窗挡住）返回 null。
     *
     * **只看纹理，不判场景。调用方必须先确认画面是 `SERVANT_DETAIL` 再调用，真正挡住「不是状态窗」的是那道
     * 场景判定，不是这里的纹理门槛。** 采样过的 r1~r4 技能界面与选卡界面在这块区域是虚化背景
     * （`card-owner/` 里 3.48 ~ 5.75），会返回 null；但这不是通用性质——顶层 fixture 的 38 张非状态窗帧里
     * 有 14 张 ≥ [REFERENCE_MIN_TEXTURE]（`card-select-mixed-owner` 19.35、`card-select-with-np-cards` 16.96、
     * `skill-phase-clean` 10.72 等），在这些帧上会照样截出一张错的参考图。
     */
    fun captureReference(detailFrame: Frame, servant: Int): OwnerReference? {
        require(servant in 1..3) { "servant 必须在 1..3，实际 $servant" }
        val texture = detailFrame.crop(Rois.DETAIL_ART_REF).horizontalGradientEnergy()
        if (texture < REFERENCE_MIN_TEXTURE) return null
        return OwnerReference(servant, gradientField(detailFrame, Rois.DETAIL_ART_REF))
    }

    /** 第 [slot] 张命令卡（卡型 [type]，掩底色用）与参考图 [ref] 的相似度，−1..1。 */
    fun score(frame: Frame, slot: Int, type: CardType, ref: OwnerReference): Float =
        bestScore(template(frame, slot, type), ref.field, exhaustive = false)

    /** 同 [score]，但逐位置搜。只给测试比对粗精搜用。 */
    internal fun scoreExhaustive(frame: Frame, slot: Int, type: CardType, ref: OwnerReference): Float =
        bestScore(template(frame, slot, type), ref.field, exhaustive = true)

    /**
     * 给 [snapshot] 的每张命令卡填 [Card.ownerScores] 与 [Card.owner]（三态见 [Card.OWNER_OTHER] /
     * [Card.OWNER_AMBIGUOUS]）。[refs] 为空原样返回；宝具卡不动。
     */
    fun assignOwners(frame: Frame, snapshot: CardSnapshot, refs: List<OwnerReference>): CardSnapshot {
        if (refs.isEmpty()) return snapshot
        require(refs.map { it.servant }.toSet().size == refs.size) {
            "同一位置只能有一张参考图，实际 ${refs.map { it.servant }}"
        }
        val cards = snapshot.commandCards.map { card ->
            val t = template(frame, card.slot, card.type)
            val scores = refs.associate { it.servant to bestScore(t, it.field, exhaustive = false) }
            card.copy(owner = decide(scores), ownerScores = scores)
        }
        return snapshot.copy(commandCards = cards)
    }

    /** 恰好一个 ≥ MATCH 且其余都 ≤ REJECT → 该位置；全部 ≤ REJECT → OTHER；其余 → AMBIGUOUS。 */
    private fun decide(scores: Map<Int, Float>): Int {
        val hits = scores.filterValues { it >= MATCH_THRESHOLD }.keys
        val rejected = scores.values.count { it <= REJECT_THRESHOLD }
        return when {
            hits.size == 1 && rejected == scores.size - 1 -> hits.single()
            rejected == scores.size -> Card.OWNER_OTHER
            else -> Card.OWNER_AMBIGUOUS
        }
    }

    /** 第 [slot] 张命令卡 [Rois.ownerTemplate] 那块的梯度，按卡型 [type] 掩掉卡面底色，再各通道减均值。 */
    private fun template(frame: Frame, slot: Int, type: CardType): GradientTemplate {
        require(slot in 1..5) { "命令卡 slot 必须在 1..5，实际 $slot" }
        val roi = Rois.ownerTemplate(slot)
        val g = gradientField(frame, roi)
        val r = roi.toPixels(frame.width, frame.height)
        val base = CardTypeReader.baseHue(type)

        val keep = ArrayList<Int>(g.width * g.height)
        for (y in 0 until g.height) {
            for (x in 0 until g.width) {
                val hsv = argbToHsv(frame.pixel(r.left + x, r.top + y))
                val cardBase = hsv.s > MASK_MIN_SATURATION &&
                    CardTypeReader.hueDistance(hsv.h, base) <= MASK_HUE_RADIUS
                if (!cardBase) keep += y * g.width + x
            }
        }
        return GradientTemplate.of(g, keep.toIntArray())
    }

    /** 模板在参考区里滑动的最高分。[exhaustive] 为 false 时先步长 2 粗搜、再在最高点 ±1 内精搜。 */
    private fun bestScore(t: GradientTemplate, f: GradientField, exhaustive: Boolean): Float {
        val nx = f.width - t.width + 1
        val ny = f.height - t.height + 1
        require(nx >= 1 && ny >= 1) { "模板 ${t.width}x${t.height} 大于参考区 ${f.width}x${f.height}" }
        if (exhaustive) return t.bestScore(f)
        val offsets = t.offsetsIn(f)

        var best = -1f
        var bx = 0
        var by = 0
        for (oy in 0 until ny step 2) for (ox in 0 until nx step 2) {
            val s = t.ncc(offsets, f, oy * f.width + ox)
            if (s > best) {
                best = s
                bx = ox
                by = oy
            }
        }
        for (oy in maxOf(0, by - 1)..minOf(ny - 1, by + 1)) {
            for (ox in maxOf(0, bx - 1)..minOf(nx - 1, bx + 1)) {
                if (ox == bx && oy == by) continue
                best = maxOf(best, t.ncc(offsets, f, oy * f.width + ox))
            }
        }
        return best
    }

    /** [roi] 那块的灰度梯度场，尺寸与 `roi.toPixels` 相同（外扩取区见 [Gradients.field]）。 */
    private fun gradientField(frame: Frame, roi: Roi): GradientField =
        Gradients.field(frame, roi.toPixels(frame.width, frame.height), LUMA, what = "ROI $roi")
}
