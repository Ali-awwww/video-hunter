package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression (كونان المراجع): a `bv*+ba` download is two files, and each
 * yt-dlp progress callback reports only the current file's percentage.
 * Written to the UI as-is, the bar reached ~100% at the end of the video
 * file, dropped near zero when the audio file started, then sat at
 * "جارٍ التنزيل ٪100" through the FFmpeg merge with no label. The
 * aggregator must produce one total, monotonic progress with a named
 * stage (video file, audio file, merging) that never goes backwards.
 */
class DownloadProgressTest {

    private fun assertMonotonic(updates: List<DownloadProgressAggregator.Update>) {
        for ((previous, current) in updates.zipWithNext()) {
            assertTrue(
                "progress must never drop: ${previous.progress} -> ${current.progress}",
                current.progress >= previous.progress,
            )
        }
    }

    @Test
    fun twoFileDownloadProgressNeverDropsAndNamesStages() {
        val aggregator = DownloadProgressAggregator(expectedFiles = 2)
        val updates = listOf(
            aggregator.onCallback(0f, "[download] Destination: /tmp/video.f137.mp4"),
            aggregator.onCallback(0.5f, "[download]  50.0% of  100.00MiB at 5.00MiB/s ETA 00:10"),
            aggregator.onCallback(1f, "[download] 100% of  100.00MiB in 00:20"),
            aggregator.onCallback(0f, "[download] Destination: /tmp/video.f140.m4a"),
            aggregator.onCallback(0.1f, "[download]  10.0% of    8.00MiB at 5.00MiB/s ETA 00:01"),
            aggregator.onCallback(1f, "[download] 100% of    8.00MiB in 00:02"),
            aggregator.onCallback(0f, "[Merger] Merging formats into \"/tmp/video.mp4\""),
        )

        assertMonotonic(updates)
        // The video file alone must not claim the whole bar, and the audio
        // file starting must not drop it back near zero.
        assertTrue("video end below total", updates[2].progress < 0.99f)
        assertTrue("audio start keeps progress", updates[4].progress > 0.8f)
        assertEquals(DownloadStage.VIDEO, updates[1].stage)
        assertEquals(DownloadStage.AUDIO, updates[4].stage)
        assertEquals(DownloadStage.MERGING, updates[6].stage)
        assertEquals(0.99f, updates[6].progress, 0.0001f)
    }

    @Test
    fun progressWithoutSizesStillNeverDrops() {
        // Some extractors report no total size and no Destination line:
        // a sharp drop after a near-complete file is the next file.
        val aggregator = DownloadProgressAggregator(expectedFiles = 2)
        val updates = listOf(
            aggregator.onCallback(0.9f, "[download]  90.0%"),
            aggregator.onCallback(1f, "[download] 100%"),
            aggregator.onCallback(0.05f, "[download]   5.0%"),
            aggregator.onCallback(0.5f, "[download]  50.0%"),
            aggregator.onCallback(1f, "[download] 100%"),
        )

        assertMonotonic(updates)
        assertEquals(DownloadStage.VIDEO, updates[0].stage)
        assertEquals(DownloadStage.AUDIO, updates[2].stage)
        assertEquals(0.99f, updates[4].progress, 0.0001f)
    }

    @Test
    fun singleFileAndAudioOnlyStages() {
        val single = DownloadProgressAggregator(expectedFiles = 1)
        val singleUpdates = listOf(
            single.onCallback(0.5f, "[download]  50.0% of   10.00MiB"),
            single.onCallback(1f, "[download] 100% of   10.00MiB"),
        )
        assertMonotonic(singleUpdates)
        assertEquals(DownloadStage.DOWNLOADING, singleUpdates[0].stage)
        // 100% belongs to the saving phase; downloading caps at 99%.
        assertEquals(0.99f, singleUpdates[1].progress, 0.0001f)

        val audioOnly = DownloadProgressAggregator(expectedFiles = 1, audioOnly = true)
        assertEquals(DownloadStage.AUDIO, audioOnly.initialStage())
        assertEquals(
            DownloadStage.AUDIO,
            audioOnly.onCallback(0.5f, "[download]  50.0% of    8.00MiB").stage,
        )
    }

    @Test
    fun mergedOnlyFormatsPlanOneFileReaching99WithGenericStage() {
        // Regression (كونان المراجع): with no separate audio format the
        // `bv*+ba/b` and `bv*caps+ba/bcaps` selectors fall back to one
        // merged `b` file, but the file count came from '+' alone, so
        // progress froze at 90.9% with sizes (50% without) under the
        // «جارٍ تنزيل الفيديو» stage although the only file had finished.
        val mergedOnly = VideoMeta(
            "t", "p", 60,
            listOf(
                FormatInfo(height = 720, width = 1280, sizeBytes = 20_000_000, hasVideo = true, hasAudio = true, ext = "mp4"),
                FormatInfo(height = 360, width = 640, sizeBytes = 8_000_000, hasVideo = true, hasAudio = true, ext = "mp4"),
            ),
        )
        val options = buildQualityOptions(mergedOnly)
        assertEquals(listOf("bv*+ba/b", "bv*[width<=1280][height<=720]+ba/b[width<=1280][height<=720]"),
            options.take(2).map { it.selector })
        for (option in options) {
            assertEquals(
                "merged-only pick ${option.label} assumes one file",
                1,
                option.expectedFiles,
            )
            assertTrue(
                "merged-only pick ${option.label} keeps the fallback possible",
                option.secondFilePossible,
            )
        }

        val chosen = options.first()
        val withSizes = DownloadProgressAggregator(
            expectedFiles = chosen.expectedFiles,
            secondFilePossible = chosen.secondFilePossible,
        )
        val sizedUpdates = listOf(
            withSizes.onCallback(0f, "[download] Destination: /tmp/video.mp4"),
            withSizes.onCallback(0.5f, "[download]  50.0% of   10.00MiB"),
            withSizes.onCallback(1f, "[download] 100% of   10.00MiB"),
        )
        assertMonotonic(sizedUpdates)
        assertEquals(DownloadStage.DOWNLOADING, sizedUpdates[1].stage)
        assertEquals(0.99f, sizedUpdates[2].progress, 0.0001f)
        assertEquals(DownloadStage.DOWNLOADING, sizedUpdates[2].stage)

        // Without reported sizes the same single file must not stop at 50%.
        val withoutSizes = DownloadProgressAggregator(
            expectedFiles = chosen.expectedFiles,
            secondFilePossible = chosen.secondFilePossible,
        )
        val unsizedUpdates = listOf(
            withoutSizes.onCallback(0.5f, "[download]  50.0%"),
            withoutSizes.onCallback(1f, "[download] 100%"),
        )
        assertMonotonic(unsizedUpdates)
        assertEquals(DownloadStage.DOWNLOADING, unsizedUpdates[1].stage)
        assertEquals(0.99f, unsizedUpdates[1].progress, 0.0001f)
    }

    @Test
    fun unknownFormatsReserveNothingUntilSecondFileAppears() {
        // Info failed / formats unknown: the '+' selector may still fall
        // back to one merged file, so nothing is reserved for a second
        // file and the stage stays generic until one actually appears.
        val best = buildQualityOptions(null).first()
        assertEquals(1, best.expectedFiles)
        assertTrue(best.secondFilePossible)

        val single = DownloadProgressAggregator(
            expectedFiles = best.expectedFiles,
            secondFilePossible = best.secondFilePossible,
        )
        assertEquals(DownloadStage.DOWNLOADING, single.initialStage())
        val singleUpdates = listOf(
            single.onCallback(0f, "[download] Destination: /tmp/video.mp4"),
            single.onCallback(1f, "[download] 100% of   10.00MiB"),
        )
        assertMonotonic(singleUpdates)
        assertEquals(0.99f, singleUpdates[1].progress, 0.0001f)
        assertEquals(DownloadStage.DOWNLOADING, singleUpdates[1].stage)

        // If the second file does appear after all, progress stays
        // monotonic (peak clamp) and the stage names the audio file.
        val twoFiles = DownloadProgressAggregator(
            expectedFiles = best.expectedFiles,
            secondFilePossible = best.secondFilePossible,
        )
        val twoFileUpdates = listOf(
            twoFiles.onCallback(0f, "[download] Destination: /tmp/video.f137.mp4"),
            twoFiles.onCallback(1f, "[download] 100% of  100.00MiB"),
            twoFiles.onCallback(0f, "[download] Destination: /tmp/video.f140.m4a"),
            twoFiles.onCallback(0.5f, "[download]  50.0% of    8.00MiB"),
            twoFiles.onCallback(1f, "[download] 100% of    8.00MiB"),
            twoFiles.onCallback(0f, "[Merger] Merging formats into \"/tmp/video.mp4\""),
        )
        assertMonotonic(twoFileUpdates)
        assertEquals(DownloadStage.DOWNLOADING, twoFileUpdates[1].stage)
        assertEquals(DownloadStage.AUDIO, twoFileUpdates[3].stage)
        assertEquals(DownloadStage.MERGING, twoFileUpdates[5].stage)
        assertEquals(0.99f, twoFileUpdates[5].progress, 0.0001f)
    }

    @Test
    fun separateAudioFormatsPlanTwoCertainFiles() {
        // A video format plus a separate audio format really is two
        // files: the reservation and the video stage stay, and the
        // two-file progress remains monotonic.
        val split = VideoMeta(
            "t", "p", 60,
            listOf(
                FormatInfo(height = 1080, width = 1920, sizeBytes = 50_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(sizeBytes = 3_000_000, hasVideo = false, hasAudio = true, ext = "m4a"),
            ),
        )
        val options = buildQualityOptions(split)
        for (option in options.filter { '+' in it.selector }) {
            assertEquals(
                "split pick ${option.label} is two certain files",
                2,
                option.expectedFiles,
            )
            assertTrue(
                "split pick ${option.label} has no fallback uncertainty",
                !option.secondFilePossible,
            )
        }
        assertEquals(1, options.last().expectedFiles)
        assertTrue(!options.last().secondFilePossible)

        val chosen = options.first()
        val aggregator = DownloadProgressAggregator(
            expectedFiles = chosen.expectedFiles,
            secondFilePossible = chosen.secondFilePossible,
        )
        val updates = listOf(
            aggregator.onCallback(0f, "[download] Destination: /tmp/video.f137.mp4"),
            aggregator.onCallback(1f, "[download] 100% of  100.00MiB"),
            aggregator.onCallback(0f, "[download] Destination: /tmp/video.f140.m4a"),
            aggregator.onCallback(1f, "[download] 100% of    8.00MiB"),
        )
        assertMonotonic(updates)
        assertEquals(DownloadStage.VIDEO, updates[1].stage)
        assertTrue("video end below total", updates[1].progress < 0.99f)
        assertEquals(DownloadStage.AUDIO, updates[3].stage)
        assertEquals(0.99f, updates[3].progress, 0.0001f)
    }

    @Test
    fun firstFileWithoutTotalDoesNotHoldBarAt91WhenSecondReportsTotal() {
        // Regression (كونان المراجع): the unseen-file reserve was
        // maxFiles - fileTotals.size, so when the first (video) file
        // never reported its total and the second (audio) file did,
        // one phantom unseen file kept its 10% reserve and the bar
        // sat at ~91% until the merge although both files had been
        // seen and finished. Unseen must count destinations seen
        // (fileIndex), not totals reported.
        val aggregator = DownloadProgressAggregator(expectedFiles = 2)
        val updates = listOf(
            aggregator.onCallback(0f, "[download] Destination: /tmp/video.f137.mp4"),
            // No total size on the first file's lines at all.
            aggregator.onCallback(0.5f, "[download]  50.0% at 5.00MiB/s ETA 00:10"),
            aggregator.onCallback(1f, "[download] 100% in 00:20"),
            aggregator.onCallback(0f, "[download] Destination: /tmp/video.f140.m4a"),
            aggregator.onCallback(0.5f, "[download]  50.0% of    8.00MiB at 5.00MiB/s ETA 00:01"),
            aggregator.onCallback(1f, "[download] 100% of    8.00MiB in 00:02"),
        )

        assertMonotonic(updates)
        // The first file alone still must not claim the whole bar.
        assertTrue("first file end below total", updates[2].progress < 0.99f)
        assertEquals(DownloadStage.AUDIO, updates[5].stage)
        // Both files seen and finished: 99% before any merge line.
        assertEquals(0.99f, updates[5].progress, 0.0001f)
    }

    @Test
    fun firstFileWithoutTotalBarAdvancesDuringSecondFile() {
        // Regression (كونان المراجع): the estimate reserve covered only
        // the current file, so a first file that never reported its
        // total was credited nothing once the second file reported
        // one: compute() read just the audio's raw progress and the
        // peak clamp froze the bar at 50% through the audio's first
        // half, then jumped. A completed unsized file now gets an
        // estimate credited in full.
        val aggregator = DownloadProgressAggregator(expectedFiles = 2)
        val updates = listOf(
            aggregator.onCallback(0f, "[download] Destination: /tmp/video.f137.mp4"),
            // No total size on the first file's lines at all.
            aggregator.onCallback(0.5f, "[download]  50.0% at 5.00MiB/s ETA 00:10"),
            aggregator.onCallback(1f, "[download] 100% in 00:20"),
            aggregator.onCallback(0f, "[download] Destination: /tmp/video.f140.m4a"),
            aggregator.onCallback(0.1f, "[download]  10.0% of    8.00MiB at 5.00MiB/s ETA 00:01"),
            aggregator.onCallback(0.3f, "[download]  30.0% of    8.00MiB at 5.00MiB/s ETA 00:01"),
            aggregator.onCallback(0.5f, "[download]  50.0% of    8.00MiB at 5.00MiB/s ETA 00:01"),
            aggregator.onCallback(0.9f, "[download]  90.0% of    8.00MiB at 5.00MiB/s ETA 00:01"),
            aggregator.onCallback(1f, "[download] 100% of    8.00MiB in 00:02"),
        )

        assertMonotonic(updates)
        assertEquals(0.50f, updates[2].progress, 0.0001f)
        // Already past the first file's peak early in the audio, and
        // moving at every step instead of frozen at 50%.
        assertTrue("audio 10% past 50%", updates[4].progress > 0.50f)
        assertTrue("bar moves at audio 30%", updates[5].progress > updates[4].progress)
        assertTrue("bar moves at audio 50%", updates[6].progress > updates[5].progress)
        // The 99% cap is reached only at the very end.
        assertTrue("audio 90% below 99%", updates[7].progress < 0.99f)
        assertEquals(0.99f, updates[8].progress, 0.0001f)
    }

    @Test
    fun secondFileWithoutTotalDoesNotJumpTo99AtItsStart() {
        // Regression (كونان المراجع): the video file reported its total
        // but the audio file never did. The denominator was the finished
        // video alone and the numerator already complete, so the first
        // audio line read 99% and the peak clamp held it there for the
        // whole audio download. A seen file without a total now gets the
        // same ~tenth reserve an unseen file gets, credited by its own
        // raw progress.
        val aggregator = DownloadProgressAggregator(expectedFiles = 2)
        val updates = listOf(
            aggregator.onCallback(0f, "[download] Destination: /tmp/video.f137.mp4"),
            aggregator.onCallback(0.5f, "[download]  50.0% of  100.00MiB at 5.00MiB/s ETA 00:10"),
            aggregator.onCallback(1f, "[download] 100% of  100.00MiB in 00:20"),
            aggregator.onCallback(0f, "[download] Destination: /tmp/video.f140.m4a"),
            // No total size on the audio file's lines at all.
            aggregator.onCallback(0.1f, "[download]  10.0% at 1.00MiB/s ETA 00:08"),
            aggregator.onCallback(0.5f, "[download]  50.0% at 1.00MiB/s ETA 00:04"),
            aggregator.onCallback(1f, "[download] 100% in 00:08"),
        )

        assertMonotonic(updates)
        assertEquals(DownloadStage.AUDIO, updates[4].stage)
        // Early and mid audio: still moving, nowhere near the 99% cap.
        assertTrue("audio start below 99%", updates[4].progress < 0.95f)
        assertTrue("audio mid below 99%", updates[5].progress < 0.99f)
        assertTrue("bar moves during audio", updates[5].progress > updates[4].progress)
        // Only at the very end of the audio does it reach the cap.
        assertEquals(0.99f, updates[6].progress, 0.0001f)
    }

    @Test
    fun retryOfSameFileDoesNotAdvanceStageOrDropProgress() {
        val aggregator = DownloadProgressAggregator(expectedFiles = 2)
        val updates = listOf(
            aggregator.onCallback(0f, "[download] Destination: /tmp/video.f137.mp4"),
            aggregator.onCallback(0.6f, "[download]  60.0% of  100.00MiB"),
            // Retry/resume of the same destination, progress restarts lower.
            aggregator.onCallback(0f, "[download] Destination: /tmp/video.f137.mp4"),
            aggregator.onCallback(0.2f, "[download]  20.0% of  100.00MiB"),
        )

        assertMonotonic(updates)
        assertEquals(DownloadStage.VIDEO, updates[3].stage)
    }
}
