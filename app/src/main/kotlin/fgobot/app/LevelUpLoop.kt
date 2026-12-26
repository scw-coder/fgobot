package fgobot.app

import fgobot.input.InputInjector
import fgobot.input.tapChecked
import fgobot.script.LevelUpDecision
import fgobot.script.LevelUpFlow
import fgobot.vision.Frame
import fgobot.vision.LevelUpDetector
import fgobot.vision.LevelUpScene
import fgobot.vision.Rois
import kotlin.concurrent.thread

/** 与连战共用异步停止约定。一次运行独占截屏，onExit 后才恢复观察。 */
internal class LevelUpLoop(
    private val capturer: ScreenCapturer,
    private val injector: InputInjector,
    private val autoAscend: Boolean,
    private val onStatus: (String) -> Unit,
    private val onFinished: (String) -> Unit,
    private val onHalt: (String, Frame?) -> Unit,
    private val onExit: () -> Unit,
    private val clock: SessionClock = SessionClock.SYSTEM,
) : CaptureSession {
    @Volatile private var stopped = false
    private val worker = thread(start = false, name = "fgobot-level-up") { runBlocking() }

    fun start() = worker.start()

    override fun stop() {
        stopped = true
        worker.interrupt()
    }

    internal fun runBlocking() {
        var lastFrame: Frame? = null
        try {
            val flow = LevelUpFlow(clock.nowMs(), autoAscend)
            while (!stopped) {
                val frame = capturer.capture()
                if (stopped) return
                if (frame != null) {
                    lastFrame = frame
                    check(frame.width == Rois.REFERENCE_WIDTH && frame.height == Rois.REFERENCE_HEIGHT) {
                        "从者升级仅支持 ${Rois.REFERENCE_WIDTH}×${Rois.REFERENCE_HEIGHT} 横屏"
                    }
                }
                // 没截到帧也要推进超时，同时打断连续两帧的判断。
                val scene = frame?.let(LevelUpDetector::detect) ?: LevelUpScene.UNKNOWN
                if (stopped) return
                when (val decision = flow.step(scene, clock.nowMs())) {
                    LevelUpDecision.Wait -> Unit
                    is LevelUpDecision.Tap -> {
                        if (stopped) return
                        injector.tapChecked(decision.button.nx, decision.button.ny)
                        onStatus(decision.status)
                    }
                    is LevelUpDecision.Finish -> return onFinished(decision.message)
                    is LevelUpDecision.Halt -> return onHalt(decision.message, lastFrame)
                }
                clock.sleep(120L)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            if (!stopped) onHalt("升级停止，${e.message ?: e.javaClass.simpleName}", lastFrame)
        } finally {
            onExit()
        }
    }
}
