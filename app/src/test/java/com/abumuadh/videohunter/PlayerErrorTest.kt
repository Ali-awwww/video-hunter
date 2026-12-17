package com.abumuadh.videohunter

import android.media.MediaPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Playback errors inside the player (Konan's bug at 95c3bb0463): the
 * VideoView had prepared/completion listeners only, so a downloaded file
 * with a codec MediaPlayer cannot play (some webm/opus) or a deleted /
 * corrupt file left prepared=false, dead slider and play button, and
 * only VideoView's default English dialog. Every error must stop the
 * playback state and yield a clear Arabic message with a way back.
 */
class PlayerErrorTest {

    private fun assertStopped(state: PlayerErrorState) {
        assertFalse(state.isPlaying)
        assertFalse(state.resumePlaying)
        assertFalse(state.prepared)
        assertTrue(state.message.isNotBlank())
        // Arabic, not the default English dialog text.
        assertTrue(state.message.any { it in '؀'..'ۿ' })
    }

    @Test
    fun unsupportedCodecSaysFormatUnsupported() {
        val state = playerErrorState(
            MediaPlayer.MEDIA_ERROR_UNKNOWN,
            MediaPlayer.MEDIA_ERROR_UNSUPPORTED,
        )
        assertStopped(state)
        assertTrue(state.message.contains("غير مدعومة"))
    }

    @Test
    fun malformedFileSaysFormatUnsupported() {
        val state = playerErrorState(
            MediaPlayer.MEDIA_ERROR_UNKNOWN,
            MediaPlayer.MEDIA_ERROR_MALFORMED,
        )
        assertStopped(state)
        assertTrue(state.message.contains("غير مدعومة"))
    }

    @Test
    fun ioErrorSaysFileMissingOrCorrupt() {
        val state = playerErrorState(
            MediaPlayer.MEDIA_ERROR_UNKNOWN,
            MediaPlayer.MEDIA_ERROR_IO,
        )
        assertStopped(state)
        assertTrue(state.message.contains("محذوف أو تالف"))
    }

    @Test
    fun timedOutErrorSaysRetry() {
        val state = playerErrorState(
            MediaPlayer.MEDIA_ERROR_UNKNOWN,
            MediaPlayer.MEDIA_ERROR_TIMED_OUT,
        )
        assertStopped(state)
        assertTrue(state.message.contains("مهلة"))
    }

    @Test
    fun serverDiedErrorIsDistinct() {
        val state = playerErrorState(MediaPlayer.MEDIA_ERROR_SERVER_DIED, 0)
        assertStopped(state)
        assertTrue(state.message.contains("توقف مشغّل الجهاز"))
    }

    @Test
    fun unknownErrorStillStopsWithArabicMessage() {
        val state = playerErrorState(MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
        assertStopped(state)
        assertNotEquals(
            playerErrorState(MediaPlayer.MEDIA_ERROR_UNKNOWN, MediaPlayer.MEDIA_ERROR_IO).message,
            state.message,
        )
        assertEquals(false, state.isPlaying)
    }
}
