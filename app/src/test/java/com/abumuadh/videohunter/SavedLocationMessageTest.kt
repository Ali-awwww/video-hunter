package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression (كونان المراجع، task_d8763bc3c26eec241fd664b2ed089e1a):
 * saveToDownloads inserted DISPLAY_NAME=file.name and announced that
 * same name, but on a name clash in التنزيلات/صائد الفيديو MediaProvider
 * renames the new row (e.g. `name (1).mp4`), so the success message
 * pointed at the older file. The message must carry the DISPLAY_NAME
 * read back from the published row.
 */
class SavedLocationMessageTest {

    @Test
    fun renamedRowAnnouncesActualName() {
        // Provider renamed the clash: message names the NEW file.
        assertEquals(
            "حُفظ في: التنزيلات/صائد الفيديو/video (1).mp4",
            savedLocationMessage("video.mp4") { "video (1).mp4" },
        )
    }

    @Test
    fun unrenamedRowAnnouncesRequestedName() {
        assertEquals(
            "حُفظ في: التنزيلات/صائد الفيديو/video.mp4",
            savedLocationMessage("video.mp4") { "video.mp4" },
        )
    }

    @Test
    fun failedOrBlankReadBackFallsBackToRequestedName() {
        // The save already succeeded; a broken read-back must not fail it.
        assertEquals(
            "حُفظ في: التنزيلات/صائد الفيديو/video.mp4",
            savedLocationMessage("video.mp4") { null },
        )
        assertEquals(
            "حُفظ في: التنزيلات/صائد الفيديو/video.mp4",
            savedLocationMessage("video.mp4") { "  " },
        )
        assertEquals(
            "حُفظ في: التنزيلات/صائد الفيديو/video.mp4",
            savedLocationMessage("video.mp4") { throw SecurityException("provider refused") },
        )
    }
}
