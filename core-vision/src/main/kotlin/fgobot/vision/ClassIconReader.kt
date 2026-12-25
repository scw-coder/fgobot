package fgobot.vision

object ClassIconReader {

    const val MIN_SCORE = 0.61f

    internal val TEMPLATE_SEEDS: Map<ServantClass, String> = linkedMapOf(
        ServantClass.SABER to "e007",
        ServantClass.ARCHER to "e035",
        ServantClass.LANCER to "e066",
        ServantClass.RIDER to "e096",
        ServantClass.CASTER to "e129",
        ServantClass.ASSASSIN to "e168",
        ServantClass.BERSERKER to "e200",
        ServantClass.RULER to "e267",
        ServantClass.ALTER_EGO to "e313",
        ServantClass.MOON_CANCER to "e237",
        ServantClass.FOREIGNER to "e261",
        ServantClass.PRETENDER to "e264",
        ServantClass.BEAST to "e242",
    )

    /** 模板内部的半边长：36×36。 */
    private const val HALF = 18

    private const val STRIDE = 3

    private const val TRIM = Gradients.PAD

    private val MIN_CHANNEL = PixelValue { p ->
        minOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF).toFloat()
    }

    private val library: Map<ServantClass, GradientTemplate> by TemplateIO.cached {
        TEMPLATE_SEEDS.keys.associateWith { cls ->
            val image = TemplateIO.loadResource("fgobot/templates/class/${cls.name.lowercase()}.tpl")
            require(image.width == 2 * (HALF + TRIM) && image.height == 2 * (HALF + TRIM)) {
                "职介模板 $cls 尺寸 ${image.width}x${image.height}，应为 ${2 * (HALF + TRIM)} 见方"
            }
            val g = Gradients.field(image, PixelRect(TRIM, TRIM, 2 * HALF, 2 * HALF), MIN_CHANNEL, what = "职介模板 $cls")
            val keep = ArrayList<Int>()
            for (y in 0 until g.height step STRIDE) for (x in 0 until g.width step STRIDE) keep += y * g.width + x
            GradientTemplate.of(g, keep.toIntArray())
        }
    }

    fun read(frame: Frame, e: SupportEntry): ServantClass? {
        if (!SupportList.isReference(frame)) return null
        return decide(scores(frame, left = 0, top = 0, labelY = e.labelY))
    }

    /**
     * 各职介模板在条目 [labelY] 的图标搜索窗里的最高分。[image] 是屏幕上以 ([left], [top]) 为左上角的一块
     * （整帧就是 0, 0；测试拿 Task 8 的裁图读）。搜索窗按视口裁完没有位置时返回空表。
     */
    internal fun scores(image: Frame, left: Int, top: Int, labelY: Int): Map<ServantClass, Float> {
        val xs = Rois.CLASS_ICON_CENTER_X
        val cyMin = maxOf(labelY + Rois.CLASS_ICON_CENTER_DY.first, Rois.SUPPORT_VIEWPORT_TOP + TRIM + HALF)
        val cyMax = minOf(labelY + Rois.CLASS_ICON_CENTER_DY.last, Rois.SUPPORT_VIEWPORT_BOTTOM - TRIM - HALF)
        if (cyMin > cyMax) return emptyMap()
        val rect = PixelRect(
            left = xs.first - HALF - left,
            top = cyMin - HALF - top,
            width = xs.last - xs.first + 2 * HALF,
            height = cyMax - cyMin + 2 * HALF,
        )
        val field = Gradients.field(image, rect, MIN_CHANNEL, what = "职介图标搜索窗（labelY $labelY）")
        return library.mapValues { (_, t) -> t.bestScore(field) }
    }

    /** argmax；最高分 < [MIN_SCORE] 或表为空 → null。 */
    internal fun decide(scores: Map<ServantClass, Float>): ServantClass? {
        val best = scores.maxByOrNull { it.value } ?: return null
        return if (best.value >= MIN_SCORE) best.key else null
    }
}
