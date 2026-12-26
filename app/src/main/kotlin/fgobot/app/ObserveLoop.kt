package fgobot.app

import android.util.Log
import fgobot.vision.BattleState
import fgobot.vision.DefaultVision
import fgobot.vision.LevelUpDetector
import fgobot.vision.LevelUpScene
import fgobot.vision.Scene
import fgobot.vision.Vision
import fgobot.vision.readForDebug
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * 只读观察循环约 4 fps；UNKNOWN 报警前仍为 10 fps，保留连续 30 帧报警的原有计数节奏。
 *
 * 本计划全程不发任何点击——这个循环只是「看」，把识别结果回调出去展示。
 * Plan 2 会在同一个骨架上接入注入层。
 *
 * 连续无法识别时不静默继续，而是回调 [onError] 让悬浮窗变红。spec §7 的原则是
 * 「宁可停下来报错，也不能盲点」；观察阶段虽然不会点，但同样要把识别失败暴露出来，
 * 否则 Plan 2 接上注入层时才发现识别一直是坏的。
 *
 * `onState`/`onError` 都在本循环自己的工作线程上被调用，**不做任何线程切换**——
 * 调用方（`OverlayService`）如果要更新 UI，必须自己切回主线程，这里不替它做，
 * 因为把"要不要切线程"这个决定留给调用方，比在库内部悄悄 post 一个 Handler
 * 更不容易踩"重复切换"或"调用方本来就在别的线程"这类坑。
 *
 * ### `onError` 只在跨过阈值的那一帧触发一次，而不是持续触发
 *
 * 计数状态机抽在 [UnknownStreakGate] 里单独做了纯逻辑单测。这里选择"只触发一次"
 * 而不是"只要还在 UNKNOWN 就每帧都触发"，是因为 [onState] 每帧仍然会正常调用
 * （哪怕这一帧是 UNKNOWN），如果 [onError] 也每帧都发，两个回调会在同一帧里都被
 * 调用，调用方要在两者之间反复判断"以哪个为准"才能不闪烁；改成"报一次，之后
 * 用 onState 里的 scene 自己判断是否清除告警"，调用方逻辑更简单（见
 * `OverlayService.startCapture` 的接线）。
 */
class ObserveLoop(
    private val capturer: ScreenCapturer,
    vision: Vision? = null,
    private val onState: (BattleState, Long) -> Unit,
    private val onError: (String) -> Unit,

    private val timing: Boolean = false,
    private val onLevelUp: ((LevelUpScene) -> Unit)? = null,
) {

    private val lifecycle = Any()
    private var worker: Thread? = null
    private var activeRun: AtomicBoolean? = null
    private var restartRequested = false

    /**
     * 本帧各段耗时（毫秒），每帧开头清空。只被工作线程读写，不跨线程。
     *
     * 只有在本类**自己构造** [DefaultVision] 时才会被填充：调用方从构造参数传入
     * 自己的 [Vision] 实现时（单测常这么做），这里拿不到分段回调，日志会退化成
     * 只有 `cap` 和 `total`。这是有意的降级而不是缺陷——分段计时是 [DefaultVision]
     * 的内部构造，本类不该为了拿到它去改 [Vision] 接口本身。
     */
    private val stages = LinkedHashMap<String, Long>()

    private val vision: Vision = vision ?: if (timing) {
        DefaultVision(onStage = { name, nanos -> stages[name] = nanos / 1_000_000 })
    } else {
        DefaultVision()
    }

    fun start() = synchronized(lifecycle) {
        if (worker != null) {
            // stop 的 join 超时也保留旧线程；请求延后重启，绝不把旧线程的停止标志改回 true。
            if (activeRun?.get() == false) restartRequested = true
        } else {
            launchLocked()
        }
    }

    /** 只在 lifecycle 锁内调用，每代线程拥有独立停止标志。 */
    private fun launchLocked() {
        val active = AtomicBoolean(true)
        activeRun = active
        restartRequested = false
        worker = thread(start = false, name = "fgobot-observe") {
            val unknownGate = UnknownStreakGate(UNKNOWN_LIMIT)
            var unknownReported = false
            try {
                while (active.get()) {
                    val began = System.nanoTime()
                    if (timing) stages.clear()
                    val frame = capturer.capture()
                    val capturedAt = System.nanoTime()
                    if (!active.get()) break
                    if (frame == null) {
                        Thread.sleep(SamplingCadence.IDLE_MS)
                        continue
                    }
                    // 只读展示和执行用同一套强化判据，不将强化场景送入战斗引擎。
                    if (onLevelUp != null) {
                        val level = LevelUpDetector.detect(frame)
                        if (!active.get()) break
                        if (level != LevelUpScene.UNKNOWN) {
                            onLevelUp.invoke(level)
                            unknownGate.reset()
                            unknownReported = false
                            Thread.sleep(SamplingCadence.IDLE_MS)
                            continue
                        }
                    }
                    val state = vision.readForDebug(frame)
                    if (!active.get()) break
                    val elapsedMs = (System.nanoTime() - began) / 1_000_000
                    if (timing) {
                        val captureMs = (capturedAt - began) / 1_000_000
                        val detail = stages.entries.joinToString(" ") { "${it.key}=${it.value}" }
                        Log.i(TIMING_TAG, "cap=$captureMs $detail total=$elapsedMs scene=${state.scene}")
                    }
                    onState(state, elapsedMs)
                    if (state.scene != Scene.UNKNOWN) unknownReported = false
                    if (active.get() && unknownGate.onFrame(state.scene == Scene.UNKNOWN)) {
                        unknownReported = true
                        onError("连续 $UNKNOWN_LIMIT 帧无法识别场景")
                    }
                    val remaining = SamplingCadence.observation(state.scene, unknownReported) - elapsedMs
                    if (remaining > 0) Thread.sleep(remaining)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Exception) {
                if (active.get()) {
                    Log.e(TAG, "观察线程异常，停止观察", e)
                    try {
                        onError("观察已停止：${e.javaClass.simpleName}：${e.message ?: "未知错误"}")
                    } catch (callbackError: Exception) {
                        Log.e(TAG, "报告观察异常失败", callbackError)
                    }
                }
            } finally {
                synchronized(lifecycle) {
                    active.set(false)
                    worker = null
                    activeRun = null
                    if (restartRequested) launchLocked()
                }
            }
        }.also { it.start() }
    }

    fun stop() {
        val previous = synchronized(lifecycle) {
            restartRequested = false
            activeRun?.set(false)
            worker
        }
        previous?.interrupt()
        // 回调可能在观察线程内调用 stop，不能 join 自己；也不持锁等待 finally。
        if (previous != null && previous !== Thread.currentThread()) previous.join(1000)
    }

    private companion object {
        const val TAG = "fgobot.Observe"
        /** spec §7：连续 30 帧 UNKNOWN 即报错。 */
        const val UNKNOWN_LIMIT = 30

        /** 分段计时专用 tag，与状态日志分开，方便 `adb logcat -s fgobot.Timing` 单独收。 */
        const val TIMING_TAG = "fgobot.Timing"
    }
}
