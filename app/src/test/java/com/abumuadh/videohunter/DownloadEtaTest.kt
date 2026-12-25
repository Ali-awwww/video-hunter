package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

/**
 * Regression (كونان المراجع، مهمة 2851): «المتبقي» displayed yt-dlp's
 * raw etaSeconds, which covers only the current file. A 100MiB video
 * at 50% with ETA 00:10 showed «المتبقي ٠:١٠» while 50MiB of video,
 * the whole audio file and the merge were still ahead. The displayed
 * remaining time must be measured on the total remaining bytes of
 * both files at the current speed, and hidden when that total cannot
 * be measured instead of passing the current file's ETA off as the
 * whole download's.
 */
class DownloadEtaTest {

    private val mib = 1024.0 * 1024

    @Test
    fun twoFileEtaCoversTotalRemainingBytesAtCurrentSpeed() {
        val aggregator = DownloadProgressAggregator(expectedFiles = 2)
        aggregator.onCallback(0f, "[download] Destination: /tmp/video.f137.mp4")
        // Konan's example: video 100MiB at 50%, speed 5MiB/s, raw ETA 10s.
        val midVideo = aggregator.onCallback(
            0.5f, "[download]  50.0% of  100.00MiB at 5.00MiB/s ETA 00:10", etaSeconds = 10,
        )
        // Remaining: 50MiB video + the whole audio file (8MiB here).
        val minimum = ceil((50 * mib + 8 * mib) / (5 * mib)).toLong()
        assertTrue(
            "displayed ${midVideo.etaSec}s must cover total remaining bytes (>= ${minimum}s), not raw 10s",
            midVideo.etaSec >= minimum,
        )
        assertTrue("displayed eta exceeds current-file eta", midVideo.etaSec > 10)

        aggregator.onCallback(1f, "[download] 100% of  100.00MiB in 00:20", etaSeconds = 0)
        val audioStart = aggregator.onCallback(
            0f, "[download] Destination: /tmp/video.f140.m4a", etaSeconds = -1,
        )
        // No flicker off at the file seam.
        assertTrue("eta kept across destination line", audioStart.etaSec >= 0)

        val midAudio = aggregator.onCallback(
            0.1f, "[download]  10.0% of    8.00MiB at 5.00MiB/s ETA 00:01", etaSeconds = 1,
        )
        val audioMinimum = ceil(0.9 * 8 * mib / (5 * mib)).toLong()
        assertTrue(
            "audio eta ${midAudio.etaSec}s covers its remaining bytes (>= ${audioMinimum}s)",
            midAudio.etaSec >= audioMinimum,
        )

        val merging = aggregator.onCallback(
            0f, "[Merger] Merging formats into \"/tmp/video.mp4\"", etaSeconds = -1,
        )
        assertEquals(-1L, merging.etaSec)
    }

    @Test
    fun etaDerivedFromRawEtaWhenSpeedNotInLine() {
        // No "at .../s" in the line: speed is derived from the raw ETA
        // and the current file's remaining bytes, then applied to the
        // total remaining bytes of both files.
        val aggregator = DownloadProgressAggregator(expectedFiles = 2)
        aggregator.onCallback(0f, "[download] Destination: /tmp/video.f137.mp4")
        val update = aggregator.onCallback(
            0.5f, "[download]  50.0% of  100.00MiB ETA 00:10", etaSeconds = 10,
        )
        val minimum = ceil((50 * mib + 8 * mib) / (5 * mib)).toLong()
        assertTrue(
            "derived eta ${update.etaSec}s covers total remaining (>= ${minimum}s)",
            update.etaSec >= minimum,
        )
    }

    @Test
    fun etaHiddenWhenTotalCannotBeMeasuredAndAnotherFileIsComing() {
        // No sizes reported: the total remaining bytes are unknown, so
        // the current file's raw ETA must not be shown as the whole
        // download's. On the last file the raw ETA is the remainder.
        val aggregator = DownloadProgressAggregator(expectedFiles = 2)
        aggregator.onCallback(0f, "[download] Destination: /tmp/video.f137.mp4")
        val first = aggregator.onCallback(
            0.5f, "[download]  50.0% at 5.00MiB/s ETA 00:10", etaSeconds = 10,
        )
        assertEquals(-1L, first.etaSec)
        aggregator.onCallback(1f, "[download] 100% in 00:20", etaSeconds = 0)
        aggregator.onCallback(0f, "[download] Destination: /tmp/video.f140.m4a")
        val last = aggregator.onCallback(
            0.5f, "[download]  50.0% at 5.00MiB/s ETA 00:04", etaSeconds = 4,
        )
        assertEquals(4L, last.etaSec)
    }

    @Test
    fun possibleSecondFileIsReservedInEtaButNotInBar() {
        // A merely possible second file reserves nothing in the bar
        // (single merged fallback still reaches 99%), but the ETA
        // must not promise the first file's remaining time as the
        // whole download's while an audio file may still follow.
        val aggregator = DownloadProgressAggregator(
            expectedFiles = 1, secondFilePossible = true,
        )
        aggregator.onCallback(0f, "[download] Destination: /tmp/video.mp4")
        val update = aggregator.onCallback(
            0.5f, "[download]  50.0% of  100.00MiB at 5.00MiB/s ETA 00:10", etaSeconds = 10,
        )
        assertTrue("eta ${update.etaSec}s exceeds current-file 10s", update.etaSec > 10)
        val done = aggregator.onCallback(
            1f, "[download] 100% of  100.00MiB in 00:20", etaSeconds = 0,
        )
        assertEquals(0.99f, done.progress, 0.0001f)
    }

    @Test
    fun singleFileEtaIsRemainingBytesAtCurrentSpeed() {
        val aggregator = DownloadProgressAggregator(expectedFiles = 1)
        val update = aggregator.onCallback(
            0.5f, "[download]  50.0% of   10.00MiB at 1.00MiB/s ETA 00:05", etaSeconds = 5,
        )
        assertEquals(5L, update.etaSec)
    }
}
