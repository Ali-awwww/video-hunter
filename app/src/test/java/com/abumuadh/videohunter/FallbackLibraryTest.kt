package com.abumuadh.videohunter

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Fallback-saved downloads (MediaStore failed, file in the app-specific
 * folder) must still appear in «فيديوهاتي المنزّلة» after a refresh,
 * instead of vanishing while only the immediate play button worked.
 */
class FallbackLibraryTest {

    private fun tempDir(): File = Files.createTempDirectory("fallback-library").toFile()

    private fun write(dir: File, name: String, bytes: Int, modifiedMs: Long): File =
        File(dir, name).apply {
            writeBytes(ByteArray(bytes) { 1 })
            setLastModified(modifiedMs)
        }

    @Test
    fun fallbackDownloadAppearsInLibraryWhenMediaStoreIsEmpty() {
        val dir = tempDir()
        val saved = write(dir, "فيديو.mp4", 2048, 1_700_000_000_000L)

        val library = mergeDownloads(
            mediaStore = emptyList(),
            fallback = fallbackDownloads(listOf(saved)) { "file://${it.absolutePath}" },
        )

        assertEquals(1, library.size)
        assertEquals("فيديو.mp4", library[0].name)
        assertEquals(2048L, library[0].sizeBytes)
        assertEquals(1_700_000_000L, library[0].modifiedSec)
        assertEquals("file://${saved.absolutePath}", library[0].uri)
    }

    @Test
    fun interruptedFallbackTempFilesStayHidden() {
        val dir = tempDir()
        val done = write(dir, "done.mp4", 100, 1_700_000_000_000L)
        val temp = write(dir, ".done.mp4.12345.part", 50, 1_700_000_100_000L)
        val empty = write(dir, "empty.mp4", 0, 1_700_000_200_000L)
        val subDir = File(dir, "nested").apply { mkdirs() }

        val library = mergeDownloads(
            mediaStore = emptyList(),
            fallback = fallbackDownloads(listOf(done, temp, empty, subDir)) { "file://${it.name}" },
        )

        assertEquals(listOf("done.mp4"), library.map { it.name })
    }

    @Test
    fun finishedDownloadWhoseTitleStartsWithDotAppearsAndTempStaysHidden() {
        val dir = tempDir()
        val done = write(dir, ".hack.mp4", 100, 1_700_000_000_000L)
        val temp = write(dir, "..hack.mp4.12345.part", 50, 1_700_000_100_000L)

        val library = mergeDownloads(
            mediaStore = emptyList(),
            fallback = fallbackDownloads(listOf(done, temp)) { "file://${it.name}" },
        )

        assertEquals(listOf(".hack.mp4"), library.map { it.name })
    }

    @Test
    fun sameDownloadInBothSourcesIsListedOnceFromMediaStore() {
        val dir = tempDir()
        val fallbackFile = write(dir, "clip.mp4", 500, 1_700_000_000_000L)
        val mediaRow = DownloadedVideo("clip.mp4", 500L, 1_700_000_000L, "content://media/7")

        val library = mergeDownloads(
            mediaStore = listOf(mediaRow),
            fallback = fallbackDownloads(listOf(fallbackFile)) { "file://${it.absolutePath}" },
        )

        assertEquals(listOf(mediaRow), library)
    }

    @Test
    fun differentFallbackDownloadMergesNewestFirst() {
        val dir = tempDir()
        val newer = write(dir, "newer.mp4", 300, 1_700_000_900_000L)
        val mediaRow = DownloadedVideo("older.mp4", 900L, 1_700_000_000L, "content://media/3")

        val library = mergeDownloads(
            mediaStore = listOf(mediaRow),
            fallback = fallbackDownloads(listOf(newer)) { "file://${it.absolutePath}" },
        )

        assertEquals(listOf("newer.mp4", "older.mp4"), library.map { it.name })
    }
}
