package fgobot.app

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.core.view.isVisible

/** 展开面板。任务状态由服务提供，面板只保存详情和确认页的显示状态。 */
@SuppressLint("ViewConstructor", "SetTextI18n")
internal class OverlayPanel(private val owner: OverlayView) : LinearLayout(owner.context) {
    private fun dp(value: Int) = context.px(value)
    private var active = false
    private var leveling = false
    private var alerted = false
    private var report = false
    private var detailed = false
    private var status = "待机"
    private var summary = status

    private fun action(label: String, icon: Glyph? = null, primary: Boolean = false, click: () -> Unit) =
        Button(context).apply {
            val tint = if (primary) Color.WHITE else Ink.blue
            styleAction(if (primary) Ink.blue else Ink.sky, tint, 14, 44, 12)
            text = label
            maxLines = 1
            if (icon != null) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(context.symbol(icon, tint, 17), null, null, null)
                compoundDrawablePadding = dp(5)
                // 给图文组合两侧留等宽空白，字号增大时优先保留文字。
                val side = ((dp(132 - 22) - paint.measureText(label)) / 2).toInt().coerceAtLeast(dp(4))
                setPadding(side, 0, side, 0)
            }
            setOnClickListener { click() }
        }

    private fun tool(glyph: Glyph, label: String, click: () -> Unit) =
        context.icon(glyph, Ink.secondary, 19).apply {
            contentDescription = label
            tooltipText = label
            background = ripple(context.surface(Color.TRANSPARENT, 10))
            setOnClickListener { click() }
        }

    private val indicator = View(context)
    private val title = context.caption(summary, 14, bold = true).apply {
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }
    private val expand = tool(Glyph.EXPAND, "展开详情") { toggleDetails() }
    private val open = tool(Glyph.OPEN_APP, context.getString(R.string.open_app)) { owner.onOpenApp?.invoke() }
    private val collapse = tool(Glyph.MINIMIZE, context.getString(R.string.collapse)) { owner.setExpanded(false) }
    private val header = context.stack(true).apply {
        setPadding(dp(2), 0, 0, 0)
        addView(indicator, dp(12), dp(12))
        flex(title, gap = 8)
        addView(expand, dp(36), dp(40))
        addView(open, dp(38), dp(40))
        addView(collapse, dp(38), dp(40))
    }

    private val axis = context.caption("", 14, bold = true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val switchAxis = context.stack(true).apply {
        setPadding(dp(12), 0, dp(12), 0)
        background = ripple(context.surface(0xfff1f5fb.toInt(), 11))
        addView(context.icon(Glyph.LAYERS, Ink.secondary, 17))
        flex(axis, gap = 9)
        addView(context.caption(context.getString(R.string.switch_axis), 13, Ink.blue, true).apply {
            setPadding(dp(10), 0, dp(6), 0)
        })
        addView(context.icon(Glyph.SWAP, Ink.blue, 16))
        setOnClickListener { owner.onSwitchAxis?.invoke() }
    }

    private val message = context.caption("", 13).apply {
        setLineSpacing(dp(2).toFloat(), 1f)
    }
    private val build = context.caption("构建 ${BuildConfig.BUILD_ID} · ${BuildConfig.BUILD_TIME}", 11, Ink.secondary)
    private val info = context.stack().apply {
        append(message)
        append(build, top = 4)
        setPadding(dp(3), dp(2), dp(3), dp(6))
    }
    private val content = object : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // 长报错和放大字体留在可滚动区，停止和收起始终保留在外面。
            val limit = minOf(dp(156), MeasureSpec.getSize(heightMeasureSpec))
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        }
    }.apply {
        addView(context.stack().apply {
            append(info)
            append(switchAxis, height = dp(44))
        })
    }
    private val start = action(context.getString(R.string.start_battle), Glyph.PLAY, primary = true) {
        owner.onStartBattle?.invoke()
    }
    private val upgrade = action("从者升级", Glyph.UPGRADE) { showPrompt(true) }
    private val launch = context.stack(true).apply {
        flex(start)
        flex(upgrade, gap = 8)
    }
    private val stop = action(context.getString(R.string.stop_battle)) { owner.onStopBattle?.invoke() }.apply {
        styleAction(Ink.blush, Ink.red, 14, 44, 12)
    }
    private val resume = action("恢复观察") { owner.onStopBattle?.invoke() }
    private val controls = context.stack().apply {
        append(header, height = dp(42))
        append(content, top = 2)
        append(launch, top = 10)
        append(stop, top = 10)
        append(resume, top = 8)
    }

    private val note = context.caption("", 12, Ink.secondary)
    private val autoAscend = Switch(context).apply {
        text = "材料足够时自动灵基再临"
        textSize = 14f
        setTextColor(Ink.navy)
        minimumHeight = dp(42)
        switchPadding = dp(6)
        showText = false
        thumbTintList = ColorStateList.valueOf(Color.WHITE)
        trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(Ink.blue, 0xffadbbcf.toInt()),
        )
        setOnCheckedChangeListener { _, on ->
            note.text = if (on) "消耗再临素材和量子，材料不足或需要圣杯转临时停止。"
                else "升到当前等级上限或材料不足时停止。"
        }
        isChecked = true
    }
    private val prompt: LinearLayout = context.stack().apply {
        visibility = GONE
        append(context.caption("从者升级", 17, bold = true), top = 10)
        append(context.caption(
            "选好从者，留空素材栏，保持游戏在前台。将按推荐条件消耗经验卡和量子。",
            13, Ink.secondary,
        ).apply { setLineSpacing(dp(2).toFloat(), 1f) }, top = 6)
        append(context.stack().apply {
            background = context.surface(0xfff1f5fb.toInt(), 12)
            setPadding(dp(12), 0, dp(12), dp(10))
            append(autoAscend)
            append(note)
        }, top = 12)
        append(context.stack(true).apply {
            flex(action("取消") { showPrompt(false) })
            flex(action("开始升级", primary = true) {
                if (!active && isShownPrompt()) {
                    showPrompt(false)
                    owner.onStartLevelUp?.invoke(autoAscend.isChecked)
                }
            }, gap = 8)
        }, top = 12)
    }
    private fun isShownPrompt() = prompt.isVisible

    init {
        orientation = VERTICAL
        layoutParams = LayoutParams(dp(296), WRAP_CONTENT)
        setPadding(dp(12), dp(5), dp(12), dp(12))
        background = context.surface(0xfffcfdff.toInt(), 19, Ink.border)
        append(controls)
        append(prompt)
        refresh()
    }

    private fun showPrompt(show: Boolean) {
        controls.visibility = if (show) GONE else VISIBLE
        prompt.visibility = if (show) VISIBLE else GONE
    }

    fun resetPage() {
        showPrompt(false)
        if (detailed) toggleDetails()
    }

    private fun toggleDetails() {
        detailed = !detailed
        expand.rotation = if (detailed) 180f else 0f
        expand.contentDescription = if (detailed) "收起详情" else "展开详情"
        expand.tooltipText = expand.contentDescription
        content.scrollTo(0, 0)
        refresh()
    }

    fun setAxis(name: String, idle: Boolean, upgrading: Boolean) {
        active = !idle || upgrading
        leveling = upgrading
        if (active) resetPage()
        axis.text = name
        switchAxis.contentDescription = "当前轴，$name，切轴"
        start.isEnabled = !active
        upgrade.isEnabled = !active
        switchAxis.isEnabled = !active
        open.isEnabled = !active
        refresh()
    }

    fun setStatus(text: String, short: String = text.substringBefore('\n'), result: Boolean = false) {
        if (status == text && summary == short && report == result) return
        val changed = report != result || summary != short
        status = text
        summary = short
        report = result
        if (result) resetPage()
        if (changed || result) refresh()
        else if (info.isVisible) message.text = status
    }

    fun setAlert(on: Boolean) {
        if (on) showPrompt(false)
        if (alerted == on) return
        alerted = on
        refresh()
    }

    private fun refresh() {
        val accent = when {
            alerted -> Ink.red
            active -> Ink.blue
            else -> 0xff11856c.toInt()
        }
        indicator.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accent)
            setStroke(dp(3), if (alerted) Ink.blush else if (active) Ink.sky else 0xffd5f4eb.toInt())
        }
        title.text = when {
            alerted -> "需要检查"
            report -> "执行结果"
            leveling -> "从者升级中"
            active -> "跑轴中"
            else -> summary
        }
        title.setTextColor(if (alerted) Ink.red else Ink.navy)
        message.setTextColor(if (alerted) Ink.red else Ink.navy)
        val showMessage = detailed || active || alerted || report
        if (showMessage) message.text = status
        info.visibility = if (showMessage) VISIBLE else GONE
        build.visibility = if (detailed) VISIBLE else GONE
        switchAxis.visibility = if (active) GONE else VISIBLE
        launch.visibility = if (active) GONE else VISIBLE
        open.visibility = if (active) GONE else VISIBLE
        stop.visibility = if (active) VISIBLE else GONE
        stop.text = if (leveling) "停止升级" else context.getString(R.string.stop_battle)
        resume.visibility = if (report && !active) VISIBLE else GONE
    }
}
