package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The player watched no lifecycle and requested no audio focus: Home
 * left the video's sound playing in the background with no
 * notification or controls, and it fought other apps and calls.
 * These tests drive the pure pause state machine the screen wires to
 * ON_PAUSE/ON_RESUME and the audio-focus listener.
 */
class PlayerBackgroundPauseTest {

    @Test
    fun backgroundPausesAndForegroundResumesWhenItWasPlaying() {
        val background = playerWentBackground(PlayerPauseState(), isPlaying = true)
        assertEquals(setOf(PlayerPlaybackAction.PAUSE), background.actions)
        assertTrue(background.state.backgrounded)
        assertTrue(background.state.resumeOnForeground)

        val foreground = playerCameForeground(background.state)
        assertEquals(setOf(PlayerPlaybackAction.RESUME), foreground.actions)
        assertFalse(foreground.state.backgrounded)
        assertFalse(foreground.state.resumeOnForeground)
    }

    @Test
    fun manualPauseBeforeLeavingDoesNotAutoResume() {
        // User paused by hand, then pressed Home: nothing to pause,
        // and returning must not restart playback.
        val background = playerWentBackground(
            playerManualControl(PlayerPauseState()), isPlaying = false,
        )
        assertTrue(background.actions.isEmpty())
        assertFalse(background.state.resumeOnForeground)

        val foreground = playerCameForeground(background.state)
        assertTrue(foreground.actions.isEmpty())
    }

    @Test
    fun transientFocusLossPausesAndGainResumes() {
        val loss = playerAudioFocusChanged(
            PlayerPauseState(), PlayerAudioFocus.LOSS_TRANSIENT, isPlaying = true,
        )
        assertEquals(setOf(PlayerPlaybackAction.PAUSE), loss.actions)
        assertTrue(loss.state.resumeOnFocusGain)

        val gain = playerAudioFocusChanged(
            loss.state, PlayerAudioFocus.GAIN, isPlaying = false,
        )
        assertEquals(setOf(PlayerPlaybackAction.RESUME), gain.actions)
        assertFalse(gain.state.resumeOnFocusGain)
    }

    @Test
    fun permanentFocusLossPausesAndNeverAutoResumes() {
        val loss = playerAudioFocusChanged(
            PlayerPauseState(resumeOnForeground = true),
            PlayerAudioFocus.LOSS, isPlaying = true,
        )
        assertEquals(setOf(PlayerPlaybackAction.PAUSE), loss.actions)
        assertFalse(loss.state.resumeOnForeground)
        assertFalse(loss.state.resumeOnFocusGain)

        val gain = playerAudioFocusChanged(
            loss.state, PlayerAudioFocus.GAIN, isPlaying = false,
        )
        assertTrue(gain.actions.isEmpty())
    }

    @Test
    fun duckableFocusLossLowersVolumeAndGainRestoresIt() {
        val duck = playerAudioFocusChanged(
            PlayerPauseState(), PlayerAudioFocus.LOSS_TRANSIENT_CAN_DUCK,
            isPlaying = true,
        )
        assertEquals(setOf(PlayerPlaybackAction.DUCK), duck.actions)
        assertTrue(duck.state.ducked)

        val gain = playerAudioFocusChanged(
            duck.state, PlayerAudioFocus.GAIN, isPlaying = true,
        )
        assertEquals(setOf(PlayerPlaybackAction.UNDUCK), gain.actions)
        assertFalse(gain.state.ducked)
    }

    @Test
    fun focusGainWhileBackgroundedDoesNotStartSound() {
        // Call ends while the app is still in the background: no
        // sound until the user returns, then playback resumes.
        val background = playerWentBackground(PlayerPauseState(), isPlaying = true)
        val loss = playerAudioFocusChanged(
            background.state, PlayerAudioFocus.LOSS_TRANSIENT, isPlaying = false,
        )
        val gain = playerAudioFocusChanged(
            loss.state, PlayerAudioFocus.GAIN, isPlaying = false,
        )
        assertTrue(gain.actions.isEmpty())

        val foreground = playerCameForeground(gain.state)
        assertEquals(setOf(PlayerPlaybackAction.RESUME), foreground.actions)
    }
}
