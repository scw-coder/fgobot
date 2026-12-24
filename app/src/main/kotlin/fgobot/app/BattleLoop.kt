package fgobot.app

import android.util.Log
import fgobot.input.InputInjector
import fgobot.input.tapChecked
import fgobot.script.Axis
import fgobot.script.Cursor
import fgobot.script.Decision
import fgobot.script.Engine
import fgobot.script.Expect
import fgobot.script.HaltReason
import fgobot.script.MIN_STABLE_FRAMES
import fgobot.script.Phase
import fgobot.script.Probe
import fgobot.script.QueueStep
import fgobot.script.ResolveResult
import fgobot.script.TapPoint
import fgobot.script.compileAxis
import fgobot.script.expectationOf
import fgobot.vision.Card
import fgobot.vision.CardOwnerMatcher
import fgobot.vision.CardSnapshot
import fgobot.vision.DefaultVision
import fgobot.vision.Frame
import fgobot.vision.FrameStability
import fgobot.vision.MasterMenuState
import fgobot.vision.OrderChangePanel
import fgobot.vision.OwnerReference
import fgobot.vision.Scene
import fgobot.vision.SkillBarSnapshot
import fgobot.vision.SkillConfirmDialog
import fgobot.vision.SpeedUpIndicator
import fgobot.vision.TurnDigitReader
import fgobot.vision.Vision
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class BattleLoop(
    private val capturer: ScreenCapturer,
    private val injector: InputInjector,
    private val axis: Axis,
    private val vision: Vision = DefaultVision(),
    /**
     * 开打前的一次阵容核对（子项目 B）。接线细节与"只跑一次"的守卫见 [LineupGate]；
     * 三种 [ResolveResult] 各自的处理见 [runLoop] 里对 [LineupGate.Outcome] 的分支。
     *
     * `null` = 不核对、直接按传进来的 [axis] 跑（子项目 A：连续出击的第二局起，阵容预检只在首局跑，
     * 后续局按首局核对通过后的轴执行，spec §五末尾 / C8）。
     */
    private val lineupCheck: LineupCheck?,

    private val onToast: (String) -> Unit,
    private val onStatus: (String) -> Unit,

    private val onFinished: (String) -> Unit,
    /**
     * 故障停机：要报警、要落盘。[frame] 是停机那一帧，排障时"报告说场景是 X"和
     * "那一帧长什么样"缺一不可；只有在**一帧都还没采到就崩了**的时候才为 null。
     */
    private val onHalt: (report: String, frame: Frame?) -> Unit,
    /**
     * 「技能加速」开关（子项目 E，E spec E5；App 里的设置见 [AppSettings]）。开局与阵容核对通过后的
     * 重编译**两处**都要带上它（`BattleLoopIntegrationTest.开加速时阵容核对通过与否都会点加速`）。
     * 默认 false 只为既有调用点不必改；生产路径由 `OverlayService` 按设置传。
     */
    private val speedUp: Boolean = false,
    /**
     * 阵容核对通过、按名字重写过槽位的轴，在本局里回调**一次**（在本循环的工作线程上）。
     * 子项目 A 的会话记下它，后续局用它跑、且不再核对（[lineupCheck] 传 null）。
     * 核对没跑（`lineupCheck == null`）、认不出退回按槽位跑、或阵容对不上停机时都不回调。
     */
    private val onAxisResolved: (Axis) -> Unit = {},
) {

    private val running = AtomicBoolean(false)
    private var worker: Thread? = null

    /**
     * 崩溃报告要说清"崩在第几步、崩在哪一帧"，而这两样都是循环体里的局部变量。
     * 放在这个小盒子里由工作线程独占读写，`catch` 块在**同一个线程**里读，
     * 不涉及跨线程可见性。
     */
    private class LoopState {
        var cursor: Cursor? = null
        var frame: Frame? = null
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        worker = thread(name = "fgobot-battle") {
            val state = LoopState()
            try {
                runLoop(state)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                running.set(false)
                Log.i(TAG, "执行循环被中断，退出")
            } catch (e: Throwable) {
                running.set(false)
                val c = state.cursor
                val text = HaltReport.formatCrash(e, axis.name, c?.index, c?.current)
                Log.e(TAG, text, e)
                onHalt(text, state.frame)
            }
        }
    }

    private fun runLoop(state: LoopState) {
        // 局部 var 遮蔽同名的构造参数：阵容核对通过（Resolved）后，本函数余下部分
        // 都要按重写后的轴跑。构造参数本身保持不可变——`start()` 的 catch 块里
        // `axis.name` 取的是原始轴名，与重写无关（resolveByName 不改 name 字段），
        // 两边取到的值恒等，谈不上不一致。
        var axis = this.axis
        var cursor = Cursor(compileAxis(axis, speedUp))
        state.cursor = cursor
        var lastReportedTurn = 0
        /** 上一帧，只用来算帧间稳定性（D1）。 */
        var prevFrame: Frame? = null
        val cadence = BattleSamplingCadence()
        var samplePeriodMs = FRAME_INTERVAL_MS
        val processor = FrameProcessor(
            framePeriodMs = FRAME_INTERVAL_MS,
            clockMs = { System.nanoTime() / 1_000_000 },
            dispatchTap = { point -> injector.tapChecked(point.nx, point.ny) },
            onSkillReturn = { elapsed, diff ->
                Log.i(SPEEDUP_TAG, "技能图标已确认冷却，等待 ${elapsed}ms，战场差异=$diff")
            },
        )
        val lineupGate = lineupCheck?.let { LineupGate(it::check) }
        val lineupHandler = LineupOutcomeHandler(running, onHalt, onToast, speedUp)

        // 子项目 E。参考图按场上位置存，一局一份（一次 start 就是一局）：E spec E2「不跨局缓存」——
        // 同一从者换了灵衣相似度只剩 0.70，拿上一局的图认这一局的卡只会停机。换人后重取同一位置时
        // 直接覆盖旧图（assignOwners 不收同一位置的两张图）。只在本工作线程里读写，不涉及跨线程。
        val references = mutableMapOf<Int, OwnerReference>()
        val speedUpTracker = SpeedUpTracker()
        Log.i(SPEEDUP_TAG, if (speedUp) "技能加速：开" else "技能加速：关")

        while (running.get()) {
            val began = System.nanoTime()
            val frame = capturer.capture()
            if (frame == null) {
                cadence.reset()
                samplePeriodMs = FRAME_INTERVAL_MS
                prevFrame = null
                // 采不到帧不重置卡死计时：截屏坏了 8 秒，游戏那边发生了什么完全
                // 不可知，此时"停下来"就是对的（总 spec §7）。代价是这种情况下
                // 停机报文里的"场景一直是 X"说的是最后一帧的场景，不完全准确——
                // 落盘的那一帧能补上真相。
                Thread.sleep(FRAME_INTERVAL_MS)
                continue
            }
            state.frame = frame

            val scene = vision.detectScene(frame)

            // 帧间稳定性（D1）。第一帧没有前一帧可比，旋转导致尺寸变化时也没法逐
            // 像素比——两种情况都当成「在动」（正无穷），方向上是保守的：引擎会
            // 多等一帧，而不是在画面可能正在动的时候放行一枪。
            // 慢采样间隔不算已稳定：回到可操作画面后重新累积 100 ms 的相邻帧。
            val frameDiff = frameDiffOf(if (samplePeriodMs > FRAME_INTERVAL_MS) null else prevFrame, frame)
            prevFrame = frame
            // 每帧都打。噪声换的是 FrameStability.STABLE_MAX_DIFF 的标定依据——
            // 那个阈值是在 190ms 连拍上定的，而这里是 ~100ms，**必须靠这条日志
            // 在真实节奏上复核**。标定完成之后可以降级或去掉。
            Log.i(STABILITY_TAG, "diff=%.2f scene=%s".format(frameDiff, scene))

            val lineupOutcome = lineupGate?.onFrame(frame, scene, axis) ?: LineupGate.Outcome.Skip
            when (val result = lineupHandler.handle(lineupOutcome, axis, frame)) {
                is LineupOutcomeHandler.Result.Continue -> {
                    result.logMessage?.let { Log.i(LINEUP_TAG, it) }
                    axis = result.axis
                    if (lineupOutcome is LineupGate.Outcome.Rewritten) onAxisResolved(result.axis)
                    if (result.cursor != null) {
                        cursor = result.cursor
                        state.cursor = cursor
                    }
                }
                is LineupOutcomeHandler.Result.Halted -> {
                    Log.e(TAG, result.logMessage)
                    return
                }
            }

            if (shouldReportTurnCheck(scene, cursor.turnNo, lastReportedTurn)) {
                lastReportedTurn = cursor.turnNo
                val text = formatTurnCheck(cursor.turnNo, TurnDigitReader.read(frame))
                Log.i(TAG, text)
                onStatus(text)
            }

            val probes = FrameProbes(
                skillConfirmPresent = { SkillConfirmDialog.isPresent(frame) },
                skillConfirmOkDisabled = { SkillConfirmDialog.isOkDisabled(frame) },
                probe = { p ->
                    when (p) {
                        Probe.MasterMenuExpanded -> MasterMenuState.isExpanded(frame)
                        is Probe.OrderCardSelected -> OrderChangePanel.isCardSelected(frame, p.card)
                        Probe.OrderConfirmEnabled -> OrderChangePanel.isConfirmEnabled(frame)
                    }
                },
                // 读卡之后填归属：没有参考图（老轴）时 assignOwners 原样返回，不多花一点时间；
                // 有参考图时每张参考图约 20 ms（桌面 JVM），只在引擎要卡的那一帧付（见类注释的成本说明）。
                readCards = {
                    CardOwnerMatcher.assignOwners(frame, vision.readCards(frame), references.values.toList())
                        .also { Log.i(TAG, formatCards(it)) }
                },
                // 只在引擎发出 NeedReference 的那一帧被调，那时场景已经是静下来的 SERVANT_DETAIL——
                // captureReference 的纹理门挡不住非状态窗画面，挡住「截错画面」的是引擎那道场景判断。
                captureReference = { p ->
                    CardOwnerMatcher.captureReference(frame, p)?.also { references[p] = it } != null
                },
                skillBar = { servant -> SkillBarSnapshot.capture(frame, servant) },
            )

            when (val outcome = processor.onFrame(scene, frameDiff, cursor, probes)) {
                is FrameOutcome.Continue -> {
                    // 只记录、不停机（E spec E5）：在新游标交出去之前旁观一眼，不改它。
                    speedUpTracker.onFrame(cursor, outcome.next, scene) {
                        val started = System.nanoTime()
                        val visible = SpeedUpIndicator.isVisible(frame)
                        Log.i(SPEEDUP_TAG, "标记探测 visible=$visible 耗时=${(System.nanoTime() - started) / 1_000_000}ms")
                        visible
                    }?.let { Log.i(SPEEDUP_TAG, it) }
                    cursor = outcome.next
                    state.cursor = cursor
                }
                is FrameOutcome.Finished -> {
                    running.set(false)
                    Log.i(TAG, outcome.message)
                    Log.i(SPEEDUP_TAG, speedUpTracker.summary())
                    onFinished(outcome.message)
                    return
                }
                is FrameOutcome.Failed -> {
                    running.set(false)
                    val text = HaltReport.format(outcome.reason, axis.name)
                    Log.e(TAG, text)
                    Log.i(SPEEDUP_TAG, speedUpTracker.summary())
                    onHalt(text, frame)
                    return
                }
            }

            val elapsedMs = (System.nanoTime() - began) / 1_000_000
            samplePeriodMs = cadence.periodMs(scene, cursor, System.nanoTime() / 1_000_000)
            val remaining = samplePeriodMs - elapsedMs
            if (remaining > 0) Thread.sleep(remaining)
        }
    }

    fun stop() {
        running.set(false)
        worker?.join(STOP_JOIN_MS)
        worker = null
    }

    private companion object {
        const val TAG = "fgobot.Battle"

        /** 帧间稳定性读数单独一个 tag，方便标定时只抓它、平时整条过滤掉。 */
        const val STABILITY_TAG = "fgobot.Stability"

        /** 阵容核对相关的日志单独一个 tag，与主循环的其余日志分开看。 */
        const val LINEUP_TAG = "fgobot.Lineup"

        const val SPEEDUP_TAG = "fgobot.SpeedUp"

        const val FRAME_INTERVAL_MS = 100L

        /**
         * `stop()` 等工作线程收尾的上限。比 `ObserveLoop` 的 1000ms 长：停机路径上
         * `onHalt` 会在这个线程里把整帧写成 PNG 落盘（2376x1080 约几百毫秒），
         * 1 秒会经常等不满而留下一个还在写文件的线程。
         */
        const val STOP_JOIN_MS = 3000L
    }
}

/**
 * 开打前阵容核对的"只跑一次"门禁。
 *
 * ### 为什么不直接写在 [BattleLoop.runLoop] 的 while 循环体里
 *
 * 与 [FrameProcessor] 抽出来的理由（R31）完全一样：`runLoop` 碰 Android、真实
 * 线程与 `ScreenCapturer`，测不动。写在循环体内的话，"守卫是否真的只跑一次"
 * 和"阵容对不上是否真的走停机、而不是只记一行日志"这两条**接线**本身就没有
 * 测试能覆盖到——删掉 `checked` 判断（每帧都重新核对，换人后会误报）或者把
 * `Mismatch` 悄悄改成只打日志不停机，全量测试都能全绿。本类把这段决策收成
 * 一个只收 [Frame]/[Scene]/[Axis]、不碰真实时钟与线程的小对象，让这两条接线
 * 变成可以离线断言的行为。
 *
 * @param check 拿 [Frame] 与当前 [Axis] 做一次核对，返回 [ResolveResult]。
 *   生产环境传 `lineupCheck::check`；测试传假实现，不必真的构造
 *   `NameMatcher`/`NameTemplateStore`/`DisplayNameIndex`。
 */
internal class LineupGate(private val check: (Frame, Axis) -> ResolveResult) {

    private var checked = false

    sealed interface Outcome {
        /** 核对通过，[axis] 是按名字重写过场上槽位的轴，调用方要重新编译游标。 */
        data class Rewritten(val axis: Axis) : Outcome

        /** 阵容和轴对不上，[report] 是可以直接喂给 `onHalt` 的成文报告。 */
        data class Halted(val report: String) : Outcome

        /** 至少一个槽认不出来，调用方退回按槽位跑，不停机。 */
        data class Unresolved(val unknownSlots: List<Int>) : Outcome

        /** 已经核对过，或这一帧还没到 `SKILL_PHASE`——什么都不做。 */
        data object Skip : Outcome
    }

    fun onFrame(frame: Frame, scene: Scene, axis: Axis): Outcome {
        if (checked || scene != Scene.SKILL_PHASE) return Outcome.Skip
        checked = true
        return when (val r = check(frame, axis)) {
            is ResolveResult.Resolved -> Outcome.Rewritten(r.axis)
            is ResolveResult.Mismatch -> Outcome.Halted(HaltReport.formatLineupMismatch(r.expected, r.actual))
            is ResolveResult.Unresolvable -> Outcome.Unresolved(r.unknownSlots)
        }
    }
}

internal class LineupOutcomeHandler(
    private val running: AtomicBoolean,
    private val onHalt: (report: String, frame: Frame?) -> Unit,
    private val onToast: (String) -> Unit,
    /** 「技能加速」开关，`Rewritten` 重编译时原样交给 `compileAxis`——漏了这一次，核对通过的局整局不加速。 */
    private val speedUp: Boolean = false,
) {

    sealed interface Result {
        /**
         * 继续这一帧的其余处理。[cursor] 非 null 时调用方要把它换成新游标
         * （核对通过、按名字重写过的轴需要重新编译）；为 null 表示游标不变。
         * [logMessage] 非 null 时调用方要打一行 `Log.i`——本类自己不碰 `Log`。
         */
        data class Continue(val axis: Axis, val cursor: Cursor?, val logMessage: String?) : Result

        /**
         * 已经停机：[running] 已置 false、`onHalt` 已经调用过，调用方只需要
         * 打一行 `Log.e([logMessage])` 然后 `return`，不需要（也不应该）再调
         * 一次 `onHalt`。
         */
        data class Halted(val logMessage: String) : Result
    }

    fun handle(outcome: LineupGate.Outcome, axis: Axis, frame: Frame): Result = when (outcome) {
        is LineupGate.Outcome.Rewritten -> Result.Continue(
            axis = outcome.axis,
            // 核对通过时游标必然还在最开始（还没点过一次），重新编译等价于从头开始、
            // 只是换了一份按名字重映射过的轴。加速开关与开局那次编译同一个值。
            cursor = Cursor(compileAxis(outcome.axis, speedUp)),
            logMessage = "阵容核对通过，已按名字重映射",
        )

        is LineupGate.Outcome.Halted -> {
            running.set(false)
            onHalt(outcome.report, frame)
            Result.Halted(outcome.report)
        }

        is LineupGate.Outcome.Unresolved -> {
            onToast("名字认不出，按槽位跑")
            Result.Continue(
                axis = axis,
                cursor = null,
                logMessage = "槽 ${outcome.unknownSlots} 认不出，退回按槽位跑",
            )
        }

        LineupGate.Outcome.Skip -> Result.Continue(axis = axis, cursor = null, logMessage = null)
    }
}

internal fun shouldReportTurnCheck(
    scene: Scene,
    cursorTurnNo: Int,
    lastReportedTurn: Int,
): Boolean = scene == Scene.SKILL_PHASE && cursorTurnNo != lastReportedTurn

/**
 * 这一帧需要时才做的像素判定，全是惰性 lambda。
 *
 * 收成 lambda 而不是先算好的 `Boolean`：每一项都不便宜（NCC 模板匹配、
 * 读五张命令卡 52ms），而绝大多数帧一项都用不上。惰性同时让 [FrameProcessor]
 * 得以完全不碰 `Frame`——它因此不依赖 Android、可以拿假探针离线驱动。
 */
internal class FrameProbes(
    val skillConfirmPresent: () -> Boolean,
    val skillConfirmOkDisabled: () -> Boolean,
    /** 场景之外的像素判据，按 [Probe] 分派到识别层。只在 AWAITING 相位被调，见 [advanceOnProbe]。 */
    val probe: (Probe) -> Boolean,
    val readCards: () -> CardSnapshot,
    /**
     * 在这一帧（已打开、已静止的状态窗）上截第 servant 个从者的参考图并存进主循环，截到返回 true
     * （子项目 E，E spec E2）。只在引擎发出 `Decision.NeedReference` 的那一帧被调。
     *
     * 默认 `{ false }`：没接上真实实现时，带归属规则的轴会在取参考图那一步停机，而不是拿不到
     * 参考图还接着跑、到正式选卡才因「没有做归属识别」停下（那时技能已经放完了）。
     */
    val captureReference: (servant: Int) -> Boolean = { false },
    /** 指定从者的三个技能图标，供加速后战场仍在动时核对。 */
    val skillBar: (Int) -> SkillBarSnapshot? = { null },
)

/** 一帧处理完之后，主循环该做什么。 */
internal sealed interface FrameOutcome {
    /** 继续下一帧，游标换成 [next]（可能已推进，也可能原地不动）。 */
    data class Continue(val next: Cursor) : FrameOutcome

    /**
     * 正常收尾（spec §5.6）：**不报警、不落盘**。目前只有中途 `BATTLE_END`
     * 走这里——"轴跑完"按 R37 是故障，见 `FrameProcessor.axisExhausted`。
     */
    data class Finished(val message: String) : FrameOutcome

    /** 故障停机：报警 + 落盘。 */
    data class Failed(val reason: HaltReason) : FrameOutcome
}

internal class FrameProcessor(
    private val framePeriodMs: Long,
    private val clockMs: () -> Long,
    private val dispatchTap: (TapPoint) -> Unit,
    private val onSkillReturn: (Long, Double) -> Unit = { _, _ -> },
) {

    private val stuckGuard = StuckGuard()

    /** null 表示"一次都还没点过"。用 null 而不是 0 哨兵：假时钟完全可能从 0 开始。 */
    private var lastTapAtMs: Long? = null

    /**
     * 画面**连续**被判为静止的帧数，一动就归零（D1）。
     *
     * 和 [lastTapAtMs] 一样是逐帧累计的状态，所以归 [FrameProcessor] 管而不是
     * 塞进 `Cursor`：它是对**画面**的观察，不是游标自己的状态，
     * 而 `Engine` 是不碰像素的纯函数，只收一个数好的帧数。
     */
    private var stableStreak = 0
    private var skillReturn: SkillReturnCheck? = null

    /**
     * @param frameDiff 这一帧与上一帧的帧间差异读数（`FrameStability.meanAbsDiff`）。
     *   取不到前一帧、或两帧尺寸不同时，调用方喂正无穷表示「当成在动」。
     */
    fun onFrame(rawScene: Scene, frameDiff: Double, cursor: Cursor, probes: FrameProbes): FrameOutcome {
        // 放在最前面、且**无条件**更新：streak 是逐帧累计量，下面任何一条提前
        // return 都不该让它漏数一帧。判据本体在 core-vision，这里只负责数。
        stableStreak = if (FrameStability.isStable(frameDiff)) stableStreak + 1 else 0

        // 队列已空。这里提前挡一道（而不是让 Engine 返回 Done）是因为下面几条停机
        // 路径都要一个非空的 step 填 HaltReason（R30）——不自己编一个假 step 兜底。
        val step = cursor.current ?: return axisExhausted(cursor, rawScene)

        // 技能确认弹窗必须单独判：它文字密集，会骗过 hasBlockingOverlay 被判成
        // SKILL_PHASE，也就是「一切正常，继续点」——正是总 spec §4.3 要防的盲点（spec §7.3）。
        var scene = rawScene
        if (scene == Scene.SKILL_PHASE && probes.skillConfirmPresent()) {
            if (probes.skillConfirmOkDisabled()) {
                return FrameOutcome.Failed(
                    HaltReason(
                        stepIndex = cursor.index,
                        step = step,
                        origin = step.origin,
                        expected = "技能正常释放",
                        actual = "弹出技能确认弹窗且「决定」按钮置灰——点到了冷却中的技能",
                    )
                )
            }
            scene = Scene.UNKNOWN
        }

        val nowMs = clockMs()
        // 在 decide 之前刷新基准：index 一变就重新计时。
        val stuckMs = stuckGuard.elapsedAt(cursor.index, nowMs)
        val elapsedSinceTapMs = lastTapAtMs?.let { nowMs - it } ?: NEVER_TAPPED_ELAPSED_MS

        // 两种证据分别计数，不允许两帧战场静止加一帧按钮匹配就放行。
        val panelStreak = skillReturn?.observe(cursor, scene, elapsedSinceTapMs, frameDiff, probes) ?: 0
        if (panelStreak >= MIN_STABLE_FRAMES && stableStreak < MIN_STABLE_FRAMES) {
            onSkillReturn(elapsedSinceTapMs, frameDiff)
        }
        val confirmed = maxOf(stableStreak, panelStreak)
        return when (val d = Engine.decide(scene, confirmed, cursor, elapsedSinceTapMs, framePeriodMs)) {
            is Decision.Tap -> {
                // 同一帧可能连跨几步，实际派发的步骤是 d.next.current。
                val tapped = d.next.current
                if (tapped is QueueStep.TapSkill) {
                    skillReturn = SkillReturnCheck.prepare(d.next, tapped, probes)
                } else if (tapped !is QueueStep.TapTarget && tapped !is QueueStep.TapSpeedUp) {
                    skillReturn = null
                }
                dispatchTap(d.point)
                // 记在派发**之后**：那一枪要经无障碍服务走一趟系统，从帧首算起会把
                // 静置窗口提前几十毫秒打开，而那正是静置要防的事。
                lastTapAtMs = clockMs()
                FrameOutcome.Continue(d.next)
            }

            is Decision.NeedCards -> FrameOutcome.Continue(d.next.copy(snapshot = probes.readCards()))

            is Decision.NeedReference ->
                if (probes.captureReference(d.servant)) {
                    FrameOutcome.Continue(d.next)
                } else {
                    val at = d.next.index - 1
                    val captureStep = d.next.steps[at]
                    FrameOutcome.Failed(
                        HaltReason(
                            stepIndex = at,
                            step = captureStep,
                            origin = captureStep.origin,
                            expected = "截到 ${d.servant} 号从者的参考图",
                            actual = "状态窗里的宝具卡图取不到（卡图区几乎没有纹理，可能还在加载，或被聊天软件等悬浮窗挡住）",
                        )
                    )
                }

            is Decision.Wait -> {
                val next = advanceOnProbe(d.next, probes.probe)
                // R27：只有"这一帧引擎既没点、也没把游标推动一格"才算卡住。
                // 判在 decide **之后**而不是之前：卡满 8 秒的那一帧如果场景恰好回正、
                // 引擎已经把这一步点出去了，就不该再停机——停机是最后手段，
                // 不能抢在一次成功的点击前面。
                if (next.index == cursor.index && isStuckBeforeTap(next.phase, step, stuckMs)) {
                    FrameOutcome.Failed(stuckReason(cursor.index, step, scene, stuckMs))
                } else {
                    FrameOutcome.Continue(next)
                }
            }

            // spec §5.6：中途 BATTLE_END 是**正常收尾**，不是故障。
            //
            // 拿 scene 反查是精确的，不需要给 HaltReason 加一个标记位：`Engine.decide`
            // 把 BATTLE_END 放在**最前面**判并立即 return，所以「Halt 且 scene 是
            // BATTLE_END」与「这是那条正常收尾的 Halt」互为充要——其余任何一条 Halt
            // 路径（UNKNOWN 超限、期待超时、找不到卡）都不可能带着 BATTLE_END 进来。
            is Decision.Halt ->
                if (scene == Scene.BATTLE_END) FrameOutcome.Finished(d.reason.actual)
                else FrameOutcome.Failed(d.reason)

            // 轴用尽（R37）。和上面 BATTLE_END 那一支**语义相反**，不能共用文案。
            Decision.Done -> axisExhausted(cursor, scene)
        }
    }

    private fun axisExhausted(cursor: Cursor, scene: Scene): FrameOutcome {
        // 空队列只可能来自手工构造的 Cursor：AxisParser 拒绝空轴、compileAxis 每回合
        // 至少产出一条 TurnBoundary，所以任何一条合法的轴都到不了这里。没有"最后一步"
        // 可指，也就谈不上"轴和副本对不上"——如实说"无事可做"，不硬凑一份停机报告。
        val last = cursor.steps.lastOrNull() ?: return FrameOutcome.Finished("轴里一步都没有，无事可做")
        return FrameOutcome.Failed(
            HaltReason(
                stepIndex = cursor.steps.lastIndex,
                step = last,
                origin = last.origin,
                expected = "轴的最后一回合结束时战斗也结束（画面进入 BATTLE_END）",
                actual = "$AXIS_COMPLETE，但战斗还在继续（当前场景 $scene，不是 BATTLE_END）" +
                    "——轴和副本对不上，请检查轴覆盖的回合数",
            )
        )
    }

    private companion object {
        const val AXIS_COMPLETE = "轴已执行完毕"

        /**
         * 首次点击之前喂给 `Engine.settle()` 的"距上次点击多久"。
         *
         * 语义是"静置早就过完了"，取一个远大于期待表里任何超时的值即可
         * （R38 之后表里最大的一格是 `TurnBoundary` 的 120 秒）。用
         * `Long.MAX_VALUE / 2` 而不是 `Long.MAX_VALUE`：留半个量级的余量，
         * 任何一处不小心把它参与加法都不会溢出成负数——负数会让"静置早就过完了"
         * 反转成"刚点完"，是最难查的那种错。
         *
         * **绝不能拿它当"卡了多久"用**——那是 [stuckGuard] 的活，见类注释。
         */
        const val NEVER_TAPPED_ELAPSED_MS = Long.MAX_VALUE / 2
    }
}

internal fun formatCards(s: CardSnapshot): String = buildString {
    append("读卡 命令卡 ")
    append(
        s.commandCards.joinToString(" ") {
            "%d=%s%.2f".format(Locale.ROOT, it.slot, typeChar(it.type), it.confidence) + ownerSuffix(it)
        }
    )
    append(" | 宝具卡 ")
    if (s.nobleCards.isEmpty()) {
        append("无")
    } else {
        append(s.nobleCards.joinToString(" ") { "槽%d=%s%.2f".format(Locale.ROOT, it.owner, typeChar(it.type), it.confidence) })
    }
}

/**
 * 一张命令卡的归属后缀：`@3` 是 3 号位从者的卡、`@-` 不是任何有参考图的从者（[Card.OWNER_OTHER]）、
 * `@?` 认不准（[Card.OWNER_AMBIGUOUS]）；没做归属识别（[Card.OWNER_UNKNOWN]，老轴）什么都不加，
 * 日志与改动前逐字相同。有分数时再跟 `(2:0.93,3:0.21)`——参考图的场上位置 : 相似度，按位置排，
 * 离 `CardOwnerMatcher` 的两道阈值多近一眼看得到。逗号不留空格：整行按空格分卡，一张卡一个词。
 */
private fun ownerSuffix(c: Card): String = buildString {
    when (c.owner) {
        Card.OWNER_UNKNOWN -> Unit
        Card.OWNER_OTHER -> append("@-")
        Card.OWNER_AMBIGUOUS -> append("@?")
        else -> append("@${c.owner}")
    }
    if (c.ownerScores.isNotEmpty()) {
        append(
            c.ownerScores.entries.sortedBy { it.key }
                .joinToString(",", prefix = "(", postfix = ")") { (servant, score) ->
                    "%d:%.2f".format(Locale.ROOT, servant, score)
                }
        )
    }
}

/**
 * 这一帧与上一帧的帧间差异（D1 的判据输入）。
 *
 * 两种「没法比」的情形一律返回**正无穷**，也就是「当成画面在动」：
 *
 * - **第一帧**：没有前一帧。
 * - **尺寸不同**：屏幕旋转会让采集画布换向。直接调 `meanAbsDiff` 会抛
 *   `IllegalArgumentException`，在主循环里就是一次崩溃。
 *
 * 方向是有意选的：判成「在动」只会让引擎多等一帧（看得见、自愈），
 * 而判成「已静」会在画面可能正在演出的时候放行一枪——那正是 D1。
 */
internal fun frameDiffOf(prev: Frame?, cur: Frame): Double =
    if (prev == null || prev.width != cur.width || prev.height != cur.height) {
        Double.POSITIVE_INFINITY
    } else {
        FrameStability.meanAbsDiff(prev, cur)
    }

internal fun stuckReason(index: Int, step: QueueStep, scene: Scene, stuckMs: Long): HaltReason {
    val needed = when (step) {
        is QueueStep.TapSpeedUp -> Engine.SPEED_UP_SCENES.joinToString("、", postfix = " 之一")
        // requiredScene 只回答"这一步在哪个场景下**点**"，TurnBoundary 不点击、返回 null。
        // R38 给它加了 120s 上限之后这条路径**可达**了（在此之前是 Long.MAX_VALUE，
        // 永远走不到），所以报文必须说得出回合边界在等什么，不能打印一个 "null"。
        // 答案同样从期待表取（`EnterScene(SKILL_PHASE)`），不在 app 层抄第二份映射。
        else -> Engine.requiredScene(step)?.toString()
            ?: (expectationOf(step).expect as? Expect.EnterScene)?.scene?.toString()
            ?: "可执行的场景"
    }
    val hint = if (step is QueueStep.TapSpeedUp && scene == Scene.TARGET_SELECT) {
        "——加速那一下只在技能演出中点；一直停在选目标界面，多半是轴里把要选目标的技能写成了无目标"
    } else {
        ""
    }
    return HaltReason(
        stepIndex = index,
        step = step,
        origin = step.origin,
        expected = "场景变成 $needed 才能开始这一步",
        actual = "${stuckMs}ms 内场景一直是 $scene，始终没等到 $needed$hint",
    )
}

/**
 * 补上引擎无法自己判断的那一类期待：[Expect.Probed]。
 *
 * 引擎只认 `Scene`，而御主菜单展开前后都是 `SKILL_PHASE`、换人面板上选卡前后都是
 * `ORDER_CHANGE`——这些期待在 `Engine.settle` 里恒为不满足。判据在识别层、需要 `Frame`，
 * 而引擎按 spec §5.1 是不碰 `Frame` 的纯函数。这个"补丁"是有意的边界划分：
 * 让引擎保持纯函数（离线可测），把需要像素的那一小块留在主循环里。
 * 原先只有御主菜单一条、叫 `advanceOnMasterMenu`；子项目 C 加了两条，按 [Probe] 分派。
 *
 * ### 守卫必须是 `phase != AWAITING 就退出`，不是 `phase == READY 就退出`
 *
 * 三个相位里只有 `AWAITING` 该走这里（R4）：
 * - `READY`：还没点过，此时"探针为真"只可能是上一回合的残留或误判，跟着推进等于跳过这一步不点。
 * - `SETTLING`：**刚点完、还在静置窗口内**。这一帧完全可能是在点击派发之前就已经进了
 *   采集管线（截屏 17~26ms、周期约 100ms，见 `SETTLE_MIN_MS` 的说明），拿它判就是把
 *   点击前的画面当成点击后的结果。
 * - `AWAITING`：静置已过、引擎正在核对期待——这才是该补判据的时机。
 *
 * 早期草案写的 `if (phase == READY) return cursor` 会放 SETTLING 进来，恰好绕过整个静置保护。
 * （`BattleLoopTest.SETTLING 阶段即使看起来已展开也不推进` 钉着这一条。）
 *
 * [probe] 收成 lambda 而不是 `Boolean`：每个探针都是一次 NCC 或一次区域均值，
 * 绝大多数帧根本不该付这个钱。前几道守卫不过就不会调它，这一点本身是可测的。
 */
fun advanceOnProbe(cursor: Cursor, probe: (Probe) -> Boolean): Cursor {
    val step = cursor.current ?: return cursor
    val expect = expectationOf(step).expect as? Expect.Probed ?: return cursor
    if (cursor.phase != Phase.AWAITING) return cursor
    if (!probe(expect.probe)) return cursor
    return cursor.copy(index = cursor.index + 1, phase = Phase.READY)
}

internal fun formatTurnCheck(engineTurn: Int, onScreen: Int?): String {
    val mark = when {
        onScreen == null -> "屏幕=? 未识别"
        onScreen == engineTurn -> "屏幕=$onScreen 一致"
        else -> "屏幕=$onScreen 不一致"
    }
    return "回合 引擎=$engineTurn $mark"
}
