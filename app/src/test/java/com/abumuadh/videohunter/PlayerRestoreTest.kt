package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun savedPositionBeyondDurationIsClampedAndDoesNotPlay() {
        val resume = playerResume(savedPositionMs = 999_000, wasPlaying = true, durationMs = 240_000)
        assertEquals(240_000, resume.seekToMs)
        assertFalse(resume.shouldPlay)
    }
}
