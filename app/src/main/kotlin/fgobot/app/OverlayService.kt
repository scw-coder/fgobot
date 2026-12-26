package fgobot.app

import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import fgobot.script.Axis
import fgobot.script.SessionConfig
import fgobot.script.freeSlotProblems
import fgobot.vision.Apple
import fgobot.vision.Frame
import fgobot.vision.LevelUpScene
import fgobot.vision.NameMatcher
import fgobot.vision.Scene
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 前台服务：持有悬浮窗与截屏。
 *
 * targetSdk 34+ 起，`mediaProjection` 类型的前台服务必须在 `startForeground()`
 * 被调用**之前**，就已经由 Activity 经 `MediaProjectionManager.createScreenCaptureIntent()`
 * 拿到用户的投屏同意，否则 `startForeground()` 会直接抛 `SecurityException` 崩溃
 * （官方文档原文："Call the createScreenCaptureIntent() method before starting
 * the foreground service"）。因此本服务只能通过 [startWithProjection] 启动——
 * 调用方（`MainActivity`）必须已经拿到 `resultCode`/`data`，也就是说同意流程
 * 在 `startForegroundService()` 被调用之前就已经跑完，`onCreate()` 里的
 * `startForeground()` 因而总是发生在同意之后。
 *
 * 另外，Android 14 起还要求在 `createVirtualDisplay()` 之前对 `MediaProjection`
 * 调用 `registerCallback()`，不注册会抛 `IllegalStateException`——这条更隐蔽，
 * 症状是截屏建立失败而不是权限报错，容易被误判成设备兼容性问题。
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var displayManager: DisplayManager
    private var overlay: OverlayView? = null
    private var projection: MediaProjection? = null
    private var capturer: MediaProjectionCapturer? = null
    private var loop: ObserveLoop? = null

    /**
     * 执行循环。与 [loop] **互斥**：两者都在自己的工作线程上调
     * [MediaProjectionCapturer.capture]，而它内部的 `reader` 不是线程安全的。
     * 因此 [startBattle] 先停观察、[stopBattle] 再把观察起回来。
     */
    private var battle: BattleLoop? = null

    /**
     * 连续出击或从者升级的会话。与 [battle]、[loop] 三者互斥，共用同一个截屏器。
     *
     * ### 停会话不在主线程上等（裁定 R44b）
     *
     * 手势结果一律经主线程投递（`InjectService.swipe` 的 KDoc）。会话线程正在拖动时主线程若 `join` 它，
     * 第一笔的结果进不来，主线程干等、注入的手指一直按着（长按 → 从者详情）。所以 [SessionLoop.stop] 只打断、立即返回；
     * 本字段**一直留着直到会话线程自己退出**（`onExit` → [onSessionExit]）——这期间 [running] 仍为真，
     * 「开始跑轴」「切轴」都不理，也就不会在旧会话还在截屏、还在点的时候再起一个。停之后要做的事
     * （恢复观察、停截屏、重建画布）排进 [afterSessionExit]，等退出后在主线程上做。
     */
    private var session: CaptureSession? = null

    /** 会话线程退出后在主线程上要做的事，见 [session]。 */
    private val afterSessionExit = mutableListOf<() -> Unit>()

    /** 停会话（不阻塞主线程）；[then] 等会话线程真的退出后在主线程上跑。没有会话时立刻跑。 */
    private fun stopSessionThen(then: () -> Unit) {
        val s = session ?: return then()
        afterSessionExit += then
        s.stop()
    }

    /** 会话线程已退出（它的 `onExit` 投递到主线程）。不是当前这个会话（已被 [releaseCapture] 丢下）就不管。 */
    private fun onSessionExit(s: CaptureSession) {
        if (session !== s) return
        session = null
        val actions = afterSessionExit.toList()
        afterSessionExit.clear()
        actions.forEach { it() }
        refreshAxisLabel()
    }

    /** 等待首击期间也禁止重复开跑和切轴。 */
    private val running: Boolean get() = manualStart.pending || battle != null || session != null

    private fun axisStore(): AxisStore = axisStoreIn(filesDir)

    private fun lineupCheck(): LineupCheck {
        val servantsTsv = openGameResource(SERVANTS_ASSET).bufferedReader().use { it.readText() }
        val displayNamesTsv = openGameResource(DISPLAY_NAMES_ASSET).bufferedReader().use { it.readText() }
        val store = NameTemplateStore(File(filesDir, NAME_TEMPLATES_DIR))
        val ocr = OcrBootstrap()
        return LineupCheck(
            matcher = NameMatcher(store.load()),
            store = store,
            index = DisplayNameIndex(servantsTsv, displayNamesTsv),
            ocr = { frame ->
                val bmp = android.graphics.Bitmap.createBitmap(
                    frame.pixels, frame.width, frame.height, android.graphics.Bitmap.Config.ARGB_8888,
                )
                ocr.readText(bmp)
            },
            fallbackFactory = {
                try {
                    RapidOcr(this@OverlayService)
                } catch (e: Exception) {
                    Log.w(TAG, "无法初始化阵容补读", e)
                    null
                }
            },
        )
    }

    /** 当前采集画布的宽高，用来判断 [displayListener] 收到的变化是否真的需要重建。 */
    private var captureWidth = 0
    private var captureHeight = 0

    /** 这一轮（上次重建画布以来）已经为残帧重排过一次。再出残帧就只报警，不再自己折腾。 */
    private var relayoutTried = false

    /** [ObserveLoop] 的回调发生在它自己的工作线程上，更新悬浮窗必须切回主线程。 */
    private val mainHandler = Handler(Looper.getMainLooper())
    private var startDialog: AlertDialog? = null
    private var axisPicker: AxisPickerDialog? = null
    private val manualStart = ManualRunStart(
        postDelayed = { task, delay -> mainHandler.postDelayed(task, delay) },
        remove = { mainHandler.removeCallbacks(it) },
        start = { config ->
            if (shouldUseSession(config.targetRuns)) startSession(config) else startBattle()
        },
    )

    private fun cancelManualStart() {
        axisPicker?.dismiss()
        axisPicker = null
        // dismiss 回调可能已在主线程队列里，先让旧对话框失效。
        val dialog = startDialog
        startDialog = null
        dialog?.dismiss()
        if (manualStart.pending) {
            manualStart.cancel()
            refreshAxisLabel()
        }
    }

    private var capturedContentVisible = true
    private val projectionCallback = object : MediaProjection.Callback() {
        // 单应用投屏切到后台后，截屏里可能还留有游戏画面，但手势会落到别的应用上。
        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            capturedContentVisible = isVisible
            if (!isVisible && session is LevelUpLoop) {
                stopSessionThen {}
                overlay?.setResult("游戏已不可见，已停止升级")
                overlay?.setAlert(true)
            }
        }

        override fun onStop() {
            cancelManualStart()
            // 用户从系统通知/最近任务里主动撤销了投屏授权。projection 本身已经失效，
            // 必须立刻停止 loop/capturer，否则后续对它们的调用会抛异常。
            // battle 也必须停：它比 loop 更危险——采不到帧的执行循环会一直空转，
            // 而它是**会点屏幕**的那一个。
            battle?.stop()
            battle = null
            loop?.stop()
            loop = null
            // 会话线程可能还在截屏：采集器等它退出后再停（会话的 stop 不 join，见 session 的注释）。
            val cap = capturer
            stopSessionThen {
                cap?.stop()
                if (capturer === cap) {
                    capturer = null
                    captureWidth = 0
                    captureHeight = 0
                }
            }
            overlay?.setStatus("投屏授权已被撤销")
            overlay?.setAlert(true)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            val cap = capturer ?: return
            val (width, height) = currentCaptureSize()
            if (!captureSizeChanged(captureWidth, captureHeight, width, height)) return

            Log.i(TAG, "检测到屏幕尺寸变化 ${captureWidth}x$captureHeight -> ${width}x$height，重建采集画布")
            loop?.stop()
            // 跑轴途中屏幕尺寸变了就停机，**不自动续跑**：归一化坐标在新画布上
            // 对应的物理位置已经变了，而引擎的游标还停在旧画面的逻辑进度上，
            // 续跑等于闭着眼点。总 spec §7「宁可停下来，也不能盲点」。
            val battleWasRunning = running
            cancelManualStart()
            battle?.stop()
            battle = null
            // 会话线程可能还在截屏：重建要等它退出（会话的 stop 不 join，见 session 的注释）。
            stopSessionThen { rebuildCapture(cap, width, height, battleWasRunning) }
        }
    }

    /** [displayListener] 的重建那一半。调用时不能有别的线程在调 `cap.capture()`。 */
    private fun rebuildCapture(cap: MediaProjectionCapturer, width: Int, height: Int, battleWasRunning: Boolean) {
        if (capturer !== cap) return
        loop?.stop()
        if (cap.restart(width, height)) {
            captureWidth = width
            captureHeight = height
            relayoutTried = false
            overlay?.setStatus(
                if (battleWasRunning) "屏幕尺寸变为 ${width}x$height，已停止执行"
                else "截屏中 ${width}x$height"
            )
            overlay?.setAlert(battleWasRunning)
            loop?.start()
        } else {
            Log.e(TAG, "重建采集画布失败：${width}x$height")
            overlay?.setStatus("屏幕旋转后重建采集失败")
            overlay?.setAlert(true)
        }
    }

    private fun onHollowFrame(cap: MediaProjectionCapturer) {
        if (capturer !== cap) return
        val battleWasRunning = running
        cancelManualStart()
        loop?.stop()
        battle?.stop()
        battle = null
        stopSessionThen {
            if (capturer !== cap) return@stopSessionThen
            loop?.stop()
            if (relayoutTried) {
                overlay?.setResult("截屏画面异常（横竖切换后的残帧），请把手机横竖切换一次")
                overlay?.setAlert(true)
                refreshAxisLabel()
                return@stopSessionThen
            }
            relayoutTried = true
            Log.w(TAG, "截到残帧，重排采集画布")
            val ok = cap.relayout()
            Log.i(TAG, "残帧重排${if (ok) "完成" else "失败"}")
            overlay?.setStatus(
                when {
                    !ok -> "截屏画面异常，重排失败，请把手机横竖切换一次"
                    battleWasRunning -> "截屏画面异常，已停止执行并重排画布"
                    else -> "截屏画面异常，已重排画布"
                }
            )
            overlay?.setAlert(!ok || battleWasRunning)
            loop?.start()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        startForeground(NOTIF_ID, buildNotification())
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
        displayManager.registerDisplayListener(displayListener, mainHandler)
        val params = overlayLayoutParams()
        overlay = OverlayView(this, windowManager, params).also {
            // 先弹开跑设置框（局数 / 果实 / 补体力上限）；局数 = 1 走原来的 startBattle()。
            it.onStartBattle = { showStartDialog() }
            it.onStartLevelUp = ::startLevelUp
            // 显式 lambda 而不是 ::stopBattle：后者会把带默认值的 resumeObserve
            // 这个参数一起暴露出去，而按钮永远只该走"恢复观察"那一条路径。
            it.onStopBattle = { stopBattle() }
            it.onOpenApp = {
                cancelManualStart()
                // FLAG_ACTIVITY_NEW_TASK 是从 Service 起 Activity 的硬性要求：
                // Service 没有自己的 task 栈，不加这个 flag 会直接抛 AndroidRuntimeException。
                startActivity(
                    Intent(this, AxisListActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            it.onSwitchAxis = { showAxisPicker() }
            windowManager.addView(it, params)
            it.setStatus("已启动，等待截屏授权")
        }
        try {
            axisStore().seedIfEmpty(assets.open(AXIS_ASSET).bufferedReader().use { it.readText() })
        } catch (e: Exception) {
            Log.e(TAG, "种子轴写入失败", e)
        }
        // 种子之后才刷：面板上的轴名要反映种完之后的轴库，否则首次启动会显示「轴库为空」。
        refreshAxisLabel()
    }

    /** 打开只读列表，点中一条后才切换。等待手动开跑和跑轴期间都不能切轴。 */
    private fun showAxisPicker() {
        if (axisPicker != null || startDialog != null) return
        if (running) {
            toast("正在跑轴，先停止再切轴")
            return
        }
        val store = axisStore()
        val choices = try {
            store.choices()
        } catch (e: java.io.IOException) {
            Log.e(TAG, "读取切轴列表失败", e)
            toast("读取轴库失败")
            return
        }
        if (choices.entries.size < 2) {
            toast(if (choices.entries.isEmpty()) "没有可用的预设轴" else "目前只有一条可用的预设轴")
            return
        }
        val picker = AxisPickerDialog(this, choices) { entry ->
            if (!running && axisPicker != null) {
                try {
                    if (!store.selectChoice(entry)) toast("轴库已更新，请重新选择")
                } catch (e: java.io.IOException) {
                    Log.e(TAG, "切换预设轴失败", e)
                    toast("切换预设轴失败")
                }
                refreshAxisLabel()
            }
        }
        axisPicker = picker
        picker.setOnDismissListener { if (axisPicker === picker) axisPicker = null }
        picker.show()
    }

    private fun toast(msg: String) =
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()

    private fun refreshAxisLabel() {
        val store = axisStore()
        val name = try {
            store.choices().current?.name
        } catch (e: Exception) {
            Log.e(TAG, "读当前轴名失败", e)
            null
        } ?: "（轴库为空）"
        overlay?.setAxis(name, canSwitch = !running, leveling = session is LevelUpLoop)
    }

    @Suppress("DEPRECATION")
    private fun currentCaptureSize(): Pair<Int, Int> {
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        display.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val data = intent?.getParcelableExtraCompat(EXTRA_RESULT_DATA)
        if (resultCode != Int.MIN_VALUE && data != null && capturer == null) {
            startCapture(resultCode, data)
        }
        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        // 按屏幕当前实际朝向决定采集尺寸，不用固定值——竖屏/横屏、不同机型分辨率都不同，
        // 且不做降采样（详见 MediaProjectionCapturer 的说明）。用 currentCaptureSize()
        // 而不是 Activity 启动时的朝向：这里读到的是当下真实的屏幕状态，后续朝向再变化
        // 由 displayListener 负责重建，不依赖这一次读到的值一直有效。
        val (width, height) = currentCaptureSize()
        val density = resources.displayMetrics.densityDpi
        try {
            val proj = manager.getMediaProjection(resultCode, data)
            if (proj == null) {
                Log.e(TAG, "getMediaProjection 返回 null，投屏授权无效")
                overlay?.setStatus("投屏授权无效")
                overlay?.setAlert(true)
                return
            }
            // 必须在 createVirtualDisplay 之前注册，Android 14+ 不注册会抛 IllegalStateException。
            capturedContentVisible = true
            proj.registerCallback(projectionCallback, null)
            projection = proj

            val cap = MediaProjectionCapturer(proj, width, height, density)
            cap.onHollow = { mainHandler.post { onHollowFrame(cap) } }
            if (cap.start()) {
                capturer = cap
                captureWidth = width
                captureHeight = height
                Log.i(TAG, "采集画布=${width}x$height")
                overlay?.setStatus("截屏中 ${width}x$height")
                overlay?.setAlert(false)
                loop = ObserveLoop(
                    capturer = cap,
                    onState = { state, ms ->
                        mainHandler.post {
                            if (running || capturer !== cap) return@post
                            overlay?.setStatus(formatState(state, ms), state.scene.overlayTitle())
                            // 只在场景恢复可识别时才清除告警红——如果这一帧仍是
                            // UNKNOWN，说明可能正处于「连续 30 帧」的累计过程中或
                            // 刚报过错，不应该把 ObserveLoop 刚设置的告警立刻抹掉。
                            if (state.scene != Scene.UNKNOWN) overlay?.setAlert(false)
                        }
                    },
                    onError = { msg ->
                        mainHandler.post {
                            if (running || capturer !== cap) return@post
                            overlay?.setStatus(msg)
                            overlay?.setAlert(true)
                        }
                    },
                    onLevelUp = { scene ->
                        mainHandler.post {
                            if (running || capturer !== cap) return@post
                            val title = when (scene) {
                                LevelUpScene.EMPTY -> "从者强化 · 待选材"
                                LevelUpScene.ASCENDABLE -> "可灵基再临"
                                LevelUpScene.OVERFLOW -> "经验溢出"
                                LevelUpScene.ASCENSION_BLOCKED -> "再临材料不足"
                                LevelUpScene.DUPLICATE -> "确认重复从者"
                                LevelUpScene.NO_MATERIALS -> "无匹配的经验卡"
                                else -> scene.label
                            }
                            overlay?.setStatus("从者强化 · ${scene.label}", title)
                            overlay?.setAlert(false)
                        }
                    },
                    // Plan 2 Task 0 的分段计时。555 帧基线已经采完并写进 spec §2.2，
                    // 这个开关的活干完了，按 spec §11 任务 9 登记的遗留改回 false——
                    // 常开会往 logcat 里每秒灌十几行，把跑轴时真正要看的
                    // fgobot.Battle 日志淹掉。
                    timing = false,
                ).also { it.start() }
            } else {
                // start() 失败时其内部已经关掉了它自己新建的 ImageReader；这里再调一次
                // stop() 是防御性收尾（万一将来 start() 的实现变了），并顺带清掉已经
                // 建立好的 projection——截屏建不起来，留着一个孤立的 MediaProjection
                // 没有意义。
                cap.stop()
                releaseCapture()
                Log.e(TAG, "MediaProjectionCapturer.start() 返回 false，截屏启动失败")
                overlay?.setStatus("截屏启动失败")
                overlay?.setAlert(true)
            }
        } catch (e: Exception) {
            Log.e(TAG, "截屏初始化失败", e)
            releaseCapture()
            overlay?.setStatus("截屏初始化异常：${e.message}")
            overlay?.setAlert(true)
        }
    }

    /** 从者升级和跑轴都要先确认截屏及输入可用。 */
    private fun inputPrereqs(): Pair<MediaProjectionCapturer, InjectService>? {
        val cap = capturer
        if (cap == null) {
            overlay?.setStatus("截屏尚未就绪，无法开始")
            overlay?.setAlert(true)
            return null
        }
        // 残帧上开跑第 1 步必然等不到场景、8 s 后停机；不如现在就说清楚
        if (cap.hollow) {
            overlay?.setStatus("截屏画面异常（横竖切换后的残帧），请把手机横竖切换一次再开跑")
            overlay?.setAlert(true)
            return null
        }
        // 用 InjectService.instance 而不是 isInjectServiceEnabled()：这里要的是
        // "服务真的连上了、拿得到那个能派发手势的实例"，而不是"设置里勾上了"。
        // 勾上但进程还没起来时 instance 仍是 null，此时开跑第一枪就会 tapChecked 抛异常。
        val injector = InjectService.instance
        if (injector == null) {
            overlay?.setStatus("无障碍服务未连接——请到系统设置里开启后重试")
            overlay?.setAlert(true)
            toast("无障碍服务未连接，请到系统设置里开启后重试")
            return null
        }
        return cap to injector
    }

    private fun runPrereqs(): Triple<MediaProjectionCapturer, InjectService, Axis>? {
        refreshAxisLabel()
        val (cap, injector) = inputPrereqs() ?: return null
        val store = axisStore()
        val currentId = store.currentId()
        if (currentId == null) {
            overlay?.setStatus("轴库是空的——请到 App 里新建一条轴")
            overlay?.setAlert(true)
            return null
        }
        val axis = try {
            store.load(currentId)
        } catch (e: Exception) {
            // AxisFormatException 的报文本身就带「回合 N 动作 M」定位，直接透出去。
            Log.e(TAG, "轴加载失败：$currentId", e)
            overlay?.setStatus("轴加载失败：${e.message}")
            overlay?.setAlert(true)
            return null
        }
        // 给名字留空（不参与）的位置写了动作：一枪都不点。编辑器保存时提示过，导入的轴只有这里拦
        freeSlotProblems(axis).firstOrNull()?.let {
            overlay?.setStatus("轴不能跑：$it")
            overlay?.setAlert(true)
            return null
        }
        return Triple(cap, injector, axis)
    }

    private fun startLevelUp(autoAscend: Boolean) {
        if (running || startDialog != null || axisPicker != null) return
        if (!capturedContentVisible) {
            toast("请回到游戏的从者强化页再开始升级")
            return
        }
        val (cap, injector) = inputPrereqs() ?: return
        loop?.stop()
        overlay?.setAlert(false)
        overlay?.setStatus("正在检查从者强化页")
        lateinit var created: LevelUpLoop
        fun show(message: String, finished: Boolean = false, alert: Boolean = false) {
            mainHandler.post {
                if (session !== created || afterSessionExit.isNotEmpty()) return@post
                if (finished || alert) overlay?.setResult(message) else overlay?.setStatus(message)
                overlay?.setAlert(alert)
                if (finished) overlay?.setExpanded(true)
            }
        }
        created = LevelUpLoop(
            capturer = cap,
            injector = injector,
            autoAscend = autoAscend,
            onStatus = { show(it) },
            onFinished = { show(it, finished = true) },
            onHalt = { report, frame ->
                show(report, alert = true)
                dumpHalt(report, frame)
            },
            onExit = { mainHandler.post { onSessionExit(created) } },
        )
        session = created
        refreshAxisLabel()
        overlay?.setExpanded(false)
        created.start()
    }

    /**
     * 悬浮窗「开始跑轴」先弹的设置框（spec §六）：局数 1..99（含首局）、果实 不吃 / 黄金 / 白银 / 青铜 / 赤铜、
     * 补体力次数上限 0..99，默认上次的值（[AppSettings]）。点「开跑」记下这次的值；
     * **局数 = 1 走原来的 [startBattle]**（[shouldUseSession]），否则 [startSession]。
     *
     * 从 Service 弹对话框：窗口类型要设成 `TYPE_APPLICATION_OVERLAY`（与悬浮窗同一个权限），否则没有窗口 token 会崩。
     * 选值用 `NumberPicker` 而不是输入框——不用弹键盘，游戏画面不被顶走；控件在代码里建，与 [OverlayView] 同一做法。
     */
    private fun showStartDialog() {
        if (running || startDialog != null || axisPicker != null) return
        val ctx = ContextThemeWrapper(this, android.R.style.Theme_Material_Light_Dialog_Alert)
        val runs = picker(ctx, 1, 99, AppSettings.sessionRuns(this))
        val apples = listOf<Apple?>(null) + Apple.entries
        val apple = picker(ctx, 0, apples.lastIndex, apples.indexOf(AppSettings.sessionApple(this))).apply {
            displayedValues = apples.map { a -> a?.let { appleName(it).removeSuffix("果实") } ?: "不吃" }.toTypedArray()
        }
        val limit = picker(ctx, 0, 99, AppSettings.sessionRefillLimit(this))
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            listOf("局数" to runs, "果实" to apple, "补体力上限" to limit).forEach { (label, p) ->
                addView(
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        addView(ctx.caption(label, 14, Ink.secondary, true).apply { gravity = Gravity.CENTER })
                        addView(p)
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
        }
        var confirmed: SessionConfig? = null
        startDialog = AlertDialog.Builder(ctx)
            .setCustomTitle(ctx.caption("开始跑轴", 19, Ink.navy, true).apply {
                setPadding(px(22), px(14), px(22), px(10))
            })
            .setView(row)
            .setNegativeButton("取消", null)
            .setPositiveButton("开跑") { _, _ ->
                val config = SessionConfig(runs.value, apples[apple.value], limit.value)
                AppSettings.setSessionRuns(this, config.targetRuns)
                AppSettings.setSessionApple(this, config.apple)
                AppSettings.setSessionRefillLimit(this, config.refillLimit)
                confirmed = config
            }
            .setOnDismissListener { dialog ->
                if (startDialog !== dialog) return@setOnDismissListener
                startDialog = null
                manualStart.onDismiss(confirmed)
                if (manualStart.pending) refreshAxisLabel()
            }
            .create()
            .apply { window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) }
        startDialog?.apply {
            window?.setBackgroundDrawable(ctx.surface(Color.WHITE, 20))
            show()
            getButton(AlertDialog.BUTTON_POSITIVE).styleAction(Ink.blue, Color.WHITE, 15)
            getButton(AlertDialog.BUTTON_NEGATIVE).styleAction(Color.WHITE, Ink.secondary, 15)
            val positive = getButton(AlertDialog.BUTTON_POSITIVE)
            (positive.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                it.marginStart = px(8)
                positive.layoutParams = it
            }
            for (which in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE)) {
                getButton(which).setPadding(px(22), 0, px(22), 0)
            }
        }
    }

    private fun picker(ctx: Context, min: Int, max: Int, value: Int) = NumberPicker(ctx).apply {
        minValue = min
        maxValue = max
        this.value = value.coerceIn(min, max)
        wrapSelectorWheel = false
        // 不让里面的输入框拿焦点：点一下就弹键盘会把游戏画面顶走
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    }

    /**
     * 连续出击（局数 > 1）。前置条件同 [startBattle]；轴里标了助战就先 [resolveSupportTarget]，
     * 拒绝就 Toast 原因、不开跑（spec 决定 11「开跑前校验」）。
     * 收尾、停机时面板与落盘的处理同单局（理由见 [startBattle] 里各回调的注释）；不同的是谁来清 [session]——
     * 会话线程退出后自己报（`onExit`），主线程不等它（见 [session] 的注释）。
     */
    private fun startSession(config: SessionConfig) {
        if (running) return
        val (cap, injector, axis) = runPrereqs() ?: return
        val servantsTsv = openGameResource(SERVANTS_ASSET).bufferedReader().use { it.readText() }
        val displayNamesTsv = openGameResource(DISPLAY_NAMES_ASSET).bufferedReader().use { it.readText() }
        val servants = parseServantIndex(servantsTsv)
        val target = when (val t = axis.supportRef?.let { resolveSupportTarget(it, servants) }) {
            null -> null
            is SupportTarget.Ok -> t
            is SupportTarget.Refused -> {
                toast(t.message)
                return
            }
        }

        loop?.stop()
        overlay?.setAlert(false)
        overlay?.setStatus("开始连续出击：${axis.name} × ${config.targetRuns} 局")
        val onToast: (String) -> Unit = { text -> mainHandler.post { toast(text) } }
        val onStatus: (String) -> Unit = { text -> mainHandler.post { overlay?.setStatus(text) } }
        // onExit 要认出是哪个会话退出的，构造时还拿不到自己，借一个格子。
        var created: SessionLoop? = null
        created = SessionLoop(
            capturer = cap,
            injector = injector,
            axis = axis,
            config = config,
            target = target,
            // 在会话线程上建（要读 10 MB 模型），会话结束由它关掉（裁定 R33）。
            ocrFactory = { RapidOcr(this@OverlayService) },
            index = DisplayNameIndex(servantsTsv, displayNamesTsv),
            servants = servants,
            lineupCheck = lineupCheck(),
            battles = BattleLoopRunner(cap, injector, onToast, onStatus, speedUp = AppSettings.skillSpeedUp(this)),
            onStatus = onStatus,
            // 收尾 / 停机只管面板与落盘；会话线程随后自己退出，onExit 才把 session 清掉。
            // 不恢复观察（同单局的 resumeObserve = false）：结果文案要留在面板上。
            onFinished = { message ->
                mainHandler.post {
                    overlay?.setResult(message)
                    overlay?.setAlert(false)
                    overlay?.setExpanded(true)
                }
            },
            onHalt = { report, frame ->
                mainHandler.post {
                    overlay?.setResult(report.lineSequence().first())
                    overlay?.setAlert(true)
                }
                dumpHalt(report, frame)
            },
            onExit = { mainHandler.post { created?.let(::onSessionExit) } },
        )
        session = created
        created.start()
        refreshAxisLabel()
        overlay?.setExpanded(false)
    }

    /** 单局跑轴（局数 = 1），与没有会话时逐字相同。前置条件见 [runPrereqs]。 */
    private fun startBattle() {
        if (running) return
        val (cap, injector, axis) = runPrereqs() ?: return

        loop?.stop()
        overlay?.setAlert(false)
        overlay?.setStatus("开始跑轴：${axis.name}")
        battle = BattleLoop(
            capturer = cap,
            injector = injector,
            axis = axis,
            lineupCheck = lineupCheck(),
            // 一次性提示（裁定 B12）：状态行每 100ms 被整体覆写，写进去等于没写；
            // Toast 必须在有 Looper 的线程上调用，切回主线程再 toast()。
            onToast = { text -> mainHandler.post { toast(text) } },
            onStatus = { text -> mainHandler.post { overlay?.setStatus(text) } },
            onFinished = { message ->
                mainHandler.post {
                    overlay?.setResult(message)
                    overlay?.setAlert(false)
                    // 正常收尾也要展开：跑完了这件事收在圆点里看不见。
                    // 停机那条路径不用在这里写——setAlert(true) 自己会展开。
                    overlay?.setExpanded(true)
                    stopBattle(resumeObserve = false)
                }
            },
            onHalt = { report, frame ->
                // 先把报告推上面板，再落盘：dump 要写一整帧 PNG（几百毫秒），
                // 挡在前面会让面板迟迟不变红。
                mainHandler.post {
                    overlay?.setResult(report.lineSequence().first())
                    overlay?.setAlert(true)
                }
                dumpHalt(report, frame)
                mainHandler.post { stopBattle(resumeObserve = false) }
            },
            // 子项目 E「技能加速」开关（E spec E5），开跑时读一次：队列是这时一次编好的，
            // 跑到一半改设置不影响这一局。
            speedUp = AppSettings.skillSpeedUp(this),
        ).also { it.start() }
        // 跑轴期间禁用切轴，并把名字刷成实际取走的那条轴。
        refreshAxisLabel()
        overlay?.setExpanded(false)
    }

    private fun stopBattle(resumeObserve: Boolean = true) {
        cancelManualStart()
        if (session != null) {
            // 会话：只打断、不在主线程上等（见 session 的注释）；退出后再恢复观察、放开「切轴」。
            overlay?.setStatus("正在停止…")
            stopSessionThen { if (resumeObserve) loop?.start() }
            return
        }
        battle?.stop()
        battle = null
        if (resumeObserve) loop?.start()
        // battle 已置 null，这一刷把「切轴」按钮放回可用。
        refreshAxisLabel()
    }

    /**
     * 停机现场落盘（总 spec §7）。
     *
     * 写 `getExternalFilesDir(null)/debug/` 而不是 `/sdcard/fgobot/debug/`：API 30 起
     * 分区存储生效，`WRITE_EXTERNAL_STORAGE` 已经拿不到公共目录的写权限，而应用
     * 专属外部目录**不需要任何权限**，且照样能用
     * `adb pull /sdcard/Android/data/fgobot.app/files/debug/` 整个拉下来。
     *
     * 报告与整帧 PNG 两个都要：报告说"实际是 CARD_SELECT"，而只有那一帧的像素能
     * 回答"到底是识别错了还是游戏真在选卡"——本项目排查判据问题全靠这个。
     *
     * 整段包 try/catch 兜住：停机报告已经通过 [onHalt] 显示在悬浮窗上了，落盘
     * 失败（没空间、目录建不出来）不该再抛异常盖掉真正的故障。
     */
    private fun dumpHalt(report: String, frame: Frame?) {
        try {
            val dir = File(getExternalFilesDir(null), "debug")
            if (!dir.exists() && !dir.mkdirs()) {
                Log.e(TAG, "停机现场目录建不出来：$dir")
                return
            }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            // 报告文件末尾附最近的注入记录（GestureLog 的类注释：脱机时 logcat 不留，分不清点击发没发出去）。
            // 只进文件、不进悬浮窗——悬浮窗上的停机文字不变。
            File(dir, "halt-$stamp.txt").writeText(report + "\n\n" + GestureLog.shared.format() + "\n")
            // frame 为 null 只可能是"一帧都还没采到就崩了"。报告本身照写不误——
            // 那种情况下报告里的异常栈才是全部线索，没有帧可配。
            if (frame != null) {
                // Frame.pixels 就是 ARGB_8888 打包整数、行主序，与 createBitmap 的入参
                // 约定完全一致，不需要任何转换。
                val bitmap = Bitmap.createBitmap(
                    frame.pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888
                )
                File(dir, "halt-$stamp.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                bitmap.recycle()
            }
            Log.i(TAG, "停机现场已保存到 $dir/halt-$stamp.txt（帧=${frame != null}）")
        } catch (e: Exception) {
            Log.e(TAG, "停机现场保存失败", e)
        }
    }

    /** [battle]/[loop]/[capturer]/[projection] 的对称释放逻辑，[onDestroy] 与失败路径共用，避免顾此失彼。 */
    private fun releaseCapture() {
        cancelManualStart()
        battle?.stop()
        battle = null
        // 服务要销毁 / 截屏没建起来：没法等会话线程退出再释放了。它被打断后再截屏、再点都会落在
        // 「已停止」的路径上（不报停机，R46）；它的 onExit 投递过来时 session 已不是它，不理。
        session?.stop()
        session = null
        afterSessionExit.clear()
        loop?.stop()
        loop = null
        capturer?.stop()
        capturer = null
        captureWidth = 0
        captureHeight = 0
        projection?.let {
            it.unregisterCallback(projectionCallback)
            it.stop()
        }
        projection = null
    }

    override fun onDestroy() {
        // 身份比对再清空，理由同 InjectService.onDestroy：避免"新实例已起、
        // 旧实例才走完销毁"时把新的也一起清掉。
        if (instance === this) instance = null
        displayManager.unregisterDisplayListener(displayListener)
        releaseCapture()
        overlay?.let { windowManager.removeView(it) }
        overlay = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        // minSdk 30 == Build.VERSION_CODES.R，通知渠道在本模块支持的所有系统版本上都存在，
        // 无需再判断 SDK_INT。
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel),
            NotificationManager.IMPORTANCE_LOW,
        )
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(channel)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_channel))
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
    }

    companion object {
        private const val TAG = "OverlayService"
        private const val CHANNEL_ID = "fgobot_observe"
        private const val NOTIF_ID = 1

        /**
         * 打包的参考轴，**只用作首次启动时的种子**（见 `onCreate`）。
         * 跑轴读的是 `AxisStore` 里的当前轴，不是这个文件。
         */
        private const val AXIS_ASSET = "axes/reference.json"

        /** 从者名录与显示名补充表，见 `DisplayNameIndex`。 */
        private const val SERVANTS_ASSET = "servants.tsv"
        private const val DISPLAY_NAMES_ASSET = "display-names.tsv"

        /** 名字模板库目录，`filesDir` 下、App 私有，见 `NameTemplateStore`。 */
        private const val NAME_TEMPLATES_DIR = "name-templates"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        /**
         * 唯一的生产入口。要求调用方（`MainActivity`）已经通过
         * `MediaProjectionManager.createScreenCaptureIntent()` 拿到用户同意——
         * 这个前提必须在调用本方法（进而触发 `startForegroundService()`）之前成立，
         * 否则服务 `onCreate()` 里的 `startForeground()` 会崩溃。
         */
        fun startWithProjection(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, OverlayService::class.java)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayService::class.java))
        }

        /**
         * 当前实例，没运行时为 null。
         *
         * 用静态引用而不是 `startService(ACTION_...)` 让 Activity 通知服务：本服务是
         * `foregroundServiceType="mediaProjection"` 的，没运行时一个 `startService`
         * 会把它拉起来，而 `onCreate` 里的 `startForeground()` 在没有投屏同意的情况下
         * **必崩**（见类注释）。静态引用天然只在服务活着时非空，没有这个陷阱。
         * 同进程、只在主线程读写，与 `InjectService.instance` 是同一套做法。
         */
        @Volatile
        var instance: OverlayService? = null
            private set

        fun notifyAxisLibraryChanged() {
            instance?.let { it.mainHandler.post { it.refreshAxisLabel() } }
        }
    }
}

/** API 33 起 `getParcelableExtra(String)` 被弃用，改用带 Class 的重载；minSdk 30 仍需兼容旧签名。 */
private fun Intent.getParcelableExtraCompat(key: String): Intent? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(key, Intent::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(key)
    }
