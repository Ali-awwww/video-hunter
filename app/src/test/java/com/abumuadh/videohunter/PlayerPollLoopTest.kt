package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerPollLoopTest {

    /** Fake scheduler: holds pending runnables, runs them on demand. */
    private class FakeScheduler {
        val pending = mutableListOf<Runnable>()
        fun post(runnable: Runnable, @Suppress("UNUSED_PARAMETER") delayMs: Long) {
            pending.add(runnable)
        }
        fun remove(runnable: Runnable) {
            pending.removeAll { it === runnable }
        }
        fun runPending() {
            val due = pending.toList()
            pending.clear()
            due.forEach { it.run() }
        }
    }

    @Test
    fun stopRemovesPendingTickAndEndsLoop() {
        val scheduler = FakeScheduler()
        var ticks = 0
        val loop = PlayerPollLoop(scheduler::post, scheduler::remove, 500) { ticks++ }
        loop.start()
        scheduler.runPending() // tick 1, reschedules
        scheduler.runPending() // tick 2, reschedules
        assertEquals(2, ticks)
        assertEquals(1, scheduler.pending.size)
        loop.stop()
        assertEquals("no pending tick after stop", 0, scheduler.pending.size)
        scheduler.runPending()
        assertEquals("loop stays dead after stop", 2, ticks)
    }

    @Test
    fun startIsIdempotentAndNeverDoublesLoop() {
        val scheduler = FakeScheduler()
        var ticks = 0
        val loop = PlayerPollLoop(scheduler::post, scheduler::remove, 500) { ticks++ }
        loop.start()
        loop.start() // re-entry while running: no second loop
        assertEquals(1, scheduler.pending.size)
        scheduler.runPending()
        assertEquals(1, ticks)
        assertEquals(1, scheduler.pending.size)
        loop.stop()
        loop.start() // fresh entry after stop works again, still single
        assertEquals(1, scheduler.pending.size)
        scheduler.runPending()
        assertEquals(2, ticks)
        loop.stop()
    }
}
