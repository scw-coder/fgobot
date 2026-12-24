package fgobot.app

import fgobot.script.SessionConfig
import fgobot.vision.Apple
import org.junit.Assert.*
import org.junit.Test

class ManualRunStartTest {
    private val single = SessionConfig(1, null, 0)
    private val multi = SessionConfig(8, Apple.COPPER, 6)
    private val queued = mutableListOf<Pair<Runnable, Long>>()
    private val started = mutableListOf<SessionConfig>()
    private val manual: ManualRunStart = ManualRunStart(
        postDelayed = { task, delay -> queued.add(task to delay) },
        remove = { task -> queued.removeAll { it.first === task } },
        start = ::onStart,
    )

    private fun onStart(config: SessionConfig) {
        assertFalse(manual.pending)
        started.add(config)
    }

    @Test
    fun dismissWithoutConfirmationDoesNothing() {
        manual.onDismiss(null)
        assertFalse(manual.pending)
        assertTrue(queued.isEmpty())
        assertTrue(started.isEmpty())
    }

    @Test
    fun singleAndMultiRunWaitHalfASecondAfterDismissal() {
        for (config in listOf(single, multi)) {
            manual.onDismiss(config)
            assertTrue(manual.pending)
            assertTrue(started.isEmpty())
            val (task, delay) = queued.single()
            assertEquals(500L, delay)
            queued.clear()
            task.run()
            assertEquals(listOf(config), started)
            started.clear()
        }
    }

    @Test
    fun repeatedConfirmationCannotReplaceOrDuplicateStart() {
        manual.onDismiss(single)
        manual.onDismiss(multi)
        val task = queued.single().first
        task.run()
        task.run()
        assertEquals(listOf(single), started)
    }

    @Test
    fun stopRemovesCallbackAndStaleCallbackCannotStartANewRun() {
        manual.onDismiss(multi)
        val old = queued.single().first
        manual.cancel()
        assertTrue(queued.isEmpty())
        assertFalse(manual.pending)
        manual.onDismiss(single)
        old.run()
        assertTrue(started.isEmpty())
        assertTrue(manual.pending)
        queued.single().first.run()
        assertEquals(listOf(single), started)
    }
}
