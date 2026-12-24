package fgobot.vision.ocr

import fgobot.vision.Frame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class TimedRecognizerTest {

    private val crop = Frame(2, 1, IntArray(2) { 0xFF000000.toInt() })

    /** 1 步 2 类：类别 1 = "甲"，概率 0.9。 */
    private val okOutput = RecOutput(floatArrayOf(0.1f, 0.9f), steps = 1, classes = 2)

    private val warnings = Collections.synchronizedList(mutableListOf<String>())

    private fun timed(onClose: () -> Unit = {}, model: RecModel) =
        TimedRecognizer(TextRecognizer(model, listOf("甲")), onWarn = { msg, _ -> warnings += msg }, onClose = onClose)

    @Test
    fun `正常返回识别结果`() {
        timed { _, _ -> okOutput }.use { assertEquals(RecResult("甲", 0.9f), it.read(crop, 2000)) }
    }

    @Test
    fun `超时返回 null`() {
        val release = CountDownLatch(1)
        val t = timed { _, _ -> release.await(); okOutput }
        try {
            val t0 = System.nanoTime()
            assertNull(t.read(crop, 50))
            assertTrue("应在超时附近返回", (System.nanoTime() - t0) / 1_000_000 < 1500)
            assertTrue(warnings.toString(), warnings.any { "超时" in it })
        } finally {
            release.countDown()
            t.close()
        }
    }

    @Test
    fun `被打断时恢复中断标志并抛出`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val t = timed { _, _ -> started.countDown(); release.await(); okOutput }
        var thrown: Throwable? = null
        var flagAfter = false
        val caller = thread {
            try {
                t.read(crop, 10_000)
            } catch (e: Throwable) {
                thrown = e
                flagAfter = Thread.currentThread().isInterrupted
            }
        }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            caller.interrupt()
            caller.join(5000)
            assertTrue("调用线程应已结束", !caller.isAlive)
            assertTrue("应抛 InterruptedException，实际 $thrown", thrown is InterruptedException)
            assertTrue("中断标志应恢复", flagAfter)
        } finally {
            release.countDown()
            t.close()
        }
    }

    @Test
    fun `出错返回 null`() {
        timed { _, _ -> error("模型炸了") }.use {
            assertNull(it.read(crop, 2000))
            assertTrue(warnings.toString(), warnings.any { "出错" in it })
        }
    }

    @Test
    fun `类别数与字表不符时返回 null`() {
        // 字表 1 项 → 应为 2 类；给 3 类
        timed { _, _ -> RecOutput(floatArrayOf(0.1f, 0.8f, 0.1f), steps = 1, classes = 3) }.use {
            assertNull(it.read(crop, 2000))
        }
    }

    /**
     * 不靠计时：先由另一条线程发一次（超时给足）读、等工作线程**确实开始**推理（`started`）之后，
     * 本线程再发一次 50 ms 的读——它排在进行中的推理后面，必然超时（旧写法直接 50 ms 读，
     * 工作线程 50 ms 内没开工时任务被取消、`started` 永远等不到，偶发红）。
     */
    @Test
    fun `关闭时 onClose 排在进行中的推理之后执行`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val order = Collections.synchronizedList(mutableListOf<String>())
        val closed = CountDownLatch(1)
        val t = timed(onClose = { order += "onClose"; closed.countDown() }) { _, _ ->
            started.countDown(); release.await(); order += "infer-done"; okOutput
        }
        var firstResult: RecResult? = null
        val first = thread { firstResult = t.read(crop, 10_000) }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS)) // 推理进行中
            assertNull(t.read(crop, 50)) // 排在进行中的推理后面：超时
            t.close()
            assertEquals(listOf<String>(), order.toList())
            release.countDown()
            assertTrue(closed.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("infer-done", "onClose"), order.toList())
            first.join(5000)
            assertEquals("进行中的那次照常返回", RecResult("甲", 0.9f), firstResult)
            assertNull("关闭后读返回 null", t.read(crop, 50))
            t.close() // 重复关闭不抛
        } finally {
            release.countDown()
        }
    }
}
