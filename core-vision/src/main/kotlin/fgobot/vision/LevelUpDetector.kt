package fgobot.vision

import fgobot.vision.Rois.LevelAnchor
import fgobot.vision.Rois.LevelAnchor.*

/** 仅在已标定机型的从者强化页工作。弹层会露出底页按钮，先识别最上层。 */
object LevelUpDetector {
    private val templates by TemplateIO.cached {
        LevelAnchor.entries.associateWith { TemplateIO.loadResource("fgobot/templates/level_${it.name.lowercase()}.tpl") }
    }

    private fun Frame.hit(anchor: LevelAnchor, rect: PixelRect = anchor.rect): Boolean =
        matchTemplate(this, templates.getValue(anchor), rect).score >= 0.85f

    fun detect(frame: Frame): LevelUpScene = with(frame) {
        if (width != Rois.REFERENCE_WIDTH || height != Rois.REFERENCE_HEIGHT) return LevelUpScene.UNKNOWN
        when {
            hit(DUPLICATE) && hit(DUPLICATE_TEXT) -> LevelUpScene.DUPLICATE
            hit(NO_MATCH) && hit(CHANGE_FILTER) -> LevelUpScene.NO_MATERIALS
            hit(OVERFLOW) && hit(UNUSED) -> LevelUpScene.OVERFLOW
            hit(ASCENSION) -> ascension(this)
            hit(DIALOG) -> if (hit(EXPERIENCE) && hit(EXECUTE)) LevelUpScene.RECOMMEND else LevelUpScene.UNKNOWN
            hit(CONFIRM) -> if (hit(QUESTION) && canDecide()) LevelUpScene.CONFIRM else LevelUpScene.UNKNOWN
            // 成功、大成功和角色立绘出现前的演出共用同一块结果面板，位置与选材页预览不同。
            // 淡出成近黑时 NCC 仍可能很高，要求结果标题保持亮底。
            hit(RESULT) && hit(RESULT_STATS) && meanIntensity(RESULT.rect) >= 125 ->
                if (hit(LIMIT)) LevelUpScene.LIMIT_RESULT else LevelUpScene.RESULT
            hit(PAGE) -> selection(this)
            hit(ASCENSION_BG) -> when {
                hit(REWARD) || hit(NEW_SKILL) -> LevelUpScene.ASCENSION_RESULT
                // 对话框压住「上限解放」。核对右侧暗框、框外白底及下方等级，不依赖角色立绘或台词。
                meanIntensity(Rois.ASCENSION_SPEECH) < 100 &&
                    meanIntensity(Rois.ASCENSION_SPEECH_EDGE) > 150 && hit(UNLOCK_LEVEL) ->
                    LevelUpScene.ASCENSION_DIALOGUE
                hit(UNLOCK) && hit(UNLOCK_LEVEL) -> LevelUpScene.ASCENSION_RESULT
                else -> LevelUpScene.UNKNOWN
            }
            hit(REWARD) && hit(TAP_SCREEN) -> LevelUpScene.ASCENSION_RESULT
            hasHalo() -> LevelUpScene.ANIMATION
            else -> LevelUpScene.UNKNOWN
        }
    }

    private fun Frame.canDecide() = hit(DECIDE) && meanIntensity(Rois.ASCENSION_DECIDE_FACE) >= 180

    private fun ascension(frame: Frame): LevelUpScene = with(frame) {
        when {
            hit(ASCENSION_TITLE) -> if (hit(QUESTION, Rois.ASCENSION_QUESTION) && canDecide())
                LevelUpScene.ASCENSION_CONFIRM else LevelUpScene.UNKNOWN
            !hit(ASCENSION_ITEMS) -> LevelUpScene.UNKNOWN
            hit(BACK_HINT) && hit(BACK_TO_LEVEL) -> LevelUpScene.BACK_TO_LEVEL
            !hit(ENHANCE, Rois.LEVEL_ENHANCE_SEARCH) -> LevelUpScene.UNKNOWN
            // 正向操作提示和可用按钮必须同时成立。材料有红色缺额提示时不消耗。
            meanIntensity(Rois.LEVEL_BUTTON_FACE) < 150 || hasRedAmount(Rois.LEVEL_QP) ||
                Rois.ASCENSION_QUANTITIES.any { hasRedAmount(it) } -> LevelUpScene.ASCENSION_BLOCKED
            hit(FILLED, Rois.ASCENSION_READY) && meanIntensity(Rois.LEVEL_BUTTON_FACE) >= 180 ->
                LevelUpScene.ASCENSION
            else -> LevelUpScene.UNKNOWN
        }
    }

    private fun Frame.hasRedAmount(rect: PixelRect): Boolean {
        var red = 0
        for (y in rect.top until rect.top + rect.height step 2) {
            for (x in rect.left until rect.left + rect.width step 2) {
                val p = pixel(x, y)
                if ((p shr 16 and 255) > 190 && (p shr 8 and 255) < 65 && (p and 255) < 80 && ++red >= 15) return true
            }
        }
        return false
    }

    private fun selection(frame: Frame): LevelUpScene = with(frame) {
        // 等级上限页推荐选择变暗，升级剩余为 0。接近上限时经验条也可能几乎全满。
        val recommendEnabled = meanIntensity(RECOMMEND.rect) >= 95
        if (!recommendEnabled && hit(ZERO)) {
            // 「前往圣杯转临」也在同一位置。只允许文字和操作说明均为灵基再临的入口。
            return if (hit(ASCENSION_HINT) && hit(OPEN_ASCENSION)) LevelUpScene.ASCENDABLE else LevelUpScene.CAPPED
        }
        when (ServantLevelCap.read(this)) {
            true -> return LevelUpScene.CAPPED
            null -> return LevelUpScene.UNKNOWN
            false -> Unit
        }
        if (!recommendEnabled || !hit(RECOMMEND)) return LevelUpScene.UNKNOWN
        val button = meanIntensity(Rois.LEVEL_BUTTON_FACE)
        val slot = meanIntensity(Rois.LEVEL_SLOT)
        when {
            button in 80..140 && slot in 65..110 && hit(EMPTY) -> LevelUpScene.EMPTY
            button >= 180 && slot > 110 && hit(FILLED) && hit(PREVIEW) &&
                hit(ENHANCE, Rois.LEVEL_ENHANCE_SEARCH) -> LevelUpScene.FILLED
            else -> LevelUpScene.UNKNOWN
        }
    }

    private fun Frame.meanIntensity(region: PixelRect): Int {
        var sum = 0
        var count = 0
        for (y in region.top until region.top + region.height step 4) {
            for (x in region.left until region.left + region.width step 4) {
                val p = pixel(x, y)
                sum += (p shr 16 and 255) + (p shr 8 and 255) + (p and 255)
                count++
            }
        }
        return sum / (count * 3)
    }

    // 光环会转动，卡背也会盖住下半圈。四角都要有青色光线，且背景须有大片黑色。
    private fun Frame.hasHalo(): Boolean {
        var dark = 0
        var total = 0
        for ((left, top, w, h) in Rois.LEVEL_HALO) {
            var cyan = 0
            var samples = 0
            for (y in top until top + h step 6) for (x in left until left + w step 6) {
                val p = pixel(x, y)
                val r = p shr 16 and 255
                val g = p shr 8 and 255
                val b = p and 255
                if (r < 120 && g > 160 && b > 190) cyan++
                if (r < 50 && g < 50 && b < 70) dark++
                samples++
            }
            if (cyan * 100 < samples * (if (top == 0) 8 else 1)) return false
            total += samples
        }
        return dark * 5 > total
    }
}
