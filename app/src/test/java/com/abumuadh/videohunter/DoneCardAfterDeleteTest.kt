package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression (كونان المراجع): after a successful download, deleting that
 * same video from «فيديوهاتي المنزّلة» left the DONE card offering
 * «شغّل الآن» and «حُفظ في…» for the deleted file, and tapping play
 * opened the player on a file that no longer exists. A successful
 * delete of the saved uri must clear both; deleting another video (or
 * a failed delete) must not touch the card.
 */
class DoneCardAfterDeleteTest {

    private val savedUri = "content://media/external/downloads/42"
    private val done = DownloadUiState(
        phase = Phase.DONE,
        title = "فيديو",
        message = "تم التنزيل بنجاح ✅",
        savedTo = "حُفظ في: التنزيلات/صائد الفيديو/فيديو.mp4",
        savedUri = savedUri,
    )

    /** The exact condition StatusCard uses to show «شغّل الآن». */
    private fun playNowVisible(state: DownloadUiState) =
        state.phase == Phase.DONE && state.savedUri != null

    @Test
    fun deletingTheSavedVideoHidesPlayNowAndSavedLine() {
        val after = stateAfterLibraryDelete(done, savedUri, deleted = true)
        assertFalse(playNowVisible(after))
        assertNull(after.savedUri)
        assertNull(after.savedTo)
        // The download did succeed: the DONE card itself stays.
        assertEquals(Phase.DONE, after.phase)
        assertEquals(done.message, after.message)
        assertEquals(done.title, after.title)
    }

    @Test
    fun deletingAnotherVideoLeavesTheCardUntouched() {
        val after = stateAfterLibraryDelete(
            done, "content://media/external/downloads/99", deleted = true,
        )
        assertEquals(done, after)
    }

    @Test
    fun failedDeleteOfTheSavedVideoLeavesTheCardUntouched() {
        val after = stateAfterLibraryDelete(done, savedUri, deleted = false)
        assertEquals(done, after)
    }
}
