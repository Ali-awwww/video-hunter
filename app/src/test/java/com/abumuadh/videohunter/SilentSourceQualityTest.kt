package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A source with no audio at all (every format hasVideo, none hasAudio)
 * was offered rows whose selectors (bv*+ba/b, bv*[caps]+ba/b[caps])
 * require a separate or merged audio format that does not exist, so
 * every pick failed although bv* alone downloads the silent video.
 */
class SilentSourceQualityTest {

    private fun video(height: Int, width: Int, size: Long, audio: Boolean = false) =
        FormatInfo(
            height = height, width = width, fps = 30.0, sizeBytes = size,
            hasVideo = true, hasAudio = audio, ext = "mp4",
        )

    @Test
    fun silentSourceRowsSelectVideoOnlyAndSayNoAudio() {
        val meta = VideoMeta(
            "t", "p", 60,
            listOf(video(1080, 1920, 50_000_000), video(720, 1280, 20_000_000)),
        )
        val options = buildQualityOptions(meta)
        assertEquals(
            listOf("أفضل جودة تلقائيًا", "1080p", "720p"),
            options.map { it.label },
        )
        assertEquals("bv*", options[0].selector)
        assertEquals("bv*[width<=1920][height<=1080]", options[1].selector)
        assertEquals("bv*[width<=1280][height<=720]", options[2].selector)
        for (row in options) {
            assertTrue("${row.label} must say بلا صوت", row.detail.contains("بلا صوت"))
            assertFalse("${row.label} must not require audio", row.selector.contains("ba"))
            assertEquals(1, row.expectedFiles)
            assertFalse(row.secondFilePossible)
            assertFalse(row.audioOnly)
        }
        // The video size alone is the whole download now, so it is shown.
        assertTrue(options[1].detail.contains("50 ميغابايت"))
    }

    @Test
    fun sourceWithAudioKeepsPreviousSelectors() {
        val meta = VideoMeta(
            "t", "p", 60,
            listOf(
                video(1080, 1920, 50_000_000),
                FormatInfo(
                    height = 0, width = 0, sizeBytes = 3_000_000,
                    hasVideo = false, hasAudio = true, ext = "m4a",
                ),
            ),
        )
        val options = buildQualityOptions(meta)
        assertEquals("bv*+ba/b", options[0].selector)
        assertEquals("bv*[width<=1920][height<=1080]+ba/b[width<=1920][height<=1080]", options[1].selector)
        assertEquals("ba", options.last().selector)
        for (row in options) {
            assertFalse(row.detail.contains("بلا صوت"))
        }
        assertEquals(2, options[0].expectedFiles)
        assertEquals(2, options[1].expectedFiles)
    }
}
