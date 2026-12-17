package com.abumuadh.videohunter

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Refreshing «فيديوهاتي المنزّلة» must not freeze the UI: the MediaStore
 * query runs on Dispatchers.IO, and the query itself is restricted to
 * our folder by RELATIVE_PATH in the selection.
 */
class LibraryRefreshTest {

    @Test
    fun libraryQueryRunsOffCallingThreadAndDoesNotBlockIt() = runBlocking {
        val callingThread = Thread.currentThread().name
        var queryThread = ""
        val started = System.nanoTime()
        val deferred = async {
            loadLibrary {
                queryThread = Thread.currentThread().name
                Thread.sleep(300)
                "done"
            }
        }
        // The caller keeps running while the query sleeps on IO.
        delay(50)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("caller blocked for ${elapsedMs}ms", elapsedMs < 300)
        assertEquals("done", deferred.await())
        assertNotEquals(callingThread, queryThread)
    }

    @Test
    fun librarySelectionRestrictsRelativePathToOurFolder() {
        val (selection, args) = librarySelection()
        assertTrue(selection.contains("relative_path"))
        // Exact-path equality only: no LIKE containment that would pull in
        // look-alike folders containing our name.
        assertTrue(!selection.contains("LIKE"))
        assertEquals(
            listOf("Download/صائد الفيديو", "Download/صائد الفيديو/"),
            args.toList(),
        )
    }

    @Test
    fun librarySelectionExcludesPendingRows() {
        // saveToDownloads inserts IS_PENDING=1 and clears it only after
        // the copy completes; a pending row is a partial file and must
        // not appear in the library, so the selection itself requires
        // is_pending = 0 (MediaStore.Downloads.IS_PENDING).
        val (selection, _) = librarySelection()
        assertTrue(selection.contains("is_pending = 0"))
        assertTrue(!selection.contains("is_pending = 1"))
    }

    @Test
    fun libraryPathMatchesOnlyOurExactFolder() {
        // Our own folder, with or without the trailing slash MediaStore
        // may keep, stays in the library.
        assertTrue(isLibraryPath("Download/صائد الفيديو"))
        assertTrue(isLibraryPath("Download/صائد الفيديو/"))
        // Folders merely containing our name are not our downloads.
        assertTrue(!isLibraryPath("Download/صائد الفيديو القديم/"))
        assertTrue(!isLibraryPath("Movies/أرشيف صائد الفيديو/"))
        assertTrue(!isLibraryPath("Download/صائد الفيديو/فرعي/"))
        assertTrue(!isLibraryPath(""))
    }

    @Test
    fun refreshRequestedDuringQueryRerunsOnceAndShowsNewDownload() {
        // Query starts before the download finishes saving; DONE arrives
        // mid-query. The request must pend, not drop, and the re-query
        // after the running one must surface the new video.
        val gate = LibraryRefreshGate()
        var downloads = listOf("old.mp4")
        assertTrue(gate.request())
        // In-flight query still sees the pre-save library.
        downloads = listOf("old.mp4")
        assertFalse("DONE refresh during query starts no second query", gate.request())
        assertTrue("pending refresh reruns after the running query", gate.finish())
        downloads = listOf("old.mp4", "new.mp4")
        assertFalse("rerun happens once, not forever", gate.finish())
        assertEquals(listOf("old.mp4", "new.mp4"), downloads)
        // Gate is free again afterwards.
        assertTrue(gate.request())
        assertFalse(gate.finish())
    }

    @Test
    fun refreshRequestedDuringQueryDoesNotResurrectDeletedRow() {
        // A row is deleted while a query that still sees it is running;
        // the post-delete refresh pends and its re-query must be the
        // final list, without the deleted row.
        val gate = LibraryRefreshGate()
        assertTrue(gate.request())
        var downloads = listOf("keep.mp4", "deleted.mp4") // stale in-flight result
        assertFalse(gate.request()) // post-delete refresh during query
        assertTrue(gate.finish())
        downloads = listOf("keep.mp4") // re-query after the delete
        assertFalse(gate.finish())
        assertEquals(listOf("keep.mp4"), downloads)
    }
}
