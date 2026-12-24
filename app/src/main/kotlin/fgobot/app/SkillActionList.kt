package fgobot.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ancestors
import androidx.core.view.children
import kotlin.math.roundToInt

/** 拖动期间只做视觉预览，松手后才更新草稿。每个子 View 对应一条技能区操作。 */
@SuppressLint("ViewConstructor") // 只在编辑器里用代码创建，必须提供当前回合的排序回调。
internal class SkillActionList(context: Context, private val onMove: (Int, Int) -> Unit) :
    LinearLayout(context) {

    init {
        orientation = VERTICAL
    }

    private var dragged: View? = null
    private var from = 0
    private var to = 0
    private var grabOffset = 0f
    private var fingerY = 0f
    private var scrollPending = false
    private val visible = Rect()
    private val scroll by lazy { ancestors.filterIsInstance<ScrollView>().firstOrNull() }
    private val edge = context.px(48)

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onLongPress(e: MotionEvent) {
            if (!isAttachedToWindow || childCount < 2) return
            val row = children.firstOrNull { e.y >= it.top && e.y < it.bottom } ?: return
            // 让按下的选择器或删除按钮退出按压态，松手不能再触发点击。
            cancelChildPress(e)
            parent.requestDisallowInterceptTouchEvent(true)
            dragged = row
            from = indexOfChild(row)
            to = from
            grabOffset = e.y - row.top
            fingerY = e.y
            row.background = context.surface(Color.WHITE, 9, Ink.blue)
            row.translationZ = context.px(6).toFloat()
            row.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    })

    private fun cancelChildPress(down: MotionEvent) {
        val cancel = MotionEvent.obtain(down)
        cancel.action = MotionEvent.ACTION_CANCEL
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        gestures.onTouchEvent(event)
        // 即使按下的是文字或空白，也要继续接收事件。长按前页面仍可正常拦截滚动。
        if (dragged == null) return super.dispatchTouchEvent(event) || childCount > 1
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                fingerY = event.y
                preview()
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    finishDrag(commit = true)
                } else if (!scrollPending) {
                    scrollPending = true
                    postOnAnimation(autoScroll)
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> finishDrag(commit = false)
        }
        return true
    }

    private fun preview() {
        val row = dragged ?: return
        val top = (fingerY - grabOffset).coerceIn(0f, (height - row.height).toFloat())
        row.translationY = top - row.top

        // 用未平移的布局中线判断是否让位，避免动画过程中落点反复跳动。
        var target = from
        if (top < row.top) {
            while (target > 0 && top < centerOf(target - 1)) target--
        } else {
            while (target < childCount - 1 && top + row.height > centerOf(target + 1)) target++
        }
        if (target == to) return
        val previous = to
        to = target
        for (i in minOf(previous, to)..maxOf(previous, to)) {
            if (i == from) continue
            val shift = when {
                i in to until from -> row.height
                i in (from + 1)..to -> -row.height
                else -> 0
            }
            getChildAt(i).animate().translationY(shift.toFloat()).setDuration(120).start()
        }
    }

    private fun centerOf(index: Int) = getChildAt(index).let { it.top + it.height / 2f }

    // 手指停在可视区边缘时继续滚动，最多滚到本回合技能区的首尾。
    private val autoScroll = object : Runnable {
        override fun run() {
            scrollPending = false
            val page = scroll ?: return
            if (dragged == null || !getLocalVisibleRect(visible)) return
            val distance = when {
                visible.top > 0 && fingerY < visible.top + edge -> fingerY - visible.top - edge
                visible.bottom < height && fingerY > visible.bottom - edge -> fingerY - visible.bottom + edge
                else -> return
            }
            val step = (distance.coerceIn(-edge.toFloat(), edge.toFloat()) / 5).roundToInt()
            val before = page.scrollY
            page.scrollBy(0, step.coerceIn(-visible.top, height - visible.bottom))
            if (page.scrollY == before) return
            fingerY += page.scrollY - before
            preview()
            scrollPending = true
            postOnAnimation(this)
        }
    }

    private fun finishDrag(commit: Boolean) {
        val row = dragged ?: return
        dragged = null
        removeCallbacks(autoScroll)
        scrollPending = false
        parent?.requestDisallowInterceptTouchEvent(false)
        row.background = null
        row.translationZ = 0f
        children.forEach {
            it.animate().cancel()
            it.translationY = 0f
        }
        if (commit && from != to) onMove(from, to)
    }

    override fun onDetachedFromWindow() {
        finishDrag(commit = false)
        super.onDetachedFromWindow()
    }
}
