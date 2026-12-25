package fgobot.vision

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs

/** 所有字段必填。资源包在落盘前和冷启动时使用同一套校验。 */
@Serializable
data class BattleConfig(
    val schema: Int,
    val timing: Timing,
    val vision: VisionRules,
    val position: Position,
) {
    @Serializable
    data class Timing(
        val pressMs: Long,
        val settleMs: Long,
        val cardIntervalMs: Long,
        val cardPlanWindowMs: Long,
        val actionTimeoutMs: Long,
        val cardExitTimeoutMs: Long,
        val skillCooldownCheckMs: Long,
    ) {
        init {
            require(pressMs in 40..100 && settleMs in 300..800 && cardIntervalMs in 200..800)
            require(cardPlanWindowMs == 0L || cardPlanWindowMs in cardIntervalMs..1000L)
            require(actionTimeoutMs in 6000..15000 && cardExitTimeoutMs in 8000..20000)
            require(skillCooldownCheckMs in 3500..6000 && skillCooldownCheckMs + 1000 <= actionTimeoutMs)
        }
    }

    @Serializable
    data class VisionRules(
        val stableFrames: Int,
        val stableMaxDiff: Double,
        val backThreshold: Float,
        val cardConfidence: Float,
        val busterHue: Int,
        val artsHue: Int,
        val quickHue: Int,
        val hueTolerance: Int,
    ) {
        init {
            require(stableFrames in 2..6 && stableMaxDiff in 6.0..13.0)
            require(backThreshold in 0.60f..0.95f && cardConfidence in 0.6f..0.95f)
            require(busterHue in 0..30 && artsHue in 190..240 && quickHue in 65..115)
            require(hueTolerance in 50..100)
            // 不允许相邻色相的接受范围相交。
            val separation = minOf(quickHue - busterHue, artsHue - quickHue, 360 - artsHue + busterHue)
            require(2 * hueTolerance * (1f - cardConfidence) < separation)
        }
    }

    /** 偏移量以屏幕宽高为单位，取样框与点击区域一起移动。 */
    @Serializable
    data class Position(
        val backDx: Float, val backDy: Float,
        val cardDx: Float, val cardDy: Float,
        val nobleDx: Float, val nobleDy: Float,
    ) {
        init {
            require(listOf(backDx, backDy, cardDx, cardDy, nobleDx, nobleDy).all { abs(it) <= 0.025f })
        }
    }

    init {
        require(schema == 1)
    }

    companion object {
        const val PATH = "fgobot/battle.json"
        const val MAX_BYTES = 8192

        fun parse(bytes: ByteArray): BattleConfig {
            require(bytes.size in 1..MAX_BYTES)
            return Json.decodeFromString<BattleConfig>(bytes.decodeToString(throwOnInvalidSequence = true))
        }

        // 与模板共享缓存代次，应用下载包、恢复内置版本时同步失效。
        val current by TemplateIO.cached { TemplateIO.open(PATH).use { parse(it.readBytes()) } }
    }
}
