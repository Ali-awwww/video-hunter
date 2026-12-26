package com.abumuadh.videohunter

import androidx.lifecycle.SavedStateHandle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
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
        val fetchCount = java.util.concurrent.atomic.AtomicInteger(0)
        @Volatile var lastFetchUrl: String? = null
        @Volatile var cancelledId: String? = null
        private val release = CountDownLatch(1)

        override fun init(): Boolean = true

        override fun fetchInfo(url: String, processId: String): VideoMeta? {
            lastFetchUrl = url
            fetchCount.incrementAndGet()
            fetchStarted.countDown()
            // Slow/hung platform; cancel() releases us the way
            // destroyProcessById kills the yt-dlp process.
            release.await(10, TimeUnit.SECONDS)
            return null
        }

        override fun download(
            url: String, processId: String, workDir: File, formatSelector: String,
            onProgress: (Float, Long, String?, String) -> Unit,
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
        val vm = DownloadViewModel(SavedStateHandle())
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

    /**
     * Regression (كونان المراجع): pasting text around the link manually
     * into the field («شاهد هذا https://…») failed with «هذا الرابط غير
     * صالح» because start() only trimmed. The link alone must reach the
     * engine, and a bare link must pass through unchanged.
     */
    @Test
    fun arabicTextAroundLinkStartsWithLinkAlone() {
        val engine = BlockingEngine()
        val vm = DownloadViewModel(SavedStateHandle())
        vm.attachEngine(engine)
        vm.url = "شاهد هذا https://www.youtube.com/watch?v=abc رائع"
        vm.start()
        assertTrue(engine.fetchStarted.await(10, TimeUnit.SECONDS))
        assertEquals("https://www.youtube.com/watch?v=abc", engine.lastFetchUrl)
        assertEquals("https://www.youtube.com/watch?v=abc", vm.url)
        vm.cancel()
        awaitPhase(vm, Phase.CANCELLED)
    }

    @Test
    fun bareLinkStartsUnchanged() {
        val engine = BlockingEngine()
        val vm = DownloadViewModel(SavedStateHandle())
        vm.attachEngine(engine)
        vm.url = "https://www.youtube.com/watch?v=abc"
        vm.start()
        assertTrue(engine.fetchStarted.await(10, TimeUnit.SECONDS))
        assertEquals("https://www.youtube.com/watch?v=abc", engine.lastFetchUrl)
        vm.cancel()
        awaitPhase(vm, Phase.CANCELLED)
    }

    /**
     * Regression (كونان المراجع, مهمة 2587): an http link used to reach
     * the probe and yt-dlp as http, where the cleartext policy killed
     * the probe before any hop was checked. It is now upgraded to https
     * at entry, so the field and the engine only ever see https.
     */
    @Test
    fun httpLinkUpgradedToHttpsBeforeEngine() {
        val engine = BlockingEngine()
        val vm = DownloadViewModel(SavedStateHandle())
        vm.attachEngine(engine)
        vm.url = "http://www.youtube.com/watch?v=abc"
        vm.start()
        assertTrue(engine.fetchStarted.await(10, TimeUnit.SECONDS))
        assertEquals("https://www.youtube.com/watch?v=abc", engine.lastFetchUrl)
        assertEquals("https://www.youtube.com/watch?v=abc", vm.url)
        vm.cancel()
        awaitPhase(vm, Phase.CANCELLED)
    }

    /**
     * Regression (كونان المراجع, مهمة 2865): a non-http(s) scheme
     * surrounded by text («شاهد هذا ftp://example.com/v») showed
     * «هذا الرابط غير صالح» because start() passed the whole text to
     * validateUrl and URI threw on the spaces. The scheme token alone
     * must reach validation so the https-only message shows; a bare
     * ftp link keeps the same message.
     */
    @Test
    fun textAroundFtpLinkGivesHttpsOnlyMessage() {
        val engine = BlockingEngine()
        val vm = DownloadViewModel(SavedStateHandle())
        vm.attachEngine(engine)
        vm.url = "شاهد هذا ftp://example.com/v"
        vm.start()
        assertEquals(Phase.FAILED, vm.state.phase)
        assertEquals("يقبل التطبيق روابط https فقط.", vm.state.message)
        assertEquals(0, engine.fetchCount.get())

        val bare = DownloadViewModel(SavedStateHandle())
        bare.attachEngine(engine)
        bare.url = "ftp://example.com/v"
        bare.start()
        assertEquals(Phase.FAILED, bare.state.phase)
        assertEquals("يقبل التطبيق روابط https فقط.", bare.state.message)
        assertEquals(0, engine.fetchCount.get())
    }

    /**
     * Regression (Konan 2929): a scheme-less host
     * (www.youtube.com/watch?v=x) or any non-link text in the field
     * showed «الصق رابط الفيديو أولًا» although the field was filled.
     * A filled field with no valid link now gets the invalid-link
     * message; only a truly empty field keeps the paste-first one.
     */
    @Test
    fun filledFieldWithoutValidLinkGivesInvalidMessage() {
        val engine = BlockingEngine()
        for (input in listOf("www.youtube.com/watch?v=x", "youtube.com/watch?v=x", "شاهد هذا الفيديو")) {
            val vm = DownloadViewModel(SavedStateHandle())
            vm.attachEngine(engine)
            vm.url = input
            vm.start()
            assertEquals(Phase.FAILED, vm.state.phase)
            assertEquals("هذا الرابط غير صالح، تأكد منه وحاول مجددًا.", vm.state.message)
        }
        assertEquals(0, engine.fetchCount.get())

        val empty = DownloadViewModel(SavedStateHandle())
        empty.attachEngine(engine)
        empty.url = "   "
        empty.start()
        assertEquals(Phase.FAILED, empty.state.phase)
        assertEquals("الصق رابط الفيديو أولًا.", empty.state.message)
        assertEquals(0, engine.fetchCount.get())
    }

    @Test
    fun stateAndUrlSurviveRecreation() {
        val engine = BlockingEngine()
        val vm = DownloadViewModel(SavedStateHandle())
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

    /**
     * Regression (كونان المراجع): sharing a second link while a download
     * was running opened a second Activity (standard launchMode, no
     * onNewIntent) with its own ViewModel/controller, so a parallel
     * download could start. Now singleTask + onNewIntent route the link
     * to the same ViewModel, where onSharedUrl keeps it pending while
     * busy: exactly one operation runs, and the pending link is promoted
     * to the field once that operation ends.
     */
    @Test
    fun secondShareDuringFetchInfoKeepsSingleOperation() {
        val engine = BlockingEngine()
        val vm = DownloadViewModel(SavedStateHandle())
        vm.attachEngine(engine)
        vm.url = "https://www.youtube.com/watch?v=first"
        vm.start()
        assertTrue(engine.fetchStarted.await(10, TimeUnit.SECONDS))
        awaitPhase(vm, Phase.FETCHING_INFO)

        // Second share arrives via onNewIntent into the same screen.
        vm.onSharedUrl("https://www.tiktok.com/@x/video/2")

        assertEquals("still fetching the first link", Phase.FETCHING_INFO, vm.state.phase)
        assertEquals("field keeps the running link", "https://www.youtube.com/watch?v=first", vm.url)
        assertEquals(
            "second link waits, does not replace or start",
            "https://www.tiktok.com/@x/video/2", vm.pendingSharedUrl,
        )
        assertEquals("exactly one fetch operation", 1, engine.fetchCount.get())

        // Even an explicit start attempt while busy is a no-op.
        vm.start()
        assertEquals(1, engine.fetchCount.get())

        vm.cancel()
        awaitPhase(vm, Phase.CANCELLED)
        assertEquals(
            "pending link promoted for the next download",
            "https://www.tiktok.com/@x/video/2", vm.url,
        )
        assertEquals(null, vm.pendingSharedUrl)
        assertEquals("no second operation ever started", 1, engine.fetchCount.get())
    }

    @Test
    fun dismissPendingSharedUrlKeepsRunningOperation() {
        val engine = BlockingEngine()
        val vm = DownloadViewModel(SavedStateHandle())
        vm.attachEngine(engine)
        vm.url = "https://www.youtube.com/watch?v=first"
        vm.start()
        assertTrue(engine.fetchStarted.await(10, TimeUnit.SECONDS))
        awaitPhase(vm, Phase.FETCHING_INFO)
        vm.onSharedUrl("https://www.tiktok.com/@x/video/2")
        vm.dismissPendingSharedUrl()
        assertEquals(null, vm.pendingSharedUrl)
        assertEquals(Phase.FETCHING_INFO, vm.state.phase)
        vm.cancel()
        awaitPhase(vm, Phase.CANCELLED)
        assertEquals("dismissed link never promoted", "https://www.youtube.com/watch?v=first", vm.url)
    }

    @Test
    fun shareWhileIdleFillsFieldAtOnce() {
        val vm = DownloadViewModel(SavedStateHandle())
        vm.url = "https://old.example/video"
        vm.onSharedUrl("https://www.tiktok.com/@x/video/9")
        assertEquals("https://www.tiktok.com/@x/video/9", vm.url)
        assertEquals(null, vm.pendingSharedUrl)
    }

    /** Engine that instantly "downloads" a small file. */
    private class InstantEngine : DownloadEngine {
        override fun init(): Boolean = true
        override fun fetchInfo(url: String, processId: String): VideoMeta? = null
        override fun download(
            url: String, processId: String, workDir: File, formatSelector: String,
            onProgress: (Float, Long, String?, String) -> Unit,
        ) {
            File(workDir, "video.mp4").writeBytes(ByteArray(1024) { 1 })
            onProgress(1f, 0, null, "")
        }
        override fun cancel(processId: String) = Unit
    }

    /**
     * Regression (كونان المراجع): cancel stayed enabled during SAVING but
     * was never checked after saveToDownloads, so cancelling while a large
     * file copied still published it and showed DONE. A cancel landing
     * during/just after publishing must delete the published copy and end
     * CANCELLED, never DONE.
     */
    @Test
    fun cancelDuringSavingDeletesPublishedAndEndsCancelled() {
        val states = ConcurrentLinkedQueue<DownloadUiState>()
        val saveStarted = CountDownLatch(1)
        val releaseSave = CountDownLatch(1)
        val publishedDeleted = java.util.concurrent.atomic.AtomicBoolean(false)
        val controller = DownloadController(
            context = null,
            engine = InstantEngine(),
            saver = { _, _ ->
                saveStarted.countDown()
                // Large-file copy: user cancels while this is in flight,
                // then publishing completes anyway (the old bug's race).
                releaseSave.await(10, TimeUnit.SECONDS)
                SavedDownload("حُفظ في: التنزيلات/صائد الفيديو/video.mp4") {
                    publishedDeleted.set(true)
                }
            },
            workDirProvider = { Files.createTempDirectory("vh-test").toFile() },
            redirectChecker = { _, _ -> null },
            qualityChooser = { it.first() },
        ) { states.add(it) }

        controller.start("https://www.youtube.com/watch?v=abc")
        assertTrue(saveStarted.await(10, TimeUnit.SECONDS))
        controller.cancel()
        releaseSave.countDown()

        val deadline = System.currentTimeMillis() + 10_000
        while (states.lastOrNull()?.phase != Phase.CANCELLED &&
            System.currentTimeMillis() < deadline
        ) Thread.sleep(20)

        assertEquals(Phase.CANCELLED, states.lastOrNull()?.phase)
        assertTrue("published copy deleted on cancel", publishedDeleted.get())
        assertFalse("never reported DONE", states.any { it.phase == Phase.DONE })
    }

    /**
     * Regression (كونان المراجع): two fast taps on download launched two
     * concurrent operations. The ViewModel checked state.busy, but
     * PREPARING was only set inside the worker thread and the controller
     * had no guard, so the second start replaced processId and reset
     * cancelled; cancel then killed only the second process while the
     * first kept running and saved. Now the controller claims an atomic
     * guard and reports PREPARING synchronously before spawning the
     * thread: a double start must run exactly one operation, cancel must
     * reach that operation, and a new start after it ends must work.
     */
    @Test
    fun doubleStartRunsExactlyOneOperation() {
        val engine = BlockingEngine()
        val states = ConcurrentLinkedQueue<DownloadUiState>()
        val controller = DownloadController(
            context = null,
            engine = engine,
            workDirProvider = { Files.createTempDirectory("vh-test").toFile() },
            redirectChecker = { _, _ -> null },
            qualityChooser = { it.first() },
        ) { states.add(it) }

        // Two starts back to back, before the worker can report anything:
        // the first already reported busy synchronously, the second is
        // rejected by the controller guard.
        controller.start("https://www.youtube.com/watch?v=first")
        assertEquals(
            "busy reported synchronously, before the worker thread",
            Phase.PREPARING, states.firstOrNull()?.phase,
        )
        controller.start("https://www.youtube.com/watch?v=second")

        assertTrue(engine.fetchStarted.await(10, TimeUnit.SECONDS))
        // Give a wrongly spawned second operation time to show itself.
        Thread.sleep(300)
        assertEquals("exactly one operation ran", 1, engine.fetchCount.get())

        controller.cancel()
        val deadline = System.currentTimeMillis() + 10_000
        while (states.lastOrNull()?.phase != Phase.CANCELLED &&
            System.currentTimeMillis() < deadline
        ) Thread.sleep(20)
        assertEquals(Phase.CANCELLED, states.lastOrNull()?.phase)
        assertTrue("cancel reached the single operation", engine.cancelledId != null)
        assertEquals("still exactly one operation", 1, engine.fetchCount.get())

        // Guard released with the terminal state: a fresh start runs
        // (BlockingEngine no longer blocks, produces no file -> FAILED).
        controller.start("https://www.youtube.com/watch?v=third")
        val deadline2 = System.currentTimeMillis() + 10_000
        while (states.lastOrNull()?.phase != Phase.FAILED &&
            System.currentTimeMillis() < deadline2
        ) Thread.sleep(20)
        assertEquals(Phase.FAILED, states.lastOrNull()?.phase)
        assertEquals("new operation after terminal state", 2, engine.fetchCount.get())
    }

    @Test
    fun copyWithCancelStopsMidCopy() {
        val input = ByteArrayInputStream(ByteArray(256 * 1024) { 2 })
        val output = ByteArrayOutputStream()
        var checks = 0
        try {
            copyWithCancel(input, output) { ++checks > 2 }
            fail("expected SaveCancelledException")
        } catch (e: SaveCancelledException) {
            assertTrue("stopped before copying everything", output.size() < 256 * 1024)
        }
    }

    @Test
    fun fallbackSaveCancelPreservesPreviousSameNameFile() {
        val dir = Files.createTempDirectory("fallback-cancel").toFile()
        val srcDir = Files.createTempDirectory("fallback-src").toFile()
        try {
            val previous = File(dir, "video.mp4").apply { writeText("old-video") }
            val source = File(srcDir, "video.mp4").apply {
                writeBytes(ByteArray(256 * 1024) { 7 })
            }
            var checks = 0
            try {
                saveFallbackCopy(source, dir) { ++checks > 2 }
                fail("expected SaveCancelledException")
            } catch (e: SaveCancelledException) {
                // expected
            }
            assertEquals("previous download survives cancel", "old-video", previous.readText())
            assertEquals(
                "no temp leftovers",
                listOf("video.mp4"),
                dir.list()?.sorted(),
            )
        } finally {
            dir.deleteRecursively()
            srcDir.deleteRecursively()
        }
    }

    /**
     * Regression (كونان المراجع 3027): a successful fallback save used to
     * move with REPLACE_EXISTING over a same-name destination, silently
     * erasing the previous download. Like MediaStore it must keep both:
     * the new copy lands as «video (1).mp4» (then «video (2).mp4»), each
     * file keeping its own content.
     */
    @Test
    fun fallbackSaveKeepsBothSameNameDownloads() {
        val dir = Files.createTempDirectory("fallback-ok").toFile()
        val srcDir = Files.createTempDirectory("fallback-src-ok").toFile()
        try {
            val first = File(srcDir, "video.mp4").apply { writeText("first-video") }
            val dest1 = saveFallbackCopy(first, dir) { false }
            assertEquals("video.mp4", dest1.name)
            assertEquals("first-video", dest1.readText())

            first.writeText("second-video")
            val dest2 = saveFallbackCopy(first, dir) { false }
            assertEquals("video (1).mp4", dest2.name)
            assertEquals("second-video", dest2.readText())
            assertEquals(
                "previous download survives a same-name save",
                "first-video",
                File(dir, "video.mp4").readText(),
            )

            first.writeText("third-video")
            val dest3 = saveFallbackCopy(first, dir) { false }
            assertEquals("video (2).mp4", dest3.name)
            assertEquals("third-video", dest3.readText())
            assertEquals(
                listOf("video (1).mp4", "video (2).mp4", "video.mp4"),
                dir.list()?.sorted(),
            )
        } finally {
            dir.deleteRecursively()
            srcDir.deleteRecursively()
        }
    }

    /**
     * Regression (كونان المراجع): cancel did nothing during the redirect
     * check — runDownload only looked at the flag before and after it,
     * and the chain probed up to 10 hops at ~10s each, so a slow server
     * kept the app busy ~100s after cancel. The chain now receives the
     * cancel flag (checked before/after every hop) plus an overall
     * deadline: cancelling mid-chain must end CANCELLED promptly,
     * without probing the remaining hops.
     */
    @Test
    fun cancelDuringRedirectChainEndsCancelledWithoutRemainingHops() {
        val probes = java.util.concurrent.atomic.AtomicInteger(0)
        val states = ConcurrentLinkedQueue<DownloadUiState>()
        val controller = DownloadController(
            context = null,
            engine = InstantEngine(),
            workDirProvider = { Files.createTempDirectory("vh-test").toFile() },
            redirectChecker = { url, isCancelled ->
                checkRedirectChain(
                    url,
                    resolve = { emptyList() },
                    isCancelled = isCancelled,
                ) {
                    probes.incrementAndGet()
                    Thread.sleep(100) // slow hop
                    302 to "https://example.com/next${probes.get()}"
                }
            },
            qualityChooser = { it.first() },
        ) { states.add(it) }

        val startedAt = System.currentTimeMillis()
        controller.start("https://example.com/v")
        Thread.sleep(250) // a couple of hops in, chain still running
        controller.cancel()

        val deadline = System.currentTimeMillis() + 10_000
        while (states.lastOrNull()?.phase != Phase.CANCELLED &&
            System.currentTimeMillis() < deadline
        ) Thread.sleep(20)

        assertEquals(Phase.CANCELLED, states.lastOrNull()?.phase)
        assertTrue(
            "stopped without probing all 10 hops (probes=${probes.get()})",
            probes.get() < 10,
        )
        assertTrue(
            "ended promptly, not after the whole chain",
            System.currentTimeMillis() - startedAt < 5_000,
        )
        assertFalse("never reported DONE", states.any { it.phase == Phase.DONE })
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

    @Test
    fun parseInfoJsonFallsBackToFulltitleAndExtractor() {
        // Regression (كونان المراجع): the fallbacks were
        // `textValue()?.ifBlank { fallback }`, and textValue() is
        // null when the primary field is absent or JSON null, so
        // ifBlank never ran and fulltitle/extractor were ignored
        // in exactly the cases they exist for.
        val absent = parseInfoJson(
            """{"fulltitle":"Full Title","extractor":"generic","duration":7}"""
        )
        assertEquals("Full Title", absent?.title)
        assertEquals("generic", absent?.platform)

        val explicitNull = parseInfoJson(
            """{"title":null,"fulltitle":"Full Title",""" +
                """"extractor_key":null,"extractor":"generic"}"""
        )
        assertEquals("Full Title", explicitNull?.title)
        assertEquals("generic", explicitNull?.platform)

        val blank = parseInfoJson(
            """{"title":"  ","fulltitle":"Full Title",""" +
                """"extractor_key":"","extractor":"generic"}"""
        )
        assertEquals("Full Title", blank?.title)
        assertEquals("generic", blank?.platform)

        // A present primary still wins over the fallback.
        val both = parseInfoJson(
            """{"title":"Short","fulltitle":"Full Title",""" +
                """"extractor_key":"Youtube","extractor":"youtube"}"""
        )
        assertEquals("Short", both?.title)
        assertEquals("Youtube", both?.platform)
    }
}
