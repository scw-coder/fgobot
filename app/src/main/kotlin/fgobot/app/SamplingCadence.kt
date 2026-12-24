package fgobot.app

import fgobot.script.Cursor
import fgobot.script.QueueStep
import fgobot.vision.Scene

/** 只给被动等待降频；技能、选卡、加速点击和 UNKNOWN 帧计数始终保持原来的节奏。 */
internal object SamplingCadence {
    const val ACTIVE_MS = 100L
    const val IDLE_MS = 250L
    const val BACKOFF_AFTER_MS = 1_000L

    fun observation(scene: Scene?, unknownReported: Boolean = false): Long =
        if (scene == Scene.UNKNOWN && !unknownReported) ACTIVE_MS else IDLE_MS

    fun loading(elapsedMs: Long, remainingMs: Long): Long =
        (if (elapsedMs >= BACKOFF_AFTER_MS) IDLE_MS else ACTIVE_MS).coerceAtMost(remainingMs.coerceAtLeast(0L))
}

/** 一局一份；长演出等待满 1 秒后才降至 4 fps，场景或队列步骤变化立即恢复。 */
internal class BattleSamplingCadence {
    private var idleSince: Long? = null
    private var idleStep: Int? = null

    fun periodMs(scene: Scene, cursor: Cursor, nowMs: Long): Long {
        val passive = cursor.current is QueueStep.TurnBoundary || cursor.finished
        if (!passive || (scene != Scene.ANIMATING && scene != Scene.WAVE_TRANSITION)) {
            reset()
            return SamplingCadence.ACTIVE_MS
        }
        if (idleStep != cursor.index) {
            idleStep = cursor.index
            idleSince = nowMs
        }
        return if (nowMs - checkNotNull(idleSince) >= SamplingCadence.BACKOFF_AFTER_MS) {
            SamplingCadence.IDLE_MS
        } else SamplingCadence.ACTIVE_MS
    }

    fun reset() {
        idleSince = null
        idleStep = null
    }
}
