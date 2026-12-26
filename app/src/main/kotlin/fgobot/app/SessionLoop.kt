package fgobot.app

import android.util.Log
import fgobot.input.InputInjector
import fgobot.input.tapChecked
import fgobot.script.Axis
import fgobot.script.SessionAction
import fgobot.script.SessionConfig
import fgobot.script.SessionPolicy
import fgobot.script.SessionState
import fgobot.vision.Apple
import fgobot.vision.ClassIconReader
import fgobot.vision.DefaultVision
import fgobot.vision.Frame
import fgobot.vision.FrameStability
import fgobot.vision.MenuButton
import fgobot.vision.MenuDetector
import fgobot.vision.MenuScene
import fgobot.vision.MenuTaps
import fgobot.vision.RarityReader
import fgobot.vision.Rois
import fgobot.vision.Scene
import fgobot.vision.SupportEntry
import fgobot.vision.SupportEssenceReader
import fgobot.vision.SupportLevelReader
import fgobot.vision.SupportList
import fgobot.vision.Vision
import fgobot.vision.ocr.RecResult
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * 悬浮窗开跑：局数 > 1 才建会话。**局数 = 1 走原来的 `startBattle()`**，与没有会话这回事时逐字相同（brief）。
 */
fun shouldUseSession(runs: Int): Boolean = runs > 1

/** 独占截屏的后台会话。stop 仅请求退出，释放截屏须等待 onExit 回调。 */
interface CaptureSession {
    fun stop()
}

/**
 * 助战列表及首发名字补读的文字识别（生产是 [RapidOcr]）。各自在使用结束时关闭。
 * 名字框只用 [RecResult.text]；等级两行要比 [RecResult.score]（`SupportLevelReader.pickLevel`，裁定 R62）。
 */
interface NameOcr : AutoCloseable {
    /**
     * 识别一条单行裁图（名字框、等级行、宝具行）；`null` = 超时或出错（会话停机「名字识别超时」，不当成没找到）。
     * 被打断抛 [InterruptedException]。
     */
    @Throws(InterruptedException::class)
    fun read(crop: Frame): RecResult?
}

/** 一局战斗怎么收场。 */
sealed interface BattleOutcome {
    /** 正常收尾（中途 BATTLE_END）：会话接着走结算段。 */
    data class Finished(val message: String) : BattleOutcome

    /** 战斗内停机：报文原样交给会话加「第 N 局：」。 */
    data class Halted(val report: String, val frame: Frame?) : BattleOutcome
}

/**
 * 跑一局战斗，**阻塞**到它收尾或停机。生产实现 [BattleLoopRunner] 建一个 [BattleLoop] 并等它的回调；
 * 测试换成假的，记下每局拿到的轴与阵容核对。
 */
fun interface BattleRunner {
    @Throws(InterruptedException::class)
    fun run(axis: Axis, lineupCheck: LineupCheck?, onAxisResolved: (Axis) -> Unit): BattleOutcome
}

/** 会话的时钟与睡眠。测试换成假的：睡 = 时钟往前走，超时不花真实时间。 */
interface SessionClock {
    fun nowMs(): Long

    @Throws(InterruptedException::class)
    fun sleep(ms: Long)

    companion object {
        val SYSTEM: SessionClock = object : SessionClock {
            override fun nowMs() = System.nanoTime() / 1_000_000
            override fun sleep(ms: Long) = Thread.sleep(ms)
        }
    }
}

/**
 * [BattleRunner] 的生产实现：一局一个 [BattleLoop]，在它自己的 `fgobot-battle` 线程上跑，本线程等它的
 * `onFinished` / `onHalt`。两边不会同时调 [ScreenCapturer.capture]（`MediaProjectionCapturer` 不是线程安全的）：
 * 战斗在跑时会话线程只在 [ArrayBlockingQueue.take] 上等。会话被打断时先把这一局停掉再往外抛。
 */
class BattleLoopRunner(
    private val capturer: ScreenCapturer,
    private val injector: InputInjector,
    private val onToast: (String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val speedUp: Boolean,
) : BattleRunner {
    override fun run(axis: Axis, lineupCheck: LineupCheck?, onAxisResolved: (Axis) -> Unit): BattleOutcome {
        val outcome = ArrayBlockingQueue<BattleOutcome>(1)
        val loop = BattleLoop(
            capturer = capturer,
            injector = injector,
            axis = axis,
            lineupCheck = lineupCheck,
            onToast = onToast,
            onStatus = onStatus,
            onFinished = { outcome.offer(BattleOutcome.Finished(it)) },
            onHalt = { report, frame -> outcome.offer(BattleOutcome.Halted(report, frame)) },
            speedUp = speedUp,
            onAxisResolved = onAxisResolved,
        )
        loop.start()
        try {
            return outcome.take()
        } finally {
            loop.stop()
        }
    }
}

/**
 * 连续出击的会话（子项目 A，spec §四、§五）：打一局 → 点过结算段 → 连续出击 →（AP 不够）吃果实 → 找助战 → 下一局，
 * 直到 [SessionConfig.targetRuns] 局，停在连续出击弹窗上不点。
 *
 * - **战斗内**交给 [battles]（生产是 [BattleLoopRunner]）：首局带 [lineupCheck] 核对阵容、记下核对通过后重写的轴；
 *   之后各局 `lineupCheck = null`、用那份轴（spec §五末尾：阵容预检只在首局跑，C8 不变）。
 * - **战斗外**每 [FRAME_INTERVAL_MS] 取一帧，只在帧间稳定（`FrameStability.isStable`）的帧上判场景（`MenuDetector`）、
 *   问 [SessionPolicy]、注入，再按 [SessionPolicy.expectAfter] 等下一个场景。超时怎么办见 [await]（裁定 R34）。
 * - 找助战：[SupportScan] 出主意、本类执行（拖完等稳定再读，按滚动条和画面变化判断边界）。
 *
 * 停机报文前缀「第 N 局：」（[HaltReport.withRun]）。打断（[stop]）= 停：`InterruptedException` 一路抛到会话线程的
 * 最外层（`body`），安静退出，不报停机。
 *
 * 全部回调都在会话线程上调，不做线程切换（与 [BattleLoop] 同一约定）；要碰 UI 由调用方自己切回主线程。
 * 只认参考分辨率（2376x1080）的帧，别的尺寸停机——助战列表、果实行的像素框都只量过这一种。
 *
 * @param ocrFactory 用到名字识别时才在会话线程上建（RapidOCR 建会话要读 10 MB 模型，不能在主线程），会话结束关掉。
 * @param target 轴里标的助战解析出的目标；`null` = 没标，点当前屏第一条非客将。
 */
class SessionLoop(
    private val capturer: ScreenCapturer,
    private val injector: InputInjector,
    private val axis: Axis,
    private val config: SessionConfig,
    private val target: SupportTarget.Ok?,
    private val ocrFactory: () -> NameOcr,
    private val index: DisplayNameIndex,
    servants: List<ServantEntry>,
    private val lineupCheck: LineupCheck,
    private val battles: BattleRunner,
    private val onStatus: (String) -> Unit,
    private val onFinished: (String) -> Unit,
    private val onHalt: (report: String, frame: Frame?) -> Unit,
    private val vision: Vision = DefaultVision(),
    private val clock: SessionClock = SessionClock.SYSTEM,
    /**
     * 会话线程**真的退出**时调一次（正常收尾、停机、被停都调），在会话线程上、一切收尾之后：
     * 内层这一局的 [BattleLoop] 已经停下并 join 过（[BattleLoopRunner] 的 `finally`，在会话线程上）、OCR 已关。
     * 调用方（`OverlayService`）只在收到它之后才把 `session` 清空、恢复观察循环——[stop] 不等（裁定 R44b）。
     */
    private val onExit: () -> Unit = {},
) : CaptureSession {
    private val byId = servants.associateBy { it.id }
    private val menu = MenuDetector()
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null

    // 以下只在会话线程上读写。
    private var state = SessionState()

    /** 首局阵容核对通过后重写的轴；之后各局用它。由战斗线程回调写入、会话线程在那一局结束后读。 */
    @Volatile private var battleAxis = axis
    private var prev: Frame? = null
    private var lastFrame: Frame? = null

    /** 稳定帧上 UNKNOWN 从什么时候起一直没断（裁定 R29）；见到认得出的场景就清掉。 */
    private var unknownSince: Long? = null

    /** 本局助战列表上的查找进度（含刷新次数）；进战斗时清掉。 */
    private var scan: SupportScan? = null

    /** 点「列表更新」前那一帧；刷新完回到列表时拿来比「列表变没变」（裁定 R32）。 */
    private var refreshBefore: Frame? = null
    private var ocr: NameOcr? = null

    /** 战斗外的停机：抛到会话线程的最外层（`body`）统一加局数、回调。 */
    private class SessionHalt(message: String) : Exception(message)

    fun start() {
        if (!running.compareAndSet(false, true)) return
        worker = thread(name = "fgobot-session") { body() }
    }

    /**
     * 停：置停止标志并打断会话线程（OCR、滑动、等战斗都会抛 `InterruptedException`），**立即返回，不 join**。
     * 之后不会再调 [onHalt] / [onFinished]（裁定 R46）；会话线程收完尾调 [onExit]。
     *
     * 为什么不 join（裁定 R44b）：`stop` 是在主线程上被调的（悬浮窗按钮），而手势结果一律经主线程投递
     * （`InjectService.swipe` 的 KDoc）。会话线程若正卡在拖动第一笔（手指按着）里，按 R12 要等第一笔的结果再补派松手——
     * 主线程在这里 join 着，结果进不来：主线程干等满上限、注入的手指一直按在条目上（长按 → 从者详情）。
     */
    override fun stop() {
        running.set(false)
        worker?.interrupt()
        worker = null
    }

    /** 在调用线程上把整个会话跑完。生产走 [start]；测试直接调。 */
    internal fun runBlocking() {
        running.set(true)
        body()
    }

    private fun body() {
        try {
            session()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            Log.i(TAG, "会话被打断，退出")
        } catch (h: SessionHalt) {
            if (stopped()) return
            val report = HaltReport.withRun(h.message ?: "", currentRun())
            Log.e(TAG, report)
            onHalt(report, lastFrame)
        } catch (e: Throwable) {
            if (stopped()) {
                Log.w(TAG, "会话已停止，忽略停止之后的异常", e)
                return
            }
            // 与 BattleLoop 同理：工作线程上的未捕获异常会杀掉进程，悬浮窗与停机报告一起没了。
            val report = HaltReport.withRun(HaltReport.formatCrash(e, axis.name, null, null), currentRun())
            Log.e(TAG, report, e)
            onHalt(report, lastFrame)
        } finally {
            running.set(false)
            try {
                ocr?.let { o ->
                    ocr = null
                    try {
                        o.close()
                    } catch (e: Exception) {
                        Log.w(TAG, "OCR 关闭失败", e)
                    }
                }
            } finally {
                // 关 OCR 抛出 Error 也要报退出：OverlayService 只在这之后才清 session、恢复观察（裁定 R44b）。
                onExit()
            }
        }
    }

    /** [stop] 已经调过（`finally` 之前 [running] 只会被 [stop] 置 false）。 */
    private fun stopped(): Boolean = !running.get()

    private fun session() {
        status("第 1 局：战斗中")
        var outcome = battles.run(axis, lineupCheck) { battleAxis = it }
        while (true) {
            if (stopped()) return
            if (outcome is BattleOutcome.Halted) {
                val report = HaltReport.withRun(outcome.report, state.runsDone)
                Log.e(TAG, report)
                onHalt(report, outcome.frame)
                return
            }
            prev = null
            unknownSince = null
            if (!menuSegment()) return
            state = state.copy(runsDone = state.runsDone + 1, inResult = true, blankTaps = 0)
            scan = null
            refreshBefore = null
            status("第 ${state.runsDone} 局：战斗中")
            outcome = battles.run(battleAxis, null) {}
        }
    }

    /** 停机报文里的局数：结算段是刚打完的那一局；点了「连续出击」之后算下一局。 */
    private fun currentRun(): Int = if (state.inResult) state.runsDone else state.runsDone + 1

    /** 战斗外一段：从结算首页到进下一局（返回 true）或达到局数正常收尾（返回 false）。停机抛 [SessionHalt]。 */
    private fun menuSegment(): Boolean {
        var (frame, scene) = nextStable()
        /** 为等 UNKNOWN 持续满 2 s 而按住不决定，从什么时候起（`null` = 没在等）。 */
        var holdingSince: Long? = null
        while (true) {
            // 裁定 R29：结算段里 UNKNOWN 要在稳定帧上连续满 2 s 才问策略（才会轻点）——页间过场 1–2 s 都是 UNKNOWN。
            if (scene == MenuScene.UNKNOWN && state.inResult && clock.nowMs() - (unknownSince ?: clock.nowMs()) < UNKNOWN_SETTLE_MS) {
                val since = holdingSince ?: clock.nowMs().also { holdingSince = it }
                // R47 让「连续」一断就重新计；一个时动时静、从来不连续静满 2 s 的未知画面不能让这里永远等下去。
                if (clock.nowMs() - since >= SessionPolicy.UNKNOWN_HALT_MS) {
                    throw SessionHalt("结算阶段未知画面 ${SessionPolicy.UNKNOWN_HALT_MS / 1000} s 没有静下来")
                }
                nextStable().let { frame = it.first; scene = it.second }
                continue
            }
            holdingSince = null
            val (action, next) = SessionPolicy.decide(scene, state, config)
            state = next
            when (action) {
                is SessionAction.Finish -> {
                    Log.i(TAG, action.message)
                    onFinished(action.message)
                    return false
                }
                is SessionAction.Halt -> throw SessionHalt(action.message)
                SessionAction.FindSupport -> {
                    val nextPage = findSupport(frame) ?: return true
                    frame = nextPage.first
                    scene = nextPage.second
                }
                else -> {
                    perform(action, frame)
                    await(action, scene).let { frame = it.first; scene = it.second }
                }
            }
        }
    }

    /**
     * 动作之后等 [SessionPolicy.expectAfter] 的场景，返回下一个该交给策略的（稳定）帧与场景。
     *
     * 期待在超时前满足就返回那一帧。超时（裁定 R34），看当前稳定帧的场景：
     * - UNKNOWN、上一步是 Wait → 停机「战斗外未知画面」（20 s 规则）；
     * - 打开羁绊礼装后仍是 UNKNOWN → 停机，避免在没有认出关闭按钮时反复点详情页空白；
     * - UNKNOWN、别的动作 → 交回去再问策略：结算段里是下一次轻点（或「已轻点 3 次」停机），不然轻点额度会塌成 1 次；
     *   结算段外是 Wait，再等满 20 s；
     * - Wait（结算段之外，裁定 R53）→ 停机：UNKNOWN 上是「战斗外未知画面」（20 s 规则），认得出的页面上照实报；
     * - 还是动作时那个场景 → 当成点击丢了，**重发一次**；再超时停机「点『按钮』后 X s 仍是 场景」；
     * - 别的认得出的场景 → 停机，两个都点名「点『按钮』后出现 场景（期待 集合）」。
     *
     * 结算页（RESULT / BOND_LEVEL_UP / EXP_GAIN）上的空白轻点不走「重发一次」，见 [awaitPageTurn]（裁定 R51）。
     */
    private fun await(action: SessionAction, acted: MenuScene): Pair<Frame, MenuScene> {
        if (action == SessionAction.TapBlank && acted in RESULT_PAGES) return awaitPageTurn(acted)
        val expect = SessionPolicy.expectAfter(action, acted)
        var deadline = clock.nowMs() + expect.timeoutMs
        var resent = false
        while (true) {
            val (frame, scene) = nextStable()
            if (scene in expect.scenes) return frame to scene
            if (clock.nowMs() < deadline) continue
            val label = actionLabel(action)
            val secs = expect.timeoutMs / 1000
            when {
                action == SessionAction.Wait ->
                    throw SessionHalt(if (scene == MenuScene.UNKNOWN) "战斗外未知画面" else "结算段之外停在 $scene $secs s 没有变化")
                acted == MenuScene.BOND_CE_REWARD && scene == MenuScene.UNKNOWN ->
                    throw SessionHalt("点『$label』后 $secs s 未识别到礼装详情和左上角关闭按钮")
                scene == MenuScene.UNKNOWN -> return frame to scene
                scene == acted && !resent -> {
                    Log.i(TAG, "点『$label』后 $secs s 仍是 $scene，重发一次")
                    perform(action, frame)
                    resent = true
                    deadline = clock.nowMs() + expect.timeoutMs
                }
                scene == acted -> throw SessionHalt("点『$label』后 $secs s 仍是 $scene（已重点一次）")
                else -> throw SessionHalt("点『$label』后出现 $scene（期待 ${expect.scenes.joinToString("、")}）")
            }
        }
    }

    /**
     * 裁定 R51：结算页（[page] 属于 [RESULT_PAGES]）上点了一下空白之后等翻页。帧间稳定不等于动画放完——数字滚动、
     * 经验条涨满时稳定判据照样成立，第一下常常只是跳过动画，升级还要再点掉一层。所以：
     * - 换成别的认得出的场景 → 返回它；
     * - 稳定帧上还是这一页，第一下后等 [PAGE_FAST_TAP_MS] 补点，牵绊升级弹窗沿用该间隔，普通页后续按 [PAGE_TAP_INTERVAL_MS] 重试；
     *   点满之后再过一个相应的间隔仍是这一页 → 停机「点了 5 次空白仍是 场景」；
     * - 过场（UNKNOWN）上不点；离上一下满 [SessionPolicy.expectAfter] 的 8 s 仍是 UNKNOWN → 交回去再问策略（同 [await]）。
     *
     * 这几下是认得出的页面上的翻页，**不花** UNKNOWN 的 3 次轻点额度（[SessionState.blankTaps]，决定 9 的额度是给没见过的画面的）。
     */
    private fun awaitPageTurn(page: MenuScene): Pair<Frame, MenuScene> {
        val expect = SessionPolicy.expectAfter(SessionAction.TapBlank, page)
        var taps = 1
        var lastTap = clock.nowMs()
        while (true) {
            val (frame, scene) = nextStable()
            if (scene in expect.scenes) return frame to scene
            val since = clock.nowMs() - lastTap
            if (scene == page) {
                // 多名从者连续升级时，两层弹窗可能都识别为同一场景。仍限制总点击数。
                val interval = if (taps == 1 || page == MenuScene.BOND_LEVEL_UP) {
                    PAGE_FAST_TAP_MS
                } else PAGE_TAP_INTERVAL_MS
                if (since < interval) continue
                if (taps >= PAGE_TAP_LIMIT) throw SessionHalt("点了 $PAGE_TAP_LIMIT 次空白仍是 $page")
                Log.i(TAG, "点空白后 ${since} ms 仍是 $page，再点一下（第 ${taps + 1} 下）")
                perform(SessionAction.TapBlank, frame)
                taps++
                lastTap = clock.nowMs()
            } else if (since >= expect.timeoutMs) {
                return frame to scene
            }
        }
    }

    /** 执行策略给的一个动作（[frame] 是做决定的那一帧）。 */
    private fun perform(action: SessionAction, frame: Frame) {
        status(
            if (action == SessionAction.Wait) "第 ${currentRun()} 局：未知画面，等它变化"
            else "第 ${currentRun()} 局：点『${actionLabel(action)}』",
        )
        when (action) {
            is SessionAction.Tap -> {
                // 裁定 R1：策略只给普通「决定」，黄金那一版的按钮高 30 px，按做决定的那一帧换点位。
                val button = if (action.button == MenuButton.APPLE_CONFIRM_OK && menu.isGoldConfirm(frame)) {
                    MenuButton.APPLE_CONFIRM_OK_GOLD
                } else {
                    action.button
                }
                tap(MenuTaps.point(button))
            }
            SessionAction.TapBlank -> tap(MenuTaps.RESULT_BLANK)
            is SessionAction.EatApple -> eatApple(frame, action.apple)
            SessionAction.Wait -> Unit
            SessionAction.FindSupport, is SessionAction.Finish, is SessionAction.Halt ->
                error("$action 不在这里执行")
        }
    }

    /**
     * 裁定 R27：在补 AP 列表上找 [apple] 那一行点它。没露出就拖**一次**（`MenuTaps.AP_DRAG`，只当拖动用，
     * 终点 y 320 在没拖过的列表上正压着圣晶石那一行，绝不单独点）、等稳定、确认还在补 AP 界面、再找一次；还没有就停机。
     * 点位只来自 `appleRow`——圣晶石那一行没有模板，永远给不出它的点位。
     */
    private fun eatApple(frame: Frame, apple: Apple) {
        MenuTaps.appleRow(frame, apple)?.let { return tap(it) }
        val d = MenuTaps.AP_DRAG
        swipe(d)
        val (after, scene) = nextStable()
        if (scene != MenuScene.AP_RECOVER) throw SessionHalt("拖动补体力列表后画面不是 AP_RECOVER（是 $scene）")
        MenuTaps.appleRow(after, apple)?.let { return tap(it) }
        throw SessionHalt("补体力列表里找不到${appleName(apple)}（持有 0 或没露出）")
    }

    /** 等待时已在稳定帧上定位了条目，交给识别时复用，避免每屏跑两次模板匹配。 */
    private data class SupportPage(val frame: Frame, val scene: MenuScene, val entries: List<SupportEntry>)

    /** 找到助战并进入战斗返回 null；遇到其他页面则交回菜单流程，不再用旧列表继续扫描。 */
    private fun findSupport(first: Frame): Pair<Frame, MenuScene>? {
        val s = scan ?: SupportScan(target, byId, target?.display ?: ANY_SUPPORT).also { scan = it }
        val beforeRefresh = refreshBefore
        refreshBefore = null
        var page = awaitSupportEntries(
            first to MenuScene.SUPPORT_LIST,
            if (beforeRefresh == null) "进入助战页" else "刷新后",
            beforeRefresh,
        )
        var unchanged = false
        while (true) {
            val frame = page.frame
            if (page.scene != MenuScene.SUPPORT_LIST) return frame to page.scene
            val screen = ScreenReading(readScreen(page, s), unchanged, SupportList.scrollPosition(frame))
            when (val a = s.next(screen)) {
                is ScanAction.Tap -> {
                    status("第 ${currentRun()} 局：选助战")
                    tap(a.nx to a.ny)
                    awaitBattle()
                    return null
                }
                ScanAction.DragUp, ScanAction.DragDown -> {
                    swipe(if (a == ScanAction.DragDown) SupportList.DRAG_DOWN else SupportList.DRAG_UP)
                    page = awaitSupportEntries(null, "滑动后")
                    // 空白加载帧不参与「拖到头」比较，只比较前后已加载的列表。
                    unchanged = page.scene == MenuScene.SUPPORT_LIST && SupportList.listUnchanged(frame, page.frame)
                }
                ScanAction.Refresh -> {
                    refreshBefore = frame
                    perform(REFRESH_TAP, frame)
                    return await(REFRESH_TAP, MenuScene.SUPPORT_LIST)
                }
                is ScanAction.Halt -> throw SessionHalt(a.message)
            }
        }
    }

    /**
     * 进入、刷新、滑动后统一等待条目，包含不稳定帧和 UNKNOWN 过场，总计最多 20 s。
     * 一有稳定条目立即返回；其他已识别页面立即交回菜单，绝不在旧帧上继续找人。
     * 刷新还须见过列表内容变化，避免把尚未更新的旧条目当刷新成功。
     */
    private fun awaitSupportEntries(
        first: Pair<Frame, MenuScene>?,
        stage: String,
        beforeRefresh: Frame? = null,
    ): SupportPage {
        val began = clock.nowMs()
        var page = first
        var refreshChanged = beforeRefresh == null
        var announced = false
        while (true) {
            page?.let { (frame, scene) ->
                if (scene == MenuScene.SUPPORT_LIST) {
                    if (beforeRefresh != null && !SupportList.listUnchanged(beforeRefresh, frame)) refreshChanged = true
                    if (refreshChanged) {
                        val entries = SupportList.entries(frame)
                        if (entries.isNotEmpty()) return SupportPage(frame, scene, entries)
                    }
                } else if (scene != MenuScene.UNKNOWN) {
                    return SupportPage(frame, scene, emptyList())
                }
            }
            val elapsed = clock.nowMs() - began
            if (elapsed >= SUPPORT_ENTRIES_WAIT_MS) {
                val latest = lastFrame
                val scene = latest?.let(menu::detect) ?: MenuScene.UNKNOWN
                val count = if (scene == MenuScene.SUPPORT_LIST) latest?.let { SupportList.entries(it).size } ?: 0 else 0
                val reason = if (!refreshChanged && count > 0) "列表更新没有生效（可能在冷却）" else "助战条目等待超时"
                throw SessionHalt(
                    "$reason：$stage，已等待 ${elapsed} ms，场景 $scene，识别条目 $count" +
                        if (count == 0) "；可能仍在加载或条目识别失败，请结合停机截图判断" else "",
                )
            }
            if (!announced) {
                status("第 ${currentRun()} 局：$stage，等待助战条目（最多 ${SUPPORT_ENTRIES_WAIT_MS / 1000} 秒）")
                announced = true
            }
            // 不调用带独立 20 s 超时的 nextStable，避免等待窗口叠加到 40 s。
            val waitMs = if (page == null) FRAME_INTERVAL_MS.coerceAtMost(SUPPORT_ENTRIES_WAIT_MS - elapsed)
                else SamplingCadence.loading(elapsed, SUPPORT_ENTRIES_WAIT_MS - elapsed)
            page = pollStable(waitMs)
        }
    }

    /**
     * 一屏助战列表的读数（Step 4）：条目 → 名字裁图 → OCR → 名录候选 + 职介图标 + 星级 + 客将。
     * 客将不读（一律不算命中）；没标助战时也不读（只看客将与否）。OCR 给不出结果就停机，不当成「没找到」（裁定 R33）。
     *
     * 目标设了下限（spec 决定 12）时，按上面几项已经命中的条目再读等级（[SupportLevelReader.levelRows] 两行都识别）/
     * 宝具（[SupportLevelReader.npRow]），只读设了下限的那一项；行不在视口里 = 未知、不识别。识别返回 null 同样停机。
     */
    private fun readScreen(page: SupportPage, scan: SupportScan): List<ScreenEntry> = buildList {
        for (entry in page.entries) {
            val result = readEntry(page.frame, entry)
            add(result)
            // 与决策共用完整命中规则。未命中时仍保留整屏供停机报告使用。
            if (scan.isTarget(result.reading)) break
        }
    }

    private fun readEntry(frame: Frame, e: SupportEntry): ScreenEntry {
        val tap = SupportList.tapPoint(e)
        return if (target == null || e.npc) {
            ScreenEntry(EntryReading(emptySet(), null, null, e.npc), tap)
        } else {
            val text = recognize(SupportList.nameCrop(frame, e)).text
            var reading = EntryReading(
                index.candidatesOf(text),
                ClassIconReader.read(frame, e),
                RarityReader.read(frame, e),
                npc = false,
                grand = e.grand,
            )
            if (target.essences.isNotEmpty() && isNamedHit(reading, target, byId)) {
                val actual = SupportEssenceReader.read(frame, e)
                val matched = target.essences.filter { (slot, templates) ->
                    templates.any { SupportEssenceReader.matches(it, actual[slot]) }
                }.keys
                reading = reading.copy(matchedEssences = matched)
            }
            if (readsLevel(reading, target, byId)) {
                reading = reading.copy(level = SupportLevelReader.pickLevel(SupportLevelReader.levelRows(frame, e).map(::recognize)))
            }
            if (readsNp(reading, target, byId)) {
                reading = reading.copy(np = SupportLevelReader.npRow(frame, e)?.let { SupportLevelReader.parseNp(recognize(it).text) })
            }
            Log.i(
                TAG,
                "助战 labelY=${e.labelY} 冠位=${e.grand} 戴冠战排版=${e.grandLayout} 名字=$text 候选=${reading.candidates} 职介=${reading.cls} 星级=${reading.rarity} " +
                    "礼装命中=${reading.matchedEssences} 等级=${reading.level} 宝具=${reading.np}",
            )
            ScreenEntry(reading, tap, text)
        }
    }

    /** 识别一条裁图；给不出结果（超时 / 出错）就停机「名字识别超时」（裁定 R33）——等级、宝具行也一样。 */
    private fun recognize(crop: Frame): RecResult = ocr().read(crop) ?: throw SessionHalt("名字识别超时")

    private fun ocr(): NameOcr = ocr ?: ocrFactory().also { ocr = it }

    /**
     * 裁定 R31：点中助战之后等战斗内的场景判定（与 [BattleLoop] 同一个 [Vision]）报 SKILL_PHASE，
     * 上限 [SessionPolicy.expectAfter]（FindSupport）的 30 s。不重点——列表可能已经动了，再点可能点到别人。
     */
    private fun awaitBattle() {
        val timeout = SessionPolicy.expectAfter(SessionAction.FindSupport, MenuScene.SUPPORT_LIST).timeoutMs
        val began = clock.nowMs()
        val deadline = began + timeout
        while (true) {
            tick(SamplingCadence.loading(clock.nowMs() - began, deadline - clock.nowMs()))
            capturer.capture()?.let { f ->
                lastFrame = f
                if (vision.detectScene(f) == Scene.SKILL_PHASE) return
            }
            if (clock.nowMs() >= deadline) throw SessionHalt("选完助战 ${timeout / 1000} s 仍未进入战斗")
        }
    }

    /**
     * 取帧直到拿到一张与上一帧比已稳定（`FrameStability.isStable`）的帧，判战斗外场景。
     * 只在稳定帧上判场景、做决定（裁定 R29）；顺手维护 [unknownSince]。
     * 一直取不到稳定帧满 [SessionPolicy.UNKNOWN_HALT_MS] 停机（同「战斗外未知 20 s」）。
     */
    private fun nextStable(): Pair<Frame, MenuScene> {
        val began = clock.nowMs()
        while (true) {
            pollStable()?.let { return it }
            if (clock.nowMs() - began >= SessionPolicy.UNKNOWN_HALT_MS) {
                throw SessionHalt("战斗外画面 ${SessionPolicy.UNKNOWN_HALT_MS / 1000} s 没有静下来（或取不到帧）")
            }
        }
    }

    /** 只取一帧，未稳定或未取到返回 null；由调用方掌握整个等待窗口。 */
    private fun pollStable(waitMs: Long = FRAME_INTERVAL_MS): Pair<Frame, MenuScene>? {
        // 慢轮询后先丢掉旧的比较帧，下一张仍隔 100 ms 获取，用原来的口径确认稳定。
        if (waitMs > FRAME_INTERVAL_MS) prev = null
        tick(waitMs)
        val frame = capturer.capture() ?: return null
        lastFrame = frame
        if (frame.width != Rois.REFERENCE_WIDTH || frame.height != Rois.REFERENCE_HEIGHT) {
            throw SessionHalt("画面尺寸不是 2376×1080（实际 ${frame.width}×${frame.height}）")
        }
        val diff = frameDiffOf(prev, frame)
        prev = frame
        if (!FrameStability.isStable(diff)) {
            unknownSince = null
            return null
        }
        val scene = menu.detect(frame)
        if (scene != MenuScene.UNKNOWN) unknownSince = null else if (unknownSince == null) unknownSince = clock.nowMs()
        return frame to scene
    }

    /** 每取一帧前睡一个帧周期；停了就抛 `InterruptedException`（与打断同一条退出路径）。 */
    private fun tick(waitMs: Long = FRAME_INTERVAL_MS) {
        if (!running.get()) throw InterruptedException("会话已停止")
        clock.sleep(waitMs)
    }

    private fun tap(p: Pair<Float, Float>) = injector.tapChecked(p.first, p.second)

    /** 慢拖、停住、再松手（spec 决定 5）。没完成就停机；拖完下一帧不跟拖之前的比（要连着两帧都静下来）。 */
    private fun swipe(s: List<Float>) {
        if (!injector.swipe(s[0], s[1], s[2], s[3], DRAG_MOVE_MS, DRAG_HOLD_MS)) throw SessionHalt("滑动没完成")
        prev = null
    }

    private fun status(text: String) {
        Log.i(TAG, text)
        onStatus(text)
    }

    private companion object {
        const val TAG = "fgobot.Session"

        /** 牵绊、经验页第一下常只跳过动画。普通页只提前第二下，牵绊升级弹窗连续出现时沿用此间隔。 */
        const val PAGE_FAST_TAP_MS = 600L

        /** 普通页卡住等情况，保留较长的重试和末次等待间隔。 */
        const val PAGE_TAP_INTERVAL_MS = 2_500L

        /** 裁定 R51：一页至多点几下空白（含第一下）。 */
        const val PAGE_TAP_LIMIT = 5

        /** 裁定 R51：点空白翻页的结算页。 */
        val RESULT_PAGES = setOf(MenuScene.RESULT, MenuScene.BOND_LEVEL_UP, MenuScene.EXP_GAIN)

        /** 进入、刷新、滑动后等待可识别条目的统一上限（含过场和不稳定帧）。 */
        const val SUPPORT_ENTRIES_WAIT_MS = 20_000L

        /** 与 [BattleLoop] 同一个帧周期（约 10 fps）。 */
        const val FRAME_INTERVAL_MS = 100L

        const val UNKNOWN_SETTLE_MS = 2_000L

        const val DRAG_MOVE_MS = 800L
        const val DRAG_HOLD_MS = 400L

        /** 没标助战时停机报文里的「目标」。 */
        const val ANY_SUPPORT = "非客将的助战"

        val REFRESH_TAP = SessionAction.Tap(MenuButton.REFRESH)
    }
}

/** 停机报文、悬浮窗里的果实名。 */
fun appleName(apple: Apple): String = when (apple) {
    Apple.GOLD -> "黄金果实"
    Apple.SILVER -> "白银果实"
    Apple.BRONZE -> "青铜果实"
    Apple.COPPER -> "赤铜果实"
}

/** 停机报文「点『…』后」里的按钮名（游戏里的字）。 */
internal fun actionLabel(action: SessionAction): String = when (action) {
    is SessionAction.Tap -> when (action.button) {
        MenuButton.DROPS_NEXT, MenuButton.EVENT_REWARD_NEXT -> "下一步"
        MenuButton.BOND_CE_NEXT -> "打开羁绊礼装详情"
        MenuButton.BOND_CE_CLOSE -> "关闭礼装详情"
        MenuButton.FRIEND_DECLINE -> "结束"
        MenuButton.CONTINUE_SORTIE -> "连续出击"
        MenuButton.APPLE_CONFIRM_OK, MenuButton.APPLE_CONFIRM_OK_GOLD -> "决定"
        MenuButton.REFRESH -> "列表更新"
        MenuButton.REFRESH_YES -> "是"
    }
    SessionAction.TapBlank -> "空白处"
    is SessionAction.EatApple -> appleName(action.apple)
    SessionAction.Wait -> "（等待）"
    SessionAction.FindSupport -> "助战"
    is SessionAction.Finish, is SessionAction.Halt -> action.toString()
}
