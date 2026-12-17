package com.abumuadh.videohunter

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
        assertEquals(1, args.size)
        assertTrue(args[0].contains("صائد الفيديو"))
    }
}
