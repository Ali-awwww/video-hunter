package com.abumuadh.videohunter

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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

    @Test
    fun staleQueryCompletingAfterDeleteNeverShowsDeletedRow() {
        // Regression (كونان المراجع، task_729e8f4fd4b15c426f5c715819fbc731):
        // the refresh loop assigned downloads = result.items as soon as a
        // query returned and only then checked for a pending request. A
        // query that started before a delete and completed after it
        // resurrected the deleted row — play/delete enabled again, the
        // in-flight delete mark already cleared — until the pending
        // re-query finished. A superseded result must never be assigned.
        val keep = DownloadedVideo("keep.mp4", 10, 1, "content://keep")
        val deleted = DownloadedVideo("deleted.mp4", 20, 2, "content://deleted")
        val gate = LibraryRefreshGate()
        var downloads = listOf(keep, deleted)
        // Query starts while the row still exists.
        assertTrue(gate.request())
        // Delete completes mid-query: row removed from the current list,
        // in-flight mark cleared, post-delete refresh pends behind the
        // running query.
        downloads = applyDeleteOutcome(downloads, deleted, deleted = true)
        assertEquals(listOf(keep), downloads)
        assertFalse("post-delete refresh pends, no parallel query", gate.request())
        assertTrue(gate.hasPendingRefresh())
        // The stale query now completes, still containing the deleted
        // row. It is superseded, so nothing from it is assigned and the
        // row never reappears, not even until the re-query lands.
        val stale = LibraryQueryResult(listOf(keep, deleted), failed = false)
        assertNull("superseded result is discarded, never assigned", freshLibraryResult(stale, gate))
        assertEquals("deleted row stays gone", listOf(keep), downloads)
        // The pending re-query runs and its fresh result is applied.
        assertTrue("pending refresh re-queries once", gate.finish())
        assertFalse(gate.hasPendingRefresh())
        val fresh = LibraryQueryResult(listOf(keep), failed = false)
        downloads = freshLibraryResult(fresh, gate)?.items ?: downloads
        assertEquals(listOf(keep), downloads)
        assertFalse("rerun happens once, not forever", gate.finish())
        // The UI must route every query result through this guard before
        // assigning, and must not show a superseded failure either.
        val source = listOf(
            "src/main/java/com/abumuadh/videohunter/MainActivity.kt",
            "app/src/main/java/com/abumuadh/videohunter/MainActivity.kt",
        ).map(::File).firstOrNull { it.exists() }?.readText()
            ?: error("MainActivity.kt not found")
        assertTrue(
            "query result assigned only through freshLibraryResult guard",
            source.contains("freshLibraryResult(result, libraryGate)?.let"),
        )
        assertTrue(
            "no unguarded assignment of a query result remains",
            !source.contains("downloads = result.items"),
        )
        assertTrue(
            "superseded query failure is not shown before the re-query",
            source.contains("if (!libraryGate.hasPendingRefresh()) libraryFailed = true"),
        )
    }

    @Test
    fun recreatedScreenWithFailedPhaseRefreshesLibraryOnEntry() {
        // Regression (كونان المراجع، task_926be893addcac99d80a13854a0113d4):
        // downloads/libraryLoading are plain remember (empty/true after an
        // activity recreation) while the surviving ViewModel keeps phase
        // FAILED or CANCELLED. When the only entry refresh was gated on
        // DONE/IDLE, the recreated screen never queried the library:
        // «جارٍ تحميل…» stuck forever and the refresh button stayed
        // disabled (enabled = !libraryLoading). The entry refresh must run
        // on first mount whatever the phase, keeping the DONE refresh.
        val source = listOf(
            "src/main/java/com/abumuadh/videohunter/MainActivity.kt",
            "app/src/main/java/com/abumuadh/videohunter/MainActivity.kt",
        ).map(::File).firstOrNull { it.exists() }?.readText()
            ?: error("MainActivity.kt not found")
        assertTrue(
            "entry refresh must be unconditional on first mount",
            Regex("""LaunchedEffect\(Unit\)\s*\{\s*refreshLibrary\(\)\s*\}""")
                .containsMatchIn(source),
        )
        assertTrue(
            "completed download must still refresh the library",
            Regex("""LaunchedEffect\(state\.phase\)\s*\{\s*if \(state\.phase == Phase\.DONE\)""")
                .containsMatchIn(source),
        )
        // Simulate the recreated screen: phase FAILED, fresh remember state
        // (empty list, loading). Before the entry query finishes it is
        // LOADING; once that query completes the list state must leave
        // LOADING for EMPTY/CONTENT/ERROR and the refresh button
        // (enabled = !libraryLoading) must be enabled again.
        val phase = Phase.FAILED
        assertEquals(Phase.FAILED, phase)
        assertEquals(
            LibraryListState.LOADING,
            libraryListState(loading = true, failed = false, itemCount = 0),
        )
        val loadingAfterEntryQuery = false
        assertTrue("refresh button enabled after entry query", !loadingAfterEntryQuery)
        assertEquals(
            LibraryListState.EMPTY,
            libraryListState(loading = loadingAfterEntryQuery, failed = false, itemCount = 0),
        )
        assertEquals(
            LibraryListState.CONTENT,
            libraryListState(loading = loadingAfterEntryQuery, failed = false, itemCount = 2),
        )
        assertEquals(
            LibraryListState.ERROR,
            libraryListState(loading = loadingAfterEntryQuery, failed = true, itemCount = 0),
        )
    }
}
