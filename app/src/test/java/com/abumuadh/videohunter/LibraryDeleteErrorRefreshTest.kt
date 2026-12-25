package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression (كونان المراجع، task_6aefad18eacaa2f5db3cc579b8b39060):
 * a failed library delete showed «تعذّر حذف… حدّث القائمة وحاول
 * مجددًا», but refreshing the list never cleared that message — it
 * stayed under the refreshed list asking for another refresh, even
 * when the row was gone. A manual refresh must clear it; before any
 * refresh it stays, and automatic refreshes (entry, DONE, and the
 * one right after the delete completes) must not erase it before
 * the user sees it.
 */
class LibraryDeleteErrorRefreshTest {

    private val failure = "تعذّر حذف «تالف.mp4». حدّث القائمة وحاول مجددًا."

    @Test
    fun deleteErrorStaysBeforeAnyRefresh() {
        // Set by the failed delete and untouched until a refresh:
        // nothing clears it on its own.
        var deleteError: String? = failure
        assertEquals(failure, deleteError)
        // Automatic refreshes keep it — above all the post-delete
        // refresh that runs immediately after the failure is set.
        deleteError = deleteErrorAfterLibraryRefresh(deleteError, manual = false)
        assertEquals(failure, deleteError)
    }

    @Test
    fun manualRefreshClearsDeleteError() {
        // The user follows the message's instruction and taps refresh:
        // the message is gone from the refreshed list.
        assertNull(deleteErrorAfterLibraryRefresh(failure, manual = true))
        // Clearing when there is no message is a no-op, not an error.
        assertNull(deleteErrorAfterLibraryRefresh(null, manual = true))
        assertNull(deleteErrorAfterLibraryRefresh(null, manual = false))
    }

    @Test
    fun manualButtonsRefreshAsManualAndAutomaticOnesDoNot() {
        val source = listOf(
            "src/main/java/com/abumuadh/videohunter/MainActivity.kt",
            "app/src/main/java/com/abumuadh/videohunter/MainActivity.kt",
        ).map(::File).firstOrNull { it.exists() }?.readText()
            ?: error("MainActivity.kt not found")
        // «تحديث» plus both «إعادة المحاولة» buttons are manual.
        assertEquals(
            3,
            Regex("""onClick = \{ refreshLibrary\(manual = true\) \}""")
                .findAll(source).count(),
        )
        // Entry, DONE and post-delete refreshes stay automatic, so a
        // just-set delete failure is never erased unseen.
        assertTrue(
            "entry refresh stays automatic",
            Regex("""LaunchedEffect\(Unit\)\s*\{\s*refreshLibrary\(\)\s*\}""")
                .containsMatchIn(source),
        )
        assertTrue(
            "refresh clears the message only through the manual guard",
            source.contains("deleteError = deleteErrorAfterLibraryRefresh(deleteError, manual)"),
        )
    }
}
