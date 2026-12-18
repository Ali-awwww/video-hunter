package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.File
import java.nio.file.Files
import org.junit.Test

/**
 * Player errors tell the user to delete a corrupt file from
 * «فيديوهاتي المنزّلة», so a library row must actually be deletable:
 * confirming removes the row (after the file itself is deleted, from
 * MediaStore or the fallback folder), cancelling keeps it untouched.
 */
class LibraryDeleteTest {

    private val mediaStoreRow = DownloadedVideo(
        name = "تالف.mp4", sizeBytes = 100, modifiedSec = 2,
        uri = "content://media/external/downloads/42",
    )
    private val fallbackRow = DownloadedVideo(
        name = "احتياطي.mp4", sizeBytes = 200, modifiedSec = 1,
        uri = "file:///storage/emulated/0/Android/data/com.abumuadh.videohunter/files/Download/صائد الفيديو/احتياطي.mp4",
    )
    private val library = listOf(mediaStoreRow, fallbackRow)

    @Test
    fun confirmedDeleteRemovesTheRow() {
        val deleted = mutableListOf<DownloadedVideo>()
        val updated = applyLibraryDelete(library, mediaStoreRow, confirmed = true) {
            deleted += it
            true
        }
        assertEquals(listOf(mediaStoreRow), deleted)
        assertEquals(listOf(fallbackRow), updated)
    }

    @Test
    fun confirmedDeleteRemovesFallbackRowToo() {
        val updated = applyLibraryDelete(library, fallbackRow, confirmed = true) { true }
        assertEquals(listOf(mediaStoreRow), updated)
    }

    @Test
    fun cancellingConfirmationKeepsTheRowAndDeletesNothing() {
        var deleterCalled = false
        val updated = applyLibraryDelete(library, mediaStoreRow, confirmed = false) {
            deleterCalled = true
            true
        }
        assertFalse(deleterCalled)
        assertEquals(library, updated)
    }

    @Test
    fun failedDeleteKeepsTheRowVisible() {
        val updated = applyLibraryDelete(library, mediaStoreRow, confirmed = true) { false }
        assertTrue(mediaStoreRow in updated)
        assertEquals(library, updated)
    }

    private fun twinRoot(bytes: Int): File {
        val root = Files.createTempDirectory("fallback-twin").toFile()
        File(File(root, "صائد الفيديو").apply { mkdirs() }, mediaStoreRow.name)
            .writeBytes(ByteArray(bytes) { 1 })
        return root
    }

    private fun twinFile(root: File) = File(File(root, "صائد الفيديو"), mediaStoreRow.name)

    @Test
    fun sameNameDifferentSizeFallbackDownloadSurvivesDelete() {
        val root = twinRoot(bytes = 999)
        deleteFallbackTwins(listOf(root), mediaStoreRow)
        assertTrue(twinFile(root).isFile)
        assertEquals(999L, twinFile(root).length())
    }

    @Test
    fun sameNameSameSizeFallbackTwinIsRemovedFromEveryRoot() {
        val first = twinRoot(bytes = 100)
        val second = twinRoot(bytes = 100)
        deleteFallbackTwins(listOf(first, second), mediaStoreRow)
        assertFalse(twinFile(first).exists())
        assertFalse(twinFile(second).exists())
    }
}
