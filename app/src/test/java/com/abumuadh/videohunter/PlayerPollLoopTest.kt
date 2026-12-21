package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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

    @Test
    fun longDragIsNotSnappedBackByPollTicks() {
        // Regression (كونان المراجع، task_657306721b11c83129bb2d7dc977a901):
        // the slider sought on every drag movement with no dragging flag,
        // and the 500ms poll wrote currentPosition into positionMs during
        // the drag itself, snapping the thumb back to the pre-seek spot.
        // Now the poll must not write while dragging, and the seek happens
        // once on release (onValueChangeFinished).
        assertTrue(playerPollWritesPosition(prepared = true, completed = false, dragging = false))
        assertFalse(playerPollWritesPosition(prepared = true, completed = false, dragging = true))
        assertFalse(playerPollWritesPosition(prepared = false, completed = false, dragging = false))
        assertFalse(playerPollWritesPosition(prepared = true, completed = true, dragging = false))

        // Simulate a long drag: preview at 90s, real position still 10s,
        // several poll ticks fire — the preview must survive them all.
        var positionMs = 90_000
        val realPositionMs = 10_000
        repeat(6) {
            if (playerPollWritesPosition(prepared = true, completed = false, dragging = true)) {
                positionMs = realPositionMs
            }
        }
        assertEquals("drag preview survives poll ticks", 90_000, positionMs)
        // After release the poll writes again.
        if (playerPollWritesPosition(prepared = true, completed = false, dragging = false)) {
            positionMs = realPositionMs
        }
        assertEquals(realPositionMs, positionMs)

        val source = listOf(
            "src/main/java/com/abumuadh/videohunter/MainActivity.kt",
            "app/src/main/java/com/abumuadh/videohunter/MainActivity.kt",
        ).map(::File).firstOrNull { it.exists() }?.readText()
            ?: error("MainActivity.kt not found")
        val slider = source.substringAfter("Slider(").substringBefore("Text(")
        assertTrue("drag sets the flag", "dragging = true" in slider)
        assertTrue("single seek on release", "onValueChangeFinished" in slider)
        assertEquals(
            "exactly one seekTo in the slider, on release",
            1,
            Regex("""seekTo\(""").findAll(slider).count(),
        )
        assertTrue(
            "poll loop consults the dragging flag",
            "playerPollWritesPosition(prepared, completed, dragging)" in source,
        )
    }
}
