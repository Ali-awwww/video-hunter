package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The library list area distinguishes loading, query failure, and a
 * truly empty library: opening the app with a full library must not
 * flash «لا فيديوهات منزّلة بعد» while the query runs, and a failed
 * query must show an error, not an empty library.
 */
class LibraryStateTest {

    private fun video(name: String) = DownloadedVideo(name, 100, 1, "content://x/$name")

    @Test
    fun emptyListWhileLoadingIsLoadingNotEmpty() {
        assertEquals(
            LibraryListState.LOADING,
            libraryListState(loading = true, failed = false, itemCount = 0),
        )
    }

    @Test
    fun emptyListAfterFailedQueryIsErrorNotEmpty() {
        assertEquals(
            LibraryListState.ERROR,
            libraryListState(loading = false, failed = true, itemCount = 0),
        )
    }

    @Test
    fun emptyListAfterSuccessfulQueryIsTrulyEmpty() {
        assertEquals(
            LibraryListState.EMPTY,
            libraryListState(loading = false, failed = false, itemCount = 0),
        )
    }

    @Test
    fun rowsOnScreenStayDuringRefreshAndPartialFailure() {
        assertEquals(
            LibraryListState.CONTENT,
            libraryListState(loading = true, failed = false, itemCount = 3),
        )
        assertEquals(
            LibraryListState.CONTENT,
            libraryListState(loading = false, failed = true, itemCount = 3),
        )
    }

    @Test
    fun bothSourcesFailingIsAFailedEmptyResult() {
        val result = combineLibraryResults(
            Result.failure(RuntimeException("MediaStore")),
            Result.failure(RuntimeException("fallback")),
        )
        assertTrue(result.failed)
        assertTrue(result.items.isEmpty())
        assertEquals(
            LibraryListState.ERROR,
            libraryListState(loading = false, failed = result.failed, itemCount = result.items.size),
        )
    }

    @Test
    fun oneSourceFailingKeepsRowsAndMarksFailure() {
        val result = combineLibraryResults(
            Result.failure(RuntimeException("MediaStore")),
            Result.success(listOf(video("a.mp4"))),
        )
        assertTrue(result.failed)
        assertEquals(listOf("a.mp4"), result.items.map { it.name })
    }

    @Test
    fun bothSourcesSucceedingEmptyIsNotAFailure() {
        val result = combineLibraryResults(
            Result.success(emptyList()),
            Result.success(emptyList()),
        )
        assertFalse(result.failed)
        assertTrue(result.items.isEmpty())
    }
}
