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
