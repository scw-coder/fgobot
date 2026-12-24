package fgobot.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
class OverlayView(
    context: Context,
    private val windowManager: WindowManager,
    private val layoutParams: WindowManager.LayoutParams,
) : LinearLayout(context) {

    /** 由 `OverlayService` 接线。为 null 时按钮点了没反应（服务还没准备好）。 */
    var onStartBattle: (() -> Unit)? = null
    var onStopBattle: (() -> Unit)? = null
    var onOpenApp: (() -> Unit)? = null
    var onSwitchAxis: (() -> Unit)? = null

    private val statusText = TextView(context).apply {
        setTextColor(Ink.navy)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        maxWidth = dp(296)
        text = "待机"
    }

    private fun panelButton(text: String, onClick: () -> Unit) = Button(context).apply {
        this.text = text
        styleAction(Ink.sky, Ink.blue, 11, 44, 10)
        maxLines = 1
        setOnClickListener { onClick() }
    }

    private val startButton = panelButton(context.getString(R.string.start_battle)) {
        onStartBattle?.invoke()
    }

    private val stopButton = panelButton(context.getString(R.string.stop_battle)) {
        onStopBattle?.invoke()
    }

    /**
     * 当前轴名。**单独一个 TextView，不拼进 [statusText]**——理由和 [buildText] 一样：
     * 状态那一行每帧都被 [setStatus] 整体覆写，拼进去会被冲掉。
     */
    private val axisText = TextView(context).apply {
        setTextColor(Ink.blue)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        maxWidth = dp(296)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        text = "当前轴：（未知）"
    }

    private val switchAxisButton = panelButton(context.getString(R.string.switch_axis)) {
        onSwitchAxis?.invoke()
    }

    private val openAppButton = panelButton(context.getString(R.string.open_app)) {
        onOpenApp?.invoke()
    }

    private val buildText = TextView(context).apply {
        setTextColor(Ink.secondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f)
        text = "构建 ${BuildConfig.BUILD_ID} ${BuildConfig.BUILD_TIME}"
    }

    private val collapseButton = panelButton(context.getString(R.string.collapse)) {
        setExpanded(false)
    }

    private val dotText = TextView(context).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setSingleLine()
        text = "待机"
    }

    private var dotScroll = 0

    /**
     * 每 [SCROLL_PERIOD_MS] 毫秒把轴名往左挪 [SCROLL_STEP_PX] 像素。
     * 只在收起态跑——展开时圆是 GONE 的，再滚就是白烧电。
     */
    private val scrollTick = object : Runnable {
        override fun run() {
            val textWidth = dotText.paint.measureText(dotText.text.toString()).toInt()
            val viewWidth = dotText.width - dotText.paddingLeft - dotText.paddingRight
            dotScroll = nextMarqueeScroll(dotScroll, textWidth, viewWidth, SCROLL_STEP_PX)
            dotText.scrollTo(dotScroll, 0)
            postDelayed(this, SCROLL_PERIOD_MS)
        }
    }

    /** 收起态：一个圆。出错时染红，与展开态共用同一组配色。 */
    private val dot = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        val size = dp(DOT_DP)
        layoutParams = LayoutParams(size, size)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(BG_NORMAL)
        }
        val pad = dp(4)
        setPadding(pad, pad, pad, pad)
        addView(dotText)
    }

    // 收纳时实际缩小窗口，透明区域也不会挡住游戏触摸。
    private var dock: DockSide? = null
    private val handle = context.icon(Glyph.NEXT, Color.WHITE, 19).apply {
        layoutParams = LayoutParams(dp(26), dp(58))
        contentDescription = "展开观察器，向内拖动恢复悬浮球"
    }

    private fun updateColors() {
        val accent = if (alerted) Ink.red else Ink.blue
        panel.background = context.surface(if (alerted) Ink.blush else 0xfaf8fbff.toInt(), 16,
            if (alerted) Ink.red else Ink.border)
        statusText.setTextColor(if (alerted) Ink.red else Ink.navy)
        val oval = dot.background as GradientDrawable
        oval.setColor(accent)
        oval.setStroke(dp(2), if (alerted) Color.WHITE else Ink.gold)
        handle.background = context.surface(accent, 0).apply {
            val r = dp(14).toFloat()
            cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
        }
    }

    /** 展开态：拖动文字区可移动面板，警报与正常状态保留相同布局。 */
    private val panel = LinearLayout(context).apply {
        orientation = VERTICAL
        isBaselineAligned = false
        val pad = dp(8)
        setPadding(pad, pad, pad, pad)
        addView(statusText)
        addView(axisText)
        addView(buildText)
        // 按钮并排，省高度：面板压在游戏画面上，越矮越不挡事。
        addView(
            LinearLayout(context).apply {
                orientation = HORIZONTAL
                setPadding(0, dp(5), 0, 0)
                startButton.styleAction(Ink.blue, Color.WHITE, 11, 44, 10)
                stopButton.styleAction(Ink.blush, Ink.red, 11, 44, 10)
                listOf(startButton, stopButton, switchAxisButton, openAppButton, collapseButton)
                    .forEachIndexed { i, button ->
                        addView(button, LayoutParams(dp(if (i < 2) 62 else 47), dp(44)).apply {
                            if (i > 0) marginStart = dp(4)
                        })
                    }
            }
        )
    }

    private var expanded = false
    private var alerted = false
    private var axisName = "（未知）"

    private var downX = 0f
    private var downY = 0f
    private var originX = 0
    private var originY = 0

    /** 系统认定的"这算移动了"阈值。用系统值而不是自己拍一个，触感才和别的 App 一致。 */
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        orientation = VERTICAL
        // 背景由 dot / panel 各自负责，外层保持透明——否则收起成圆之后
        // 外层那块方形底色还留在屏幕上，等于圆点白收。
        addView(dot)
        addView(panel)
        addView(handle)
        updateColors()
        // **默认收起**：平时屏幕上只有一个圆点，要用才点开。
        // 出错会自动展开（见 setAlert），所以不会出现"红点在那里但看不到原因"。
        setExpanded(false)
    }

    /**
     * 展开或收起。
     *
     * @param expand true 显示完整面板，false 只留圆点。
     */
    @SuppressLint("RtlHardcoded") // 拖动坐标始终是物理左、右边缘。
    fun setExpanded(expand: Boolean) {
        expanded = expand
        dot.visibility = if (!expand && dock == null) VISIBLE else GONE
        handle.visibility = if (!expand && dock != null) VISIBLE else GONE
        panel.visibility = if (expand) VISIBLE else GONE
        removeCallbacks(scrollTick)
        if (!expand && dock == null) post(scrollTick)
        handle.rotation = if (dock == DockSide.RIGHT) 180f else 0f
        // 右边贴齐时按窗口右边定位，面板宽度变化或旋转都不会把控件推到屏外。
        layoutParams.gravity = Gravity.TOP or if (dock == DockSide.RIGHT) Gravity.RIGHT else Gravity.LEFT
        if (dock != null) layoutParams.x = 0
        // 只有把手可以进入挖孔所在的边带，展开后仍使用系统安全区域。
        layoutParams.layoutInDisplayCutoutMode = if (!expand && dock != null) {
            avoidCamera()
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
        if (isAttachedToWindow) windowManager.updateViewLayout(this, layoutParams)
    }

    private fun avoidCamera() {
        val metrics = windowManager.currentWindowMetrics
        val cutout = metrics.windowInsets.displayCutout ?: return
        val camera = if (dock == DockSide.LEFT) cutout.boundingRectLeft else cutout.boundingRectRight
        if (camera.isEmpty) return
        layoutParams.y = dockY(layoutParams.y, handle.layoutParams.height, metrics.bounds.height(),
            camera.top, camera.bottom, dp(6))
    }

    fun setStatus(text: String) {
        statusText.text = text
    }

    /** 圆点上滚动的文字：正常时是轴名，出错时是停机报告首行——收起态唯一的信息通道。 */
    private fun refreshDotText() {
        val next = if (alerted) statusText.text else axisName
        if (dotText.text == next) return
        dotText.text = next
        // 换了内容就从头来，否则新文字会接着旧文字的偏移量，看着像跳了一下。
        // 具体停在哪由 nextMarqueeScroll 决定（放得下要居中，放不下从左边缘开始）。
        dotScroll = nextMarqueeScroll(
            current = 0,
            textWidth = dotText.paint.measureText(next.toString()).toInt(),
            viewWidth = dotText.width - dotText.paddingLeft - dotText.paddingRight,
            step = 0,
        )
        dotText.scrollTo(dotScroll, 0)
    }

    /**
     * 显示当前轴名。
     *
     * @param canSwitch 为 false 时禁用「切轴」按钮。跑轴期间不许切——换轴不会影响
     *   已经在跑的那一局（`Axis` 在 `startBattle` 时就取走了），但面板上的名字会和
     *   实际在执行的轴对不上，那种误导比"少一个功能"糟得多。
     */
    fun setAxis(name: String, canSwitch: Boolean) {
        axisName = name
        axisText.text = "当前轴：$name"
        switchAxisButton.isEnabled = canSwitch
        refreshDotText()
    }

    fun setAlert(on: Boolean) {
        if (alerted != on) {
            alerted = on
            updateColors()
        }
        refreshDotText()
        if (on) setExpanded(true)
    }

    override fun onDetachedFromWindow() {
        // 不摘掉的话这个 Runnable 会一直排在主线程队列里，服务停了也还在跑。
        removeCallbacks(scrollTick)
        super.onDetachedFromWindow()
    }

    private var dragging = false
    private var availableWidth = 0
    private var availableHeight = 0

    @SuppressLint("RtlHardcoded") // 同 setExpanded，方向由手指的物理位置决定。
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val dx = (event.rawX - downX).roundToInt()
        val dy = (event.rawY - downY).roundToInt()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = false
                downX = event.rawX
                downY = event.rawY
                val metrics = windowManager.currentWindowMetrics
                val cutout = metrics.windowInsets.displayCutout
                val handleVisible = !expanded && dock != null
                val inset = if (handleVisible) 0 else (cutout?.safeInsetLeft ?: 0) + (cutout?.safeInsetRight ?: 0)
                availableWidth = metrics.bounds.width() - inset
                availableHeight = metrics.bounds.height()
                // WindowManager 的 x/y 已相对窗口父区域，不能再减一次隐藏状态栏的高度。
                originX = if (dock == DockSide.RIGHT) availableWidth - width else layoutParams.x
                originY = layoutParams.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && isTapNotDrag(dx, dy, touchSlop)) return true
                dragging = true
                val (x, y) = clampOverlayPosition(
                    originX + dx, originY + dy, width, height, availableWidth, availableHeight,
                )
                layoutParams.gravity = Gravity.TOP or Gravity.LEFT
                layoutParams.x = x
                layoutParams.y = y
                windowManager.updateViewLayout(this, layoutParams)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) {
                    if (!expanded && event.actionMasked == MotionEvent.ACTION_UP && isTapNotDrag(dx, dy, touchSlop)) {
                        performClick()
                    }
                    return true
                }
                dragging = false
                val wasHandle = !expanded && dock != null
                dock = dockSide(layoutParams.x, width, availableWidth, dp(18))
                if (wasHandle && dock == null) {
                    // 把手拉回屏内时，圆心留在手指附近。
                    val camera = windowManager.currentWindowMetrics.windowInsets.displayCutout
                    val left = camera?.safeInsetLeft ?: 0
                    val right = camera?.safeInsetRight ?: 0
                    layoutParams.x = (layoutParams.x - left - (dp(DOT_DP) - width) / 2)
                        .coerceIn(0, (availableWidth - left - right - dp(DOT_DP)).coerceAtLeast(0))
                }
                setExpanded(expanded)
                if (!expanded && dock != null) {
                    handle.translationX = if (dock == DockSide.LEFT) -width.toFloat() else width.toFloat()
                    handle.animate().translationX(0f).setDuration(170).start()
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (!expanded) setExpanded(true)
        return true
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        val BG_NORMAL = Ink.blue

        /**
         * 收起态那个圆的直径（dp）。它是跑轴期间唯一常驻在游戏画面上的东西，
         * 所以越小越好；60dp 约合本机 158px，而最近的判据 `POPUP_PROBE`
         * 从 x=784 才开始，圆停在默认位置离它还很远。
         */
        const val DOT_DP = 60

        /** 滚动步长与周期：1px / 60ms ≈ 17px/s，慢到能看清，也不至于停着不动。 */
        const val SCROLL_STEP_PX = 1
        const val SCROLL_PERIOD_MS = 60L
    }
}

/** 悬浮窗的窗口参数。TYPE_APPLICATION_OVERLAY 是 API 26 起的唯一合法类型。 */
fun overlayLayoutParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
    WindowManager.LayoutParams.WRAP_CONTENT,
    WindowManager.LayoutParams.WRAP_CONTENT,
    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
    // NOT_FOCUSABLE 保证游戏仍能正常接收按键；不加 NOT_TOUCHABLE，否则拖不动
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
    android.graphics.PixelFormat.TRANSLUCENT,
).apply {
    gravity = android.view.Gravity.TOP or android.view.Gravity.START
    x = 0
    y = 200
}
