package fgobot.app

import fgobot.script.Cursor
import fgobot.script.Phase
import fgobot.script.QueueStep
import fgobot.vision.CardSnapshot
import fgobot.vision.Scene
import org.junit.Assert.*
import org.junit.Test

class SamplingCadenceTest {
    private val boundary = Cursor(listOf(QueueStep.TurnBoundary(1)))

    @Test
    fun longTurnAnimationBacksOffThenRestoresImmediatelyOnInteractiveScene() {
        val cadence = BattleSamplingCadence()
        assertEquals(100L, cadence.periodMs(Scene.ANIMATING, boundary, 0))
        assertEquals(100L, cadence.periodMs(Scene.ANIMATING, boundary, 999))
        assertEquals(250L, cadence.periodMs(Scene.WAVE_TRANSITION, boundary, 1000))
        for (scene in listOf(Scene.SKILL_PHASE, Scene.CARD_SELECT, Scene.TARGET_SELECT, Scene.UNKNOWN, Scene.BATTLE_END)) {
            assertEquals(100L, cadence.periodMs(scene, boundary, 1200))
        }
        assertEquals(100L, cadence.periodMs(Scene.ANIMATING, boundary, 1300))
        assertEquals(100L, cadence.periodMs(Scene.ANIMATING, boundary, 2299))
    }

    @Test
    fun skillSpeedupAndCardActionsNeverBackOffEvenWhenSceneLooksAnimated() {
        for (step in listOf(QueueStep.TapSkill(1, 1, false), QueueStep.TapSpeedUp(), QueueStep.TapAttack())) {
            for (phase in Phase.entries) {
                val cursor = Cursor(listOf(step), phase = phase)
                val cadence = BattleSamplingCadence()
                for (scene in Scene.entries) {
                    assertEquals(100L, cadence.periodMs(scene, cursor, 0))
                    assertEquals(100L, cadence.periodMs(scene, cursor, 10_000))
                }
            }
        }
    }

    @Test
    fun newTurnAndMissingFrameRestartFastSampling() {
        val cadence = BattleSamplingCadence()
        cadence.periodMs(Scene.ANIMATING, boundary, 0)
        assertEquals(250L, cadence.periodMs(Scene.ANIMATING, boundary, 1500))
        val second = Cursor(listOf(QueueStep.TurnBoundary(1), QueueStep.TurnBoundary(2)), index = 1)
        assertEquals(100L, cadence.periodMs(Scene.ANIMATING, second, 1600))
        cadence.reset()
        assertEquals(100L, cadence.periodMs(Scene.ANIMATING, second, 4000))
    }

    @Test
    fun loadingBackoffDoesNotSleepPastExistingDeadline() {
        assertEquals(100L, SamplingCadence.loading(999, 20000))
        assertEquals(250L, SamplingCadence.loading(1000, 19000))
        assertEquals(50L, SamplingCadence.loading(19950, 50))
        assertEquals(0L, SamplingCadence.loading(20000, 0))
        assertEquals(100L, SamplingCadence.observation(Scene.UNKNOWN))
        assertEquals(250L, SamplingCadence.observation(Scene.UNKNOWN, unknownReported = true))
        assertEquals(250L, SamplingCadence.observation(Scene.SKILL_PHASE))
    }

    @Test
    fun passiveWaitStillTimesOutAt120SecondsAndUsesFewerFrames() {
        var now = 0L
        var frames = 0
        val processor = FrameProcessor(100L, { now }, { error("等待演出不能点击") })
        val probes = FrameProbes({ false }, { false }, { false }, { CardSnapshot(emptyList(), emptyList()) })
        val cadence = BattleSamplingCadence()
        var cursor = boundary
        while (now <= 120_000L) {
            val outcome = processor.onFrame(Scene.ANIMATING, Double.POSITIVE_INFINITY, cursor, probes)
            frames++
            if (outcome is FrameOutcome.Failed) {
                assertEquals(120_000L, now)
                assertTrue("降频后 120 秒应少于 500 帧，实际 "+frames, frames < 500)
                return
            }
            cursor = (outcome as FrameOutcome.Continue).next
            now += cadence.periodMs(Scene.ANIMATING, cursor, now)
        }
        fail("必须保留原来的 120 秒停机上限")
    }
}
