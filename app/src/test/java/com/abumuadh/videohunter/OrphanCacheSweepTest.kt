package com.abumuadh.videohunter

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Regression (كونان المراجع): a process killed mid-download never ran
 * the finally that deletes cacheDir/downloads/<uuid>, so orphan work
 * dirs accumulated invisibly until the system purged the cache. The
 * startup sweep deletes every child except the running operation's.
 */
class OrphanCacheSweepTest {

    private fun workDir(parent: File, name: String): File =
        File(parent, name).apply {
            mkdirs()
            File(this, "video.mp4.part").writeBytes(ByteArray(1024))
        }

    @Test
    fun sweepDeletesOrphansAndKeepsRunningDir() {
        val downloads = Files.createTempDirectory("vh-cache").toFile()
        val orphan = workDir(downloads, "orphan-uuid")
        val running = workDir(downloads, "running-uuid")
        val stray = File(downloads, "stray.tmp").apply { writeText("x") }

        sweepOrphanDownloadDirs(downloads) { "running-uuid" }

        assertFalse("orphan work dir deleted", orphan.exists())
        assertFalse("stray file deleted", stray.exists())
        assertTrue("running work dir kept", running.exists())
        assertTrue(
            "running partial file kept",
            File(running, "video.mp4.part").exists(),
        )
        assertTrue("downloads dir itself kept", downloads.exists())
    }

    @Test
    fun sweepWithNoRunningOperationDeletesAllAndToleratesMissingDir() {
        val downloads = Files.createTempDirectory("vh-cache").toFile()
        val orphan = workDir(downloads, "orphan-uuid")

        sweepOrphanDownloadDirs(downloads) { null }
        assertFalse("orphan deleted when idle", orphan.exists())

        // First launch: downloads/ may not exist yet; must not throw.
        sweepOrphanDownloadDirs(File(downloads, "missing")) { null }
    }
}
