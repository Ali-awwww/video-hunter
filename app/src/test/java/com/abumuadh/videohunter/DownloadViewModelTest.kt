package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Regression tests for the two defects reported by كونان المراجع:
 * 1. Rotation during download lost state/controller (remember-only).
 *    State now lives in DownloadViewModel, retained by the framework
 *    across Activity recreation; the same instance must keep URL, phase
 *    and a working cancel while a download is in flight.
 * 2. Cancel was disabled while fetching info, and the fetch had no
 *    process id or socket timeout. Fetch now runs through the engine
 *    with the download's process id; cancelling during FETCHING_INFO
 *    must end in CANCELLED and reach the engine with that id.
 */
class DownloadViewModelTest {

    private class BlockingEngine : DownloadEngine {
        val fetchStarted = CountDownLatch(1)
        @Volatile var cancelledId: String? = null
        private val release = CountDownLatch(1)

        override fun init(): Boolean = true

        override fun fetchInfo(url: String, processId: String): VideoMeta? {
            fetchStarted.countDown()
            // Slow/hung platform; cancel() releases us the way
            // destroyProcessById kills the yt-dlp process.
            release.await(10, TimeUnit.SECONDS)
            return null
        }

        override fun download(
            url: String, processId: String, workDir: File,
            onProgress: (Float, Long, String?) -> Unit,
        ) = Unit

        override fun cancel(processId: String) {
            cancelledId = processId
            release.countDown()
        }
    }

    private fun awaitPhase(vm: DownloadViewModel, phase: Phase) {
        val deadline = System.currentTimeMillis() + 10_000
        while (vm.state.phase != phase && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertEquals(phase, vm.state.phase)
    }

    @Test
    fun cancelDuringFetchInfoEndsCancelled() {
        val engine = BlockingEngine()
        val vm = DownloadViewModel()
        vm.attachEngine(engine)
        vm.url = "https://www.youtube.com/watch?v=abc"
        vm.start()

        assertTrue(engine.fetchStarted.await(10, TimeUnit.SECONDS))
        awaitPhase(vm, Phase.FETCHING_INFO)
        assertTrue("busy during fetch, cancel must be available", vm.state.busy)

        vm.cancel()
        awaitPhase(vm, Phase.CANCELLED)
        assertTrue("engine got cancel for the fetch process id", engine.cancelledId != null)
    }

    @Test
    fun stateAndUrlSurviveRecreation() {
        val engine = BlockingEngine()
        val vm = DownloadViewModel()
        vm.attachEngine(engine)
        vm.url = "https://www.tiktok.com/@x/video/1"
        vm.start()
        assertTrue(engine.fetchStarted.await(10, TimeUnit.SECONDS))
        awaitPhase(vm, Phase.FETCHING_INFO)

        // Simulated recreated screen (rotation) reading the retained VM:
        assertEquals("https://www.tiktok.com/@x/video/1", vm.url)
        assertEquals(Phase.FETCHING_INFO, vm.state.phase)
        assertTrue(vm.state.busy)

        // Cancel from the recreated screen still reaches the process.
        vm.cancel()
        awaitPhase(vm, Phase.CANCELLED)
    }

    @Test
    fun parseInfoJsonExtractsMeta() {
        val meta = parseInfoJson(
            """{"title":"Me at the zoo","extractor_key":"Youtube","duration":19}"""
        )
        assertEquals("Me at the zoo", meta?.title)
        assertEquals("Youtube", meta?.platform)
        assertEquals(19, meta?.durationSec)
    }
}
