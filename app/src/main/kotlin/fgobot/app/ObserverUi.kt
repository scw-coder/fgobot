package fgobot.app

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.PathParser
import kotlin.math.roundToInt

internal object Ink {
    val navy = Color.rgb(21, 43, 79)
    val secondary = Color.rgb(82, 105, 135)
    val blue = Color.rgb(35, 94, 216)
    val sky = Color.rgb(233, 242, 255)
    val page = Color.rgb(243, 247, 254)
    val border = Color.rgb(220, 231, 247)
    val gold = Color.rgb(255, 212, 115)
    val red = Color.rgb(187, 49, 68)
    val blush = Color.rgb(255, 238, 241)
}

internal fun Context.px(dp: Int) = (dp * resources.displayMetrics.density).roundToInt()

internal fun Context.surface(fill: Int, radius: Int = 16, edge: Int? = null) = GradientDrawable().apply {
    setColor(fill)
    cornerRadius = px(radius).toFloat()
    if (edge != null) setStroke(px(1), edge)
}

internal fun ripple(base: Drawable) = RippleDrawable(ColorStateList.valueOf(0x230C4184), base, null)

internal fun Context.caption(value: CharSequence, size: Int = 14, color: Int = Ink.navy, bold: Boolean = false) =
    TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER_VERTICAL
    }

internal fun Context.stack(horizontal: Boolean = false) = LinearLayout(this).apply {
    orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
    if (horizontal) gravity = Gravity.CENTER_VERTICAL
}

internal fun LinearLayout.append(child: View, top: Int = 0, height: Int = WRAP_CONTENT) {
    addView(child, LinearLayout.LayoutParams(MATCH_PARENT, height).apply { topMargin = context.px(top) })
}

internal fun LinearLayout.flex(child: View, weight: Float = 1f, gap: Int = 0) {
    addView(child, LinearLayout.LayoutParams(0, WRAP_CONTENT, weight).apply { marginStart = context.px(gap) })
}

internal fun Button.styleAction(
    fill: Int = Ink.sky, ink: Int = Ink.blue, size: Int = 14, height: Int = 44, radius: Int = 12,
) {
    minWidth = 0
    minimumWidth = 0
    minHeight = context.px(height)
    minimumHeight = minHeight
    isAllCaps = false
    textSize = size.toFloat()
    setTextColor(ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(0xff98a9c2.toInt(), ink),
    ))
    stateListAnimator = null
    elevation = 0f
    gravity = Gravity.CENTER
    background = ripple(context.surface(fill, radius, if (fill == Color.WHITE) Ink.border else null))
    setPadding(context.px(5), context.px(3), context.px(5), context.px(3))
}

internal enum class Glyph(val data: String) {
    GRIP("M9,5h0.1 M15,5h0.1 M9,12h0.1 M15,12h0.1 M9,19h0.1 M15,19h0.1"),
    BACK("M15,5 L8,12 L15,19"),
    NEXT("M9,5 L16,12 L9,19"),
    LAYERS("M2,8 L12,3 L22,8 L12,13 Z M3,12 L12,17 L21,12 M3,16 L12,21 L21,16"),
    WINDOWS("M3,15 V5 Q3,3 5,3 H15 M10,8 H19 Q21,8 21,10 V19 Q21,21 19,21 H10 Q8,21 8,19 V10 Q8,8 10,8 Z M9,12 H20"),
    PERSON("M10,4 A2,2 0,1 1,14 4 A2,2 0,1 1,10 4 M3,8 L12,10 L21,8 M12,10 V14 M7,21 L12,14 L17,21"),
    SPEED("M3,6 L11,12 L3,18 Z M13,6 L21,12 L13,18 Z"),
    PLAY("M6,4 L20,12 L6,20 Z"),
    STOP("M6,5 H18 Q19,5 19,6 V18 Q19,19 18,19 H6 Q5,19 5,18 V6 Q5,5 6,5 Z"),
    UPGRADE("M5,12 L12,5 L19,12 M5,19 L12,12 L19,19"),
    OPEN_APP("M14,4 H20 V10 M20,4 L11,13 M10,5 H6 Q4,5 4,7 V18 Q4,20 6,20 H17 Q19,20 19,18 V14"),
    MINIMIZE("M5,12 H19"),
    EXPAND("M6,9 L12,15 L18,9"),
    SWAP("M3,8 H20 L16,4 M21,16 H4 L8,20"),
    CHECK("M4,12 L10,18 L20,6"),
    COMPASS("M12,1 L15,9 L23,12 L15,15 L12,23 L9,15 L1,12 L9,9 Z"),
}

internal fun Context.symbol(glyph: Glyph, tint: Int, size: Int = 20): Drawable {
    val path = PathParser.createPathFromPathData(glyph.data)
    val side = px(size)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = if (glyph in listOf(Glyph.PLAY, Glyph.STOP, Glyph.COMPASS)) Paint.Style.FILL else Paint.Style.STROKE
        strokeWidth = if (glyph == Glyph.GRIP) 3.5f else 1.9f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    return object : Drawable() {
        override fun draw(canvas: Canvas) {
            canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
            canvas.drawPath(path, paint)
            canvas.restore()
        }
        override fun getIntrinsicWidth() = side
        override fun getIntrinsicHeight() = side
        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
        @Deprecated("Drawable opacity")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

internal fun Context.icon(glyph: Glyph, tint: Int = Ink.blue, size: Int = 20) = ImageView(this).apply {
    setImageDrawable(symbol(glyph, tint, size))
    scaleType = ImageView.ScaleType.CENTER
}

internal fun Activity.pageHeading(title: String, trailing: View? = null) = stack(true).apply {
    addView(icon(Glyph.BACK).apply {
        background = ripple(surface(Color.WHITE, 13, Ink.border))
        contentDescription = "返回"
        setOnClickListener { finish() }
    }, px(42), px(42))
    flex(caption(title, 21, bold = true), gap = 12)
    if (trailing != null) addView(trailing)
}
