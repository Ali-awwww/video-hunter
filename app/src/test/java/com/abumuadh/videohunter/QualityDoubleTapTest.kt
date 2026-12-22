package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

/**
 * Quality rows stay enabled while the phase is CHOOSING_QUALITY, and
 * chooseQuality used to write the pick unconditionally: tapping «عالية»
 * then accidentally touching «منخفضة» before the phase moved on replaced
 * the first choice before the download thread woke and read it, so the
 * download ran at the second quality. Only the first pick may count.
 */
class QualityDoubleTapTest {

    private class RecordingEngine : DownloadEngine {
        val selector = AtomicReference<String?>(null)
        override fun init(): Boolean = true
        override fun fetchInfo(url: String, processId: String): VideoMeta? = null
        override fun download(
            url: String, processId: String, workDir: File, formatSelector: String,
            onProgress: (Float, Long, String?, String) -> Unit,
        ) {
            selector.set(formatSelector)
            onProgress(100f, 0, null, "[download] 100%")
            File(workDir, "video.mp4").writeBytes(ByteArray(1024) { 1 })
        }
        override fun cancel(processId: String) = Unit
    }

    @Test
    fun secondTapOnAnotherRowDoesNotReplaceFirstChoice() {
        val engine = RecordingEngine()
        val states = ConcurrentLinkedQueue<DownloadUiState>()
        // No qualityChooser seam: the real latch wait runs, exactly as
        // with the UI rows.
        val controller = DownloadController(
            context = null,
            engine = engine,
            saver = { _, _ -> SavedDownload("حُفظ") {} },
            workDirProvider = { Files.createTempDirectory("vh-double-tap").toFile() },
            redirectChecker = { _, _ -> null },
        ) { states.add(it) }

        assertTrue(controller.start("https://www.youtube.com/watch?v=abc"))
        val deadline = System.currentTimeMillis() + 10_000
        var choosing: DownloadUiState? = null
        while (choosing == null && System.currentTimeMillis() < deadline) {
            choosing = states.lastOrNull { it.phase == Phase.CHOOSING_QUALITY }
            if (choosing == null) Thread.sleep(20)
        }
        val options = choosing!!.qualityOptions
        assertTrue("need two distinct rows", options.size >= 2)
        val first = options.first()
        val second = options.last()
        assertTrue(first.selector != second.selector)

        // Two taps back to back, before the thread can move the phase on.
        controller.chooseQuality(first)
        controller.chooseQuality(second)

        while (states.lastOrNull()?.phase != Phase.DONE &&
            System.currentTimeMillis() < deadline
        ) Thread.sleep(20)

        assertEquals(Phase.DONE, states.lastOrNull()?.phase)
        assertEquals(
            "download must use the first tapped row",
            first.selector, engine.selector.get(),
        )
    }
}
