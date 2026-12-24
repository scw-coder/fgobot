package fgobot.app

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import androidx.core.graphics.drawable.toDrawable

/** 悬浮窗上的快速选择器。滚动、返回和点外部只影响弹窗，只有点行才会回传轴。 */
internal class AxisPickerDialog(
    owner: Context,
    private val choices: AxisStore.Choices,
    private val onSelect: (AxisStore.AxisEntry) -> Unit,
) : Dialog(owner, android.R.style.Theme_Material_Light_Dialog_NoActionBar) {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val ctx = context
        val config = ctx.resources.configuration
        val rows = choices.entries
        val current = rows.indexOf(choices.current)
        val rowHeight = ctx.px(48)
        val listHeight = minOf(rows.size * rowHeight, ctx.px((config.screenHeightDp - 112).coerceIn(96, 384)))
        val header = ctx.stack(true).apply {
            setPadding(ctx.px(16), 0, ctx.px(6), 0)
            addView(ctx.caption("切换预设轴", 18, bold = true))
            flex(ctx.caption(ctx.getString(R.string.axis_count, rows.size), 12, Ink.secondary), gap = 10)
            addView(ctx.caption("取消", 15, Ink.blue).apply {
                gravity = Gravity.CENTER
                background = ripple(ctx.surface(Color.WHITE, 12))
                setOnClickListener { cancel() }
            }, ctx.px(60), ctx.px(44))
        }
        val list = ListView(ctx).apply {
            divider = null
            isVerticalScrollBarEnabled = false
            selector = Color.TRANSPARENT.toDrawable()
            adapter = object : ArrayAdapter<AxisStore.AxisEntry>(ctx, 0, rows) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = convertView as? AxisRow ?: AxisRow(ctx)
                    row.bind(rows[position].name, position, position == current)
                    return row
                }
            }
            if (rows.size * rowHeight > listHeight) {
                isFastScrollEnabled = true
                isFastScrollAlwaysVisible = true
            }
            setOnItemClickListener { _, _, position, _ ->
                if (isShowing && position != current) onSelect(rows[position])
                dismiss()
            }
            if (current >= 0) setSelectionFromTop(current, (listHeight - rowHeight) / 2)
        }
        setContentView(ctx.stack().apply {
            append(header, height = ctx.px(56))
            append(View(ctx).apply { setBackgroundColor(Ink.border) }, height = ctx.px(1))
            append(list, height = listHeight)
            setPadding(ctx.px(6), 0, ctx.px(6), ctx.px(10))
        })
        setCanceledOnTouchOutside(true)
        window?.apply {
            setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            setBackgroundDrawable(ctx.surface(Color.WHITE, 20))
            setDimAmount(0.34f)
            setLayout(ctx.px(minOf(420, config.screenWidthDp - 32)), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private class AxisRow(ctx: Context) : LinearLayout(ctx) {
        private val number = ctx.caption("", 13, Ink.secondary).apply { gravity = Gravity.CENTER }
        private val name = ctx.caption("", 15)
        private val check = ctx.icon(Glyph.CHECK)
        private val star = ctx.icon(Glyph.COMPASS, 0xffcc9018.toInt(), 21)

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.px(48)
            setPadding(ctx.px(9), ctx.px(6), ctx.px(24), ctx.px(6))
            addView(number, ctx.px(33), ctx.px(32))
            addView(star, ctx.px(33), ctx.px(32))
            flex(name, gap = 8)
            addView(check, ctx.px(28), ctx.px(26))
        }

        fun bind(label: String, index: Int, current: Boolean) {
            number.text = (index + 1).toString()
            number.visibility = if (current) GONE else VISIBLE
            star.visibility = if (current) VISIBLE else GONE
            check.visibility = if (current) VISIBLE else INVISIBLE
            name.text = label
            name.setTextColor(if (current) Ink.blue else Ink.navy)
            name.paint.isFakeBoldText = current
            contentDescription = if (current) "当前轴，$label" else label
            background = ripple(context.surface(if (current) Ink.sky else Color.WHITE, 12))
        }
    }
}
