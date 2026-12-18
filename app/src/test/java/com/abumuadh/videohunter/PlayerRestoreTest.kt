package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Recreation restore for the player (fullscreen rotation bug): the playing
 * video, its position and its playing state must survive an activity
 * recreation instead of dropping the user back home with playback stopped.
 */
class PlayerRestoreTest {

    @Test
    fun playingVideoSurvivesSaveRestoreRoundTrip() {
        val video = DownloadedVideo("فيديو.mp4", 12_345L, 1_700_000_000L, "content://media/42")
        assertEquals(video, decodeDownloadedVideo(encodeDownloadedVideo(video)))
    }

    @Test
    fun noPlayingVideoRestoresAsNull() {
        assertNull(decodeDownloadedVideo(encodeDownloadedVideo(null)))
        assertNull(decodeDownloadedVideo(emptyList()))
    }

    @Test
    fun recreationWhilePlayingResumesAtSamePosition() {
        val resume = playerResume(savedPositionMs = 83_000, wasPlaying = true, durationMs = 240_000)
        assertEquals(83_000, resume.seekToMs)
        assertTrue(resume.shouldPlay)
    }

    @Test
    fun recreationWhilePausedStaysPausedAtSamePosition() {
        val resume = playerResume(savedPositionMs = 83_000, wasPlaying = false, durationMs = 240_000)
        assertEquals(83_000, resume.seekToMs)
        assertFalse(resume.shouldPlay)
    }

    @Test
    fun firstEntryStartsFromBeginningAndPlays() {
        val resume = playerResume(savedPositionMs = 0, wasPlaying = true, durationMs = 240_000)
        assertEquals(0, resume.seekToMs)
        assertTrue(resume.shouldPlay)
    }

    @Test
    fun differentVideoGetsDifferentSaveableKeysSoItStartsFresh() {
        // Leaving video A (finished/paused/fullscreen) and opening the
        // shorter video B must not restore A's state into B: every field
        // key differs by uri, so B gets the defaults (0, playing, windowed).
        for (field in listOf("position", "resumePlaying", "fullscreen")) {
            assertNotEquals(
                playerSaveableKey("content://media/42", field),
                playerSaveableKey("content://media/43", field),
            )
        }
    }

    @Test
    fun sameVideoKeepsSameSaveableKeysAcrossRecreation() {
        for (field in listOf("position", "resumePlaying", "fullscreen")) {
            assertEquals(
                playerSaveableKey("content://media/42", field),
                playerSaveableKey("content://media/42", field),
            )
        }
        // Fields of the same video never share a key either.
        val keys = listOf("position", "resumePlaying", "fullscreen")
            .map { playerSaveableKey("content://media/42", it) }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun savedPositionBeyondDurationIsClampedAndDoesNotPlay() {
        val resume = playerResume(savedPositionMs = 999_000, wasPlaying = true, durationMs = 240_000)
        assertEquals(240_000, resume.seekToMs)
        assertFalse(resume.shouldPlay)
    }
}
