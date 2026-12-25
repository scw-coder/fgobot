package fgobot.vision

import kotlin.math.abs

/**
 * 卡型识别：按卡面底色的色相判定红/蓝/绿。
 *
 * 不用模板匹配「力击/技击/迅击」三个字，原因有二：
 * 一是三种底色在色相环上相距较远，是最易区分的一组信号；
 * 二是卡片有上下浮动动画，模板匹配需先垂直对齐，而区域平均色相对位移不敏感——
 * 取样窗口开得比浮动幅度大即可，省掉整个对齐环节。
 */
object CardTypeReader {

    private val HUE_BUSTER get() = BattleConfig.current.vision.busterHue.toFloat()   // 红
    private val HUE_ARTS get() = BattleConfig.current.vision.artsHue.toFloat()    // 蓝
    private val HUE_QUICK get() = BattleConfig.current.vision.quickHue.toFloat()    // 绿

    private val HUE_TOLERANCE get() = BattleConfig.current.vision.hueTolerance

    private val references by TemplateIO.cached {
        CardType.entries.map { it to baseHue(it) }
    }

    /**
     * 把色相分类成卡型，返回类型与置信度。命令卡与宝具卡共用同一套基准色相与
     * 同一条置信度公式——基准色相只能有一份，两份迟早漂移（见 Task 7）。
     */
    fun classifyHue(hue: Float): Pair<CardType, Float> {
        val (type, distance) = references
            .map { (t, ref) -> t to hueDistance(hue, ref) }
            .minBy { it.second }
        val confidence = (1f - distance / HUE_TOLERANCE).coerceIn(0f, 1f)
        return type to confidence
    }

    /** @return 该卡位的卡型与置信度。 */
    fun readSlot(frame: Frame, slot: Int): Pair<CardType, Float> {
        require(slot in 1..5) { "命令卡 slot 必须在 1..5，实际 $slot" }
        return classifyHue(frame.meanHsv(Rois.cardTypeProbe(slot)).h)
    }

    /** 从左到右读取全部 5 张命令卡。 */
    fun readAll(frame: Frame): List<Pair<CardType, Float>> = (1..5).map { readSlot(frame, it) }

    /**
     * [type] 的基准色相（度）。[CardOwnerMatcher] 拿它把卡面底色从归属模板里掩掉——
     * 基准色相只能有一份，理由同 [classifyHue]。
     */
    internal fun baseHue(type: CardType): Float = when (type) {
        CardType.BUSTER -> HUE_BUSTER
        CardType.ARTS -> HUE_ARTS
        CardType.QUICK -> HUE_QUICK
    }

    /** 色相是角度量，两个色相的距离取环上最短弧，最大 180 度。 */
    internal fun hueDistance(a: Float, b: Float): Float {
        val d = abs(a - b) % 360f
        return if (d > 180f) 360f - d else d
    }
}
