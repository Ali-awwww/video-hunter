package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression (كونان المراجع، مهمة 2613): sortDownloads ordered by
 * modifiedSec alone. Its resolution is one second and neither the
 * MediaStore query nor the fallback folder listing guarantees an input
 * order, so two downloads finished in the same second swapped places
 * between refreshes with no real change. Ties must break deterministically
 * by name, then uri, whatever order the rows arrive in.
 */
class DownloadsSortTieTest {

    @Test
    fun sameSecondDownloadsKeepOrderWhenInputReversed() {
        val items = listOf(
            DownloadedVideo("b.mp4", 200, 100, "content://media/2"),
            DownloadedVideo("a.mp4", 100, 100, "content://media/1"),
            DownloadedVideo("newer.mp4", 300, 200, "content://media/3"),
            DownloadedVideo("older.mp4", 400, 50, "content://media/4"),
        )
        val forward = sortDownloads(items)
        val reversed = sortDownloads(items.reversed())
        assertEquals(forward, reversed)
        assertEquals(
            listOf("newer.mp4", "a.mp4", "b.mp4", "older.mp4"),
            forward.map { it.name },
        )
    }

    @Test
    fun sameSecondSameNameBreaksTieByUri() {
        val items = listOf(
            DownloadedVideo("same.mp4", 100, 100, "content://media/9"),
            DownloadedVideo("same.mp4", 200, 100, "content://media/3"),
        )
        val forward = sortDownloads(items)
        val reversed = sortDownloads(items.reversed())
        assertEquals(forward, reversed)
        assertEquals(
            listOf("content://media/3", "content://media/9"),
            forward.map { it.uri },
        )
    }
}
