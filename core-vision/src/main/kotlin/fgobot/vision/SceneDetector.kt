package fgobot.vision

class SceneDetector(private val threshold: Float? = null) {

    private val tplAttack = ScaledTemplate("fgobot/templates/anchor_attack.tpl")
    private val tplBack = ScaledTemplate("fgobot/templates/anchor_back.tpl")
    private val tplTargetTitle = ScaledTemplate("fgobot/templates/anchor_target_title.tpl")
    private val tplOrderTitle = ScaledTemplate("fgobot/templates/anchor_order_title.tpl")
    private val tplDetailTitle = ScaledTemplate("fgobot/templates/anchor_detail_title.tpl")
    private val tplBattleResult = ScaledTemplate("fgobot/templates/anchor_battle_result.tpl")
    private val tplBondTitle = ScaledTemplate("fgobot/templates/anchor_bond_title.tpl")
    private val tplStartTask = ScaledTemplate("fgobot/templates/anchor_start_task.tpl")
    private val tplContinuePrompt = ScaledTemplate("fgobot/templates/anchor_continue_prompt.tpl")

    fun detect(frame: Frame): Scene {
        if (hit(frame, tplTargetTitle, Rois.SEARCH_TARGET_TITLE)) return Scene.TARGET_SELECT

        // 子项目 C：换人面板紧跟 TARGET_SELECT 之后判——它同样是半透明压暗层，
        // 排在 hasBlockingOverlay 之前才不会在暗色地图上被误判成 UNKNOWN（理由同第 1 条）。
        if (hit(frame, tplOrderTitle, Rois.SEARCH_ORDER_TITLE)) return Scene.ORDER_CHANGE

        // 子项目 E：从者状态窗也是压暗层，排在 hasBlockingOverlay 之前（见类注释第 1-ter 条）。
        if (hit(frame, tplDetailTitle, Rois.SEARCH_DETAIL_TITLE)) return Scene.SERVANT_DETAIL

        // 整帧亮度只测一次（PROBE_STEP 采样约 16 万像素/次），isWaveTransition 与
        // hasBlockingOverlay 都需要，避免同一件事在一帧里被算两遍。
        val whole = frame.meanValue(Rois.WAVE_FULL, PROBE_STEP)

        if (isWaveTransition(frame, whole)) return Scene.WAVE_TRANSITION
        if (hasBlockingOverlay(frame, whole)) return Scene.UNKNOWN
        // BATTLE_END 有两个锚点，任一命中即可——顶部那个会被通知/任务横幅整块盖住。
        // 详见 [Rois.ANCHOR_BOND_TITLE]。
        if (hit(frame, tplBattleResult, Rois.SEARCH_BATTLE_RESULT) ||
            hit(frame, tplBondTitle, Rois.SEARCH_BOND_TITLE)
        ) {
            return Scene.BATTLE_END
        }
        if (hit(frame, tplBack, Rois.SEARCH_BACK, backThreshold)) return Scene.CARD_SELECT
        if (hit(frame, tplAttack, Rois.SEARCH_ATTACK)) return Scene.SKILL_PHASE
        if (hit(frame, tplStartTask, Rois.SEARCH_START_TASK)) return Scene.UNKNOWN
        if (hit(frame, tplContinuePrompt, Rois.SEARCH_CONTINUE_PROMPT)) return Scene.UNKNOWN
        return Scene.ANIMATING
    }

    private val backThreshold get() = threshold ?: BattleConfig.current.vision.backThreshold

    private fun hit(frame: Frame, template: ScaledTemplate, search: Roi, minimum: Float = threshold ?: MATCH_THRESHOLD): Boolean =
        matchTemplate(frame, template.forFrame(frame), search).score >= minimum

    private fun hasBlockingOverlay(frame: Frame, whole: Float): Boolean {
        val center = frame.meanValue(Rois.POPUP_PROBE, PROBE_STEP)
        if (center >= POPUP_V_THRESHOLD) return false
        val areaFraction = Rois.POPUP_PROBE.w * Rois.POPUP_PROBE.h
        val periphery = computePeriphery(whole, center, areaFraction)
        if (periphery - center <= PERIPHERY_CONTRAST_MIN) return false
        val texture = frame.crop(Rois.POPUP_PROBE).horizontalGradientEnergy(TEXTURE_STEP)
        return texture < POPUP_TEXTURE_MAX
    }

    /**
     * 波次转场：全屏黑底，仅中央有「战斗 N/M」白字。
     *
     * 判据是「整屏极暗 且 中央横带明显亮于整屏」，不做文字识别——
     * 波次编号对状态机没用，只需要知道「正在转场，等着就行」。
     */
    private fun isWaveTransition(frame: Frame, whole: Float): Boolean {
        if (whole > WAVE_DARK_MAX) return false
        return frame.meanValue(Rois.WAVE_TEXT, PROBE_STEP) > whole + WAVE_TEXT_CONTRAST
    }

    companion object {
        /** NCC 命中阈值。spec §7 规定识别置信度低于 0.7 不动作。 */
        const val MATCH_THRESHOLD = 0.70f

        /**
         * 中央平均明度低于此值，才继续检查是否存在阻断弹窗（见 [hasBlockingOverlay]）。
         * 只是进入对比度判据前的一道快速短路（弹窗必然使中央变暗），不是最终判据——
         * 真正挡下 battle-result / card-select 等合法场景的是随后的
         * `periphery − center > [PERIPHERY_CONTRAST_MIN]`：这些场景虽然中央也不算
         * 顶亮，但中央并不比周围暗，对比度判据本身就会放行，即使把这个阈值调到
         * 0.6 也不会误伤它们。取 0.30 只是为了让明显很亮的画面（如三张
         * skill-phase-*，中央 V 集中在 0.941~0.945）尽早跳过这一整套弹窗检测，
         * 不必再算 periphery。
         */
        const val POPUP_V_THRESHOLD = 0.30f

        const val PERIPHERY_CONTRAST_MIN = 0.10f

        const val POPUP_TEXTURE_MAX = 5.0f

        /**
         * 纹理判据的像素步进。POPUP_PROBE 面积远大于 [NobleCardReader] 的取样窗口
         * （约 30 万像素 vs 数千像素），逐像素扫描不划算；弹窗与暗色地图背景在
         * 「平坦 vs 有纹理」这个特征上差异巨大（3.13 对 7.61，接近 2.4 倍），
         * 对采样密度不敏感，用 2 换速度是划算的（同一权衡见 [PROBE_STEP]）。
         */
        const val TEXTURE_STEP = 2

        /** 波次转场时整屏平均明度的上限。 */
        const val WAVE_DARK_MAX = 0.15f

        /** 波次转场时中央横带相对整屏的明度增量下限。 */
        const val WAVE_TEXT_CONTRAST = 0.05f

        /**
         * 亮度检测的像素步进。每隔 4 个像素取一个，运算量降到 1/16。
         * 这些判据针对的都是大面积均匀区域（全黑转场、纯色弹窗），
         * 对采样密度不敏感。
         */
        const val PROBE_STEP = 4

        internal fun computePeriphery(whole: Float, center: Float, areaFraction: Float): Float =
            (whole - center * areaFraction) / (1f - areaFraction)
    }
}

/**
 * 通过 [TemplateIO] 懒加载一个参考分辨率下的模板，并按目标帧的实际像素尺寸缓存
 * 缩放后的版本。
 *
 * 宽高分别按 frame.width/[Rois.REFERENCE_WIDTH]、frame.height/[Rois.REFERENCE_HEIGHT]
 * 独立缩放（而不是用单一比例同时缩放两轴），这样即使目标分辨率的长宽比与参考分辨率
 * 不同（例如 16:9 设备截图对上 2376x1080 这种更宽的参考图），缩放后的模板仍然和
 * 该分辨率下 SEARCH_* 换算出的搜索区成比例，不会因为形状被拉伸而拖累匹配分数、
 * 也不会因为某一轴缩得不够小而抛出「搜索区小于模板」的异常。
 *
 * 原为 [SceneDetector] 私有；[MasterMenuState] 需要同一套「按帧实际像素尺寸
 * 懒加载并缓存缩放模板」的逻辑（同一份 .tpl 资源、同一种参考分辨率换算），
 * 放宽到 internal 供模块内复用，不改变行为本身。
 */
internal class ScaledTemplate(private val resourcePath: String) {

    private class Images(val base: Frame) {
        val scaled = java.util.concurrent.ConcurrentHashMap<Pair<Int, Int>, Frame>()
    }

    private val images by TemplateIO.cached { Images(TemplateIO.loadResource(resourcePath)) }

    // ConcurrentHashMap，而非普通 HashMap：SceneDetector 实例可能被截图回调线程和
    // 主循环线程共用，并发的 getOrPut 在 HashMap 扩容期可能死循环或丢更新。
    // 成本可忽略——分辨率种类少，命中率接近 100%。
    fun forFrame(frame: Frame): Frame {
        val current = images
        val base = current.base
        if (frame.width == Rois.REFERENCE_WIDTH && frame.height == Rois.REFERENCE_HEIGHT) return base
        val targetW = scaledDimension(base.width, frame.width, Rois.REFERENCE_WIDTH)
        val targetH = scaledDimension(base.height, frame.height, Rois.REFERENCE_HEIGHT)
        return current.scaled.getOrPut(targetW to targetH) { base.scaledTo(targetW, targetH) }
    }

    private fun scaledDimension(baseLen: Int, frameLen: Int, referenceLen: Int): Int =
        (baseLen.toLong() * frameLen / referenceLen).toInt().coerceAtLeast(1)
}
