package com.abumuadh.videohunter

import androidx.lifecycle.SavedStateHandle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression (كونان المراجع): leaving the app during a download or the
 * quality choice orphaned the operation. The worker was a plain thread
 * waiting on a latch with no timeout, DownloadViewModel had no
 * onCleared, and a reopened screen built a fresh controller with its
 * own guard, so back during quality choice hung the thread forever
 * with no UI to choose or cancel, back during download lost progress
 * and cancel, and reopening could start a parallel download and a
 * duplicate save. Now onCleared cancels (releasing the latch), the
 * latch wait re-checks the cancel flag, and the start guard is
 * process-wide so a fresh controller cannot start over a dying one.
 */
class OrphanDownloadTest {

    /** Info returns at once; download never writes a file. */
    private class InstantInfoEngine : DownloadEngine {
        val fetchCount = AtomicInteger(0)
        override fun init(): Boolean = true
        override fun fetchInfo(url: String, processId: String): VideoMeta? {
            fetchCount.incrementAndGet()
            return null
        }
        override fun download(
            url: String, processId: String, workDir: File, formatSelector: String,
            onProgress: (Float, Long, String?, String) -> Unit,
        ) = Unit
        override fun cancel(processId: String) = Unit
    }

    /** Fetch blocks until cancel releases it, like a hung platform. */
    private class BlockingFetchEngine : DownloadEngine {
        val fetchStarted = CountDownLatch(1)
        val fetchCount = AtomicInteger(0)
        private val release = CountDownLatch(1)
        override fun init(): Boolean = true
        override fun fetchInfo(url: String, processId: String): VideoMeta? {
            fetchCount.incrementAndGet()
            fetchStarted.countDown()
            release.await(10, TimeUnit.SECONDS)
            return null
        }
        override fun download(
            url: String, processId: String, workDir: File, formatSelector: String,
            onProgress: (Float, Long, String?, String) -> Unit,
        ) = Unit
        override fun cancel(processId: String) {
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
    fun leavingDuringQualityChoiceReleasesThreadAsCancelled() {
        val engine = InstantInfoEngine()
        val vm = DownloadViewModel(SavedStateHandle())
        vm.attachEngine(engine)
        vm.url = "https://www.youtube.com/watch?v=abc"
        vm.start()
        awaitPhase(vm, Phase.CHOOSING_QUALITY)

        // Back from home finishes the Activity and clears the ViewModel:
        // the waiting thread must end CANCELLED, not hang on the latch.
        val leftAt = System.currentTimeMillis()
        vm.onCleared()
        awaitPhase(vm, Phase.CANCELLED)
        assertTrue(
            "thread released promptly after leaving",
            System.currentTimeMillis() - leftAt < 5_000,
        )

        // Reopening afterwards starts cleanly: the guard was released.
        val reopened = DownloadViewModel(SavedStateHandle())
        reopened.attachEngine(engine)
        reopened.url = "https://www.youtube.com/watch?v=abc"
        reopened.start()
        awaitPhase(reopened, Phase.CHOOSING_QUALITY)
        reopened.onCleared()
        awaitPhase(reopened, Phase.CANCELLED)
    }

    @Test
    fun reopenedControllerCannotStartOverRunningOperation() {
        val engine = BlockingFetchEngine()
        val firstStates = ConcurrentLinkedQueue<DownloadUiState>()
        val first = DownloadController(
            context = null,
            engine = engine,
            workDirProvider = { Files.createTempDirectory("vh-test").toFile() },
            redirectChecker = { _, _ -> null },
            qualityChooser = { it.first() },
        ) { firstStates.add(it) }
        assertTrue(first.start("https://www.youtube.com/watch?v=first"))
        assertTrue(engine.fetchStarted.await(10, TimeUnit.SECONDS))

        // A reopened screen's fresh controller shares the process-wide
        // guard: its start is refused while the first operation runs.
        val secondStates = ConcurrentLinkedQueue<DownloadUiState>()
        val second = DownloadController(
            context = null,
            engine = engine,
            workDirProvider = { Files.createTempDirectory("vh-test").toFile() },
            redirectChecker = { _, _ -> null },
            qualityChooser = { it.first() },
        ) { secondStates.add(it) }
        assertFalse(
            "no parallel start over a running operation",
            second.start("https://www.youtube.com/watch?v=second"),
        )
        Thread.sleep(300)
        assertEquals("exactly one operation ran", 1, engine.fetchCount.get())
        assertTrue("refused start reported nothing busy", secondStates.isEmpty())

        // Once the first operation ends, the reopened controller can start.
        first.cancel()
        val deadline = System.currentTimeMillis() + 10_000
        while (firstStates.lastOrNull()?.phase != Phase.CANCELLED &&
            System.currentTimeMillis() < deadline
        ) Thread.sleep(20)
        assertEquals(Phase.CANCELLED, firstStates.lastOrNull()?.phase)

        assertTrue(second.start("https://www.youtube.com/watch?v=second"))
        val deadline2 = System.currentTimeMillis() + 10_000
        while (secondStates.lastOrNull()?.phase != Phase.FAILED &&
            System.currentTimeMillis() < deadline2
        ) Thread.sleep(20)
        assertEquals(Phase.FAILED, secondStates.lastOrNull()?.phase)
        assertEquals("second operation ran only after the first ended", 2, engine.fetchCount.get())
    }
}
