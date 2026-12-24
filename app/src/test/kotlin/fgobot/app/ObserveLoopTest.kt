package fgobot.app

import fgobot.vision.CardSnapshot
import fgobot.vision.Frame
import fgobot.vision.Scene
import fgobot.vision.Vision
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class ObserveLoopTest {
    private val frame = Frame(1, 1, intArrayOf(0xff112233.toInt()))
    private val vision = object : Vision {
        override fun detectScene(frame: Frame) = Scene.ANIMATING
        override fun readCards(frame: Frame) = CardSnapshot(emptyList(), emptyList())
    }

    private fun capturer(read: () -> Frame?) = object : ScreenCapturer {
        override fun start() = true
        override fun stop() = Unit
        override fun capture() = read()
    }

    @Test
    fun captureFailureIsReportedInsteadOfEscapingWorker() {
        val reported = CountDownLatch(1)
        val errors = CopyOnWriteArrayList<String>()
        val loop = ObserveLoop(
            capturer { throw IllegalStateException("maxImages (2) has already been acquired") }, vision,
            onState = { _, _ -> fail("failed capture must not publish state") },
            onError = { errors += it; reported.countDown() },
        )
        try {
            loop.start()
            assertTrue(reported.await(3, TimeUnit.SECONDS))
            loop.stop()
            assertEquals(1, errors.size)
            assertTrue(errors.single().contains("IllegalStateException"))
            assertTrue(errors.single().contains("maxImages (2)"))
        } finally { loop.stop() }
    }

    @Test
    fun restartWaitsForUninterruptibleOldCaptureAndDropsItsState() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val resumed = CountDownLatch(1)
        val calls = AtomicInteger()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val states = CopyOnWriteArrayList<Thread>()
        val readers = CopyOnWriteArrayList<Thread>()
        val errors = CopyOnWriteArrayList<String>()
        val loop = ObserveLoop(capturer {
            readers += Thread.currentThread()
            peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            try {
                if (calls.incrementAndGet() == 1) {
                    entered.countDown()
                    // 模拟 Android/native 调用超出 join(1000)，且不响应中断。
                    while (release.count > 0) {
                        try { release.await() } catch (_: InterruptedException) { }
                    }
                }
                frame
            } finally { active.decrementAndGet() }
        }, vision, onState = { _, _ -> states += Thread.currentThread(); resumed.countDown() }, onError = { errors += it })
        try {
            loop.start()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            loop.stop()
            loop.start()
            assertEquals("旧 capture 没结束时不能启动第二个", 1, calls.get())
            release.countDown()
            assertTrue(resumed.await(3, TimeUnit.SECONDS))
            loop.stop()
            assertEquals(1, peak.get())
            assertTrue(states.none { it === readers.first() })
            assertTrue(errors.isEmpty())
        } finally { release.countDown(); loop.stop() }
    }

    @Test
    fun stopCancelsQueuedRestart() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val readers = CopyOnWriteArrayList<Thread>()
        val errors = CopyOnWriteArrayList<String>()
        val loop = ObserveLoop(capturer {
            readers += Thread.currentThread()
            calls.incrementAndGet()
            entered.countDown()
            while (release.count > 0) {
                try { release.await() } catch (_: InterruptedException) { }
            }
            frame
        }, vision, onState = { _, _ -> fail("stopped frame must not be published") }, onError = { errors += it })
        try {
            loop.start()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            loop.stop()
            loop.start()
            loop.stop()
            release.countDown()
            readers.first().join(3000)
            assertFalse(readers.first().isAlive)
            assertEquals(1, calls.get())
            assertTrue(errors.isEmpty())
        } finally { release.countDown(); loop.stop() }
    }

    @Test
    fun stopFromCallbackDoesNotJoinItselfOrReportInterruption() {
        val reported = CountDownLatch(1)
        val errors = CopyOnWriteArrayList<String>()
        lateinit var loop: ObserveLoop
        loop = ObserveLoop(capturer { frame }, vision, onState = { _, _ -> loop.stop(); reported.countDown() }, onError = { errors += it })
        try {
            loop.start()
            assertTrue(reported.await(3, TimeUnit.SECONDS))
            loop.stop()
            assertTrue(errors.isEmpty())
        } finally { loop.stop() }
    }

    @Test
    fun passiveObservationUsesQuarterSecondCadence() {
        val times = CopyOnWriteArrayList<Long>()
        val ready = CountDownLatch(5)
        val errors = CopyOnWriteArrayList<String>()
        val loop = ObserveLoop(capturer { times += System.nanoTime(); frame }, vision,
            onState = { _, _ -> ready.countDown() }, onError = { errors += it })
        try {
            loop.start()
            assertTrue(ready.await(4, TimeUnit.SECONDS))
            loop.stop()
            assertTrue(errors.isEmpty())
            val durationMs = (times[4] - times[0]) / 1_000_000
            assertTrue("5 帧之间至少 4 个 250 ms 间隔："+durationMs, durationMs >= 950L)
        } finally { loop.stop() }
    }
    @Test
    fun unknownAlarmKeepsOriginalThirtyFramesThenBacksOff() {
        val times = CopyOnWriteArrayList<Long>()
        val alarm = CountDownLatch(1)
        val afterAlarm = CountDownLatch(3)
        val errors = CopyOnWriteArrayList<String>()
        val unknown = object : Vision {
            override fun detectScene(frame: Frame) = Scene.UNKNOWN
            override fun readCards(frame: Frame) = CardSnapshot(emptyList(), emptyList())
        }
        val loop = ObserveLoop(capturer { times += System.nanoTime(); frame }, unknown,
            onState = { _, _ -> if (times.size > 30) afterAlarm.countDown() },
            onError = { errors += it; assertEquals(30, times.size); alarm.countDown() })
        try {
            loop.start()
            assertTrue(alarm.await(5, TimeUnit.SECONDS))
            assertTrue(afterAlarm.await(3, TimeUnit.SECONDS))
            loop.stop()
            assertEquals(1, errors.size)
            val beforeMs = (times[29] - times[0]) / 1_000_000
            assertTrue("30 帧保持约 3 秒而非 7.5 秒："+beforeMs, beforeMs in 2800L..4500L)
            val afterMs = (times[32] - times[29]) / 1_000_000
            assertTrue("报警后空闲画面降频："+afterMs, afterMs >= 700L)
        } finally { loop.stop() }
    }
}
