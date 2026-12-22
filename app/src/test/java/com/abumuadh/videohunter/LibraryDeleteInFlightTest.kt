package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A confirmed delete runs on IO while its row stays on screen. Without
 * an in-flight state the row's play/delete stayed enabled: a second
 * confirm deleted an already-gone file, got false, and showed
 * «تعذّر حذف» although the first delete succeeded; two concurrent
 * deletes each filtered the list captured at confirm time, so the
 * later assignment resurrected the row the earlier one removed; and
 * play opened the player on a file being deleted. These tests drive
 * the same pure state transitions the UI uses.
 */
class LibraryDeleteInFlightTest {

    private fun row(name: String, id: Int) = DownloadedVideo(
        name = name, sizeBytes = 100, modifiedSec = id.toLong(),
        uri = "content://media/external/downloads/$id",
    )

    private val a = row("أ.mp4", 1)
    private val b = row("ب.mp4", 2)
    private val c = row("ج.mp4", 3)

    @Test
    fun secondConfirmForSameRowIsRefusedAndShowsNoFalseError() {
        var deleting = emptySet<String>()
        var downloads = listOf(a, b)
        var deleterCalls = 0
        var deleteError: String? = null

        // Mirrors the confirm handler: only a non-null begin deletes.
        fun confirm(video: DownloadedVideo) {
            val started = beginLibraryDelete(deleting, video.uri) ?: return
            deleting = started
            deleterCalls++
            val deleted = true // file deleted on IO
            downloads = applyDeleteOutcome(downloads, video, deleted)
            if (!deleted) deleteError = "تعذّر حذف"
            deleting = finishLibraryDelete(deleting, video.uri)
        }

        // First confirm starts; while it is in flight the row is marked.
        val started = beginLibraryDelete(deleting, a.uri)
        assertEquals(setOf(a.uri), started)
        deleting = started!!
        // Second confirm for the same row during the first: refused.
        assertNull(beginLibraryDelete(deleting, a.uri))
        // First delete completes successfully.
        deleterCalls++
        downloads = applyDeleteOutcome(downloads, a, deleted = true)
        deleting = finishLibraryDelete(deleting, a.uri)

        assertEquals(1, deleterCalls)
        assertEquals(listOf(b), downloads)
        assertNull(deleteError)
        assertTrue(deleting.isEmpty())
        // After completion the uri may be begun again (row is gone, but
        // the mark must not stick and block a future same-uri row).
        assertEquals(setOf(a.uri), beginLibraryDelete(deleting, a.uri))
        confirm(b)
        assertEquals(emptyList<DownloadedVideo>(), downloads)
        assertNull(deleteError)
    }

    @Test
    fun concurrentDeletesDoNotResurrectEachOthersRows() {
        var deleting = emptySet<String>()
        var downloads = listOf(a, b, c)

        // Both confirms happen before either delete completes.
        deleting = beginLibraryDelete(deleting, a.uri)!!
        deleting = beginLibraryDelete(deleting, b.uri)!!
        assertEquals(setOf(a.uri, b.uri), deleting)

        // Completions apply to the current list, in either order.
        downloads = applyDeleteOutcome(downloads, a, deleted = true)
        deleting = finishLibraryDelete(deleting, a.uri)
        assertEquals(listOf(b, c), downloads)
        downloads = applyDeleteOutcome(downloads, b, deleted = true)
        deleting = finishLibraryDelete(deleting, b.uri)
        assertEquals(listOf(c), downloads)
        assertTrue(deleting.isEmpty())
    }

    @Test
    fun failedDeleteKeepsRowAndClearsInFlightMark() {
        var deleting = beginLibraryDelete(emptySet(), a.uri)!!
        val downloads = applyDeleteOutcome(listOf(a, b), a, deleted = false)
        deleting = finishLibraryDelete(deleting, a.uri)
        assertEquals(listOf(a, b), downloads)
        assertTrue(deleting.isEmpty())
        // The row can be retried after a failure.
        assertEquals(setOf(a.uri), beginLibraryDelete(deleting, a.uri))
    }
}
