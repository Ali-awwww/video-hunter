package com.abumuadh.videohunter

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression (كونان المراجع): a shared link was lost on process-death
 * restore. onCreate applied extractSharedUrl only when savedInstanceState
 * was null, and the ViewModel's url was plain in-memory state, so after
 * the process was killed the screen came back with the original intent,
 * a non-null saved state and an empty field. The link now lives in the
 * SavedStateHandle: a restore brings back exactly what the field held,
 * and the creating intent is not re-applied over it.
 */
class SharedUrlRestoreTest {

    /** What the framework hands a recreated ViewModel after process death. */
    private fun restoredHandle(handle: SavedStateHandle): SavedStateHandle =
        SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) })

    @Test
    fun sharedLinkSurvivesProcessDeathRestore() {
        val handle = SavedStateHandle()
        val vm = DownloadViewModel(handle)
        vm.onCreateSharedUrl("https://example.com/watch?v=1", restored = false)
        assertEquals("https://example.com/watch?v=1", vm.url)

        // Process death: new ViewModel, restored handle, original intent
        // re-delivered with a non-null saved state.
        val restored = DownloadViewModel(restoredHandle(handle))
        restored.onCreateSharedUrl("https://example.com/watch?v=1", restored = true)
        assertEquals("https://example.com/watch?v=1", restored.url)
    }

    @Test
    fun restoreDoesNotRefillClearedFieldOrOverwriteNewerLink() {
        val handle = SavedStateHandle()
        val vm = DownloadViewModel(handle)
        vm.onCreateSharedUrl("https://example.com/old", restored = false)
        // User clears the field, then the process dies: the restore must
        // not refill it from the original intent.
        vm.url = ""
        val cleared = DownloadViewModel(restoredHandle(handle))
        cleared.onCreateSharedUrl("https://example.com/old", restored = true)
        assertEquals("", cleared.url)

        // User replaced it with a newer link before death: that link
        // wins over the older intent link on restore.
        vm.url = "https://example.com/newer"
        val newer = DownloadViewModel(restoredHandle(handle))
        newer.onCreateSharedUrl("https://example.com/old", restored = true)
        assertEquals("https://example.com/newer", newer.url)
    }

    @Test
    fun typedLinkSurvivesRestoreAndPendingLinkIsPromoted() {
        val handle = SavedStateHandle()
        val vm = DownloadViewModel(handle)
        vm.url = "https://example.com/typed"
        val restored = DownloadViewModel(restoredHandle(handle))
        assertEquals("https://example.com/typed", restored.url)
        assertNull(restored.pendingSharedUrl)

        // A link shared while busy was pending when the process died:
        // no operation is running after the restore, so it is promoted
        // to the field instead of waiting forever.
        val pendingHandle = SavedStateHandle(
            mapOf<String, Any?>(
                "url" to "https://example.com/running",
                "pendingSharedUrl" to "https://example.com/waiting",
            ),
        )
        val promoted = DownloadViewModel(pendingHandle)
        assertEquals("https://example.com/waiting", promoted.url)
        assertNull(promoted.pendingSharedUrl)
    }
}
