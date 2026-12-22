package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * cancel() destroys the engine process at press time, but yt-dlp's
 * process is registered inside YoutubeDL.execute when the download
 * actually starts. A cancel landing between the last cancelled check
 * and that registration destroyed nothing, the progress callback never
 * re-checked, and the download ran to completion only to be thrown
 * away. The fake engine below registers its process late, exactly
 * like the real one.
 */
class CancelBeforeRegistrationTest {

    private class LateRegisteringEngine : DownloadEngine {
        /** Set by the test to press cancel before registration. */
        @Volatile var beforeRegister: (() -> Unit)? = null
        val registered = AtomicBoolean(false)
        val cancelCalls = AtomicInteger(0)
        /** Cancels that arrived while a process was registered. */
        val effectiveCancels = AtomicInteger(0)
        @Volatile var completedDownload = false

        override fun init(): Boolean = true

        override fun fetchInfo(url: String, processId: String): VideoMeta? = null

        override fun download(
            url: String, processId: String, workDir: File, formatSelector: String,
            onProgress: (Float, Long, String?, String) -> Unit,
        ) {
            // The user cancels in the gap: no process registered yet,
            // so the destroy at press time hits nothing.
            beforeRegister?.invoke()
            // Registration happens here, inside execute, then progress.
            registered.set(true)
            onProgress(10f, 5, null, "[download] 10%")
            if (effectiveCancels.get() > 0) {
                // Destroyed at first progress: abort like yt-dlp does.
                return
            }
            // Nobody stopped us: download runs to the end and writes
            // the file, which the controller would then save.
            File(workDir, "video.mp4").writeBytes(ByteArray(1024) { 1 })
            completedDownload = true
        }

        override fun cancel(processId: String) {
            cancelCalls.incrementAndGet()
            if (registered.get()) effectiveCancels.incrementAndGet()
        }
    }

    @Test
    fun cancelBeforeRegistrationStopsAtFirstProgressAndNeverSaves() {
        val engine = LateRegisteringEngine()
        val states = ConcurrentLinkedQueue<DownloadUiState>()
        val saverCalled = AtomicBoolean(false)
        lateinit var controller: DownloadController
        controller = DownloadController(
            context = null,
            engine = engine,
            saver = { _, _ ->
                saverCalled.set(true)
                SavedDownload("حُفظ") {}
            },
            workDirProvider = { Files.createTempDirectory("vh-cancel").toFile() },
            redirectChecker = { _, _ -> null },
            qualityChooser = { it.first() },
        ) { states.add(it) }
        engine.beforeRegister = { controller.cancel() }

        assertTrue(controller.start("https://www.youtube.com/watch?v=abc"))
        val deadline = System.currentTimeMillis() + 10_000
        while (states.lastOrNull()?.phase != Phase.CANCELLED &&
            System.currentTimeMillis() < deadline
        ) Thread.sleep(20)

        assertEquals(Phase.CANCELLED, states.lastOrNull()?.phase)
        // Press-time cancel (ineffective, pre-registration) plus the
        // re-cancel at first progress (effective).
        assertEquals(2, engine.cancelCalls.get())
        assertEquals(1, engine.effectiveCancels.get())
        assertFalse("download must not run to completion", engine.completedDownload)
        assertFalse("SAVING must never be reached", states.any { it.phase == Phase.SAVING })
        assertFalse(saverCalled.get())
    }
}
