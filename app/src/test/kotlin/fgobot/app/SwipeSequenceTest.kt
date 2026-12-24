package fgobot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/**
 * [SwipeSequence] 的等待 / 截止 / 中断账目。两笔手势用假的派发函数代替：
 * 回调从另一条线程触发，模拟 `dispatchGesture` 把结果投递到主线程。
 */
class SwipeSequenceTest {

    /** 记录两笔各被派发了几次；回调由测试决定何时、以什么结果触发。 */
    private class FakeStrokes(
        private val moveResult: Boolean?, // null = 永不回调
        private val holdResult: Boolean? = true,
        private val moveDelayMs: Long = 20,
        private val interruptDuringMove: Boolean = false,
    ) {
        var moveDispatched = 0
        var holdDispatched = 0

        /** 第一笔的回调是否已触发；第二笔派发那一刻记下它，用来查「先等第一笔结束才补发」。 */
        @Volatile
        var moveFired = false
        var holdSawMoveFinished: Boolean? = null

        val move: ((Boolean) -> Unit) -> Boolean = { onDone ->
            moveDispatched++
            if (interruptDuringMove) Thread.currentThread().interrupt()
            fireLater(moveResult, moveDelayMs) {
                moveFired = true
                onDone(it)
            }
            true
        }
        val hold: ((Boolean) -> Unit) -> Boolean = { onDone ->
            holdDispatched++
            holdSawMoveFinished = moveFired
            fireLater(holdResult, 20, onDone)
            true
        }

        private fun fireLater(result: Boolean?, delayMs: Long, onDone: (Boolean) -> Unit) {
            if (result == null) return
            Thread {
                Thread.sleep(delayMs)
                onDone(result)
            }.start()
        }
    }

    /** 在一条新线程上跑，免得中断标志污染 JUnit 线程。 */
    private class Outcome(val result: Boolean?, val thrown: Throwable?, val flagAfter: Boolean)

    private fun runOnThread(strokes: FakeStrokes, budgetMs: Long = 2000): Outcome {
        val out = AtomicReference<Outcome>()
        val t = Thread {
            val r = try {
                Outcome(
                    SwipeSequence.run(budgetMs, strokes.move, strokes.hold) {},
                    null,
                    Thread.currentThread().isInterrupted,
                )
            } catch (e: Throwable) {
                Outcome(null, e, Thread.currentThread().isInterrupted)
            }
            out.set(r)
        }
        t.start()
        t.join(5000)
        assertFalse("SwipeSequence.run 卡住了", t.isAlive)
        return out.get()
    }

    @Test
    fun `两笔都完成才返回 true`() {
        val s = FakeStrokes(moveResult = true, holdResult = true)
        val o = runOnThread(s)
        assertNull(o.thrown)
        assertEquals(true, o.result)
        assertEquals(1, s.moveDispatched)
        assertEquals(1, s.holdDispatched)
    }

    @Test
    fun `第一笔被取消就不派第二笔`() {
        val s = FakeStrokes(moveResult = false)
        val o = runOnThread(s)
        assertEquals(false, o.result)
        assertEquals("第一笔已被取消、手指已抬起，不该再续接", 0, s.holdDispatched)
    }

    @Test
    fun `第二笔被取消返回 false`() {
        val s = FakeStrokes(moveResult = true, holdResult = false)
        assertEquals(false, runOnThread(s).result)
    }

    @Test
    fun `第一笔超时返回 false`() {
        val s = FakeStrokes(moveResult = null)
        val o = runOnThread(s, budgetMs = 100)
        assertNull(o.thrown)
        assertEquals(false, o.result)
    }

    /**
     * controller 裁定 R12：第一笔（willContinue）途中被打断，不能把注入的手指留在条目上——
     * 长按会弹出从者详情。必须等第一笔完成、补派松手那一笔，再恢复中断标志并抛出。
     */
    @Test
    fun `第一笔途中被打断仍补发松手并重抛中断`() {
        val s = FakeStrokes(moveResult = true, moveDelayMs = 100, interruptDuringMove = true)
        val o = runOnThread(s)
        assertTrue("应抛 InterruptedException，实际 ${o.thrown}", o.thrown is InterruptedException)
        assertTrue("中断标志必须恢复，停循环靠它", o.flagAfter)
        assertEquals("被打断也必须补派松手那一笔", 1, s.holdDispatched)
        assertEquals("松手那一笔必须等第一笔结束才派，续接才合法", true, s.holdSawMoveFinished)
    }

    @Test
    fun `第一笔途中被打断且第一笔被取消则不补发`() {
        val s = FakeStrokes(moveResult = false, moveDelayMs = 50, interruptDuringMove = true)
        val o = runOnThread(s)
        assertTrue(o.thrown is InterruptedException)
        assertTrue(o.flagAfter)
        assertEquals(0, s.holdDispatched)
    }

    @Test
    fun `第一笔没派发出去返回 false`() {
        var holds = 0
        val o = AtomicReference<Boolean>()
        val t = Thread {
            o.set(SwipeSequence.run(1000, { false }, { holds++; true }) {})
        }
        t.start()
        t.join(5000)
        assertEquals(false, o.get())
        assertEquals(0, holds)
    }
}
