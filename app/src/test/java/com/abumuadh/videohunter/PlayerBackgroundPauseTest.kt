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
            playerManualControl(PlayerPauseState()).state, isPlaying = false,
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

    /** Volume the screen would hold after applying [actions]. */
    private fun volumeAfter(
        actions: Set<PlayerPlaybackAction>,
        current: Float,
    ): Float = actions.fold(current) { volume, action ->
        when (action) {
            PlayerPlaybackAction.DUCK -> 0.2f
            PlayerPlaybackAction.UNDUCK -> 1f
            else -> volume
        }
    }

    @Test
    fun duckThenManualStopThenPlayRestoresFullVolume() {
        // Ducked by another app's short sound, then the user pauses
        // by hand: that path abandons audio focus, so no GAIN event
        // will ever unduck this player. The manual stop itself must
        // restore full volume, or the next play stays at 20%.
        val duck = playerAudioFocusChanged(
            PlayerPauseState(), PlayerAudioFocus.LOSS_TRANSIENT_CAN_DUCK,
            isPlaying = true,
        )
        var volume = volumeAfter(duck.actions, 1f)
        assertEquals(0.2f, volume, 0f)
        assertTrue(duck.state.ducked)

        val stop = playerManualControl(duck.state)
        volume = volumeAfter(stop.actions, volume)
        assertEquals(setOf(PlayerPlaybackAction.UNDUCK), stop.actions)
        assertFalse(stop.state.ducked)
        assertEquals(1f, volume, 0f)

        // The next manual play starts (and stays) at full volume.
        val play = playerManualControl(stop.state)
        volume = volumeAfter(play.actions, volume)
        assertFalse(play.state.ducked)
        assertEquals(1f, volume, 0f)
    }

    @Test
    fun duckThenCompletionThenPlayRestoresFullVolume() {
        // The video ends while ducked: the completion listener runs
        // the same manual-control transition and abandons focus, so
        // replaying must not inherit the 20% duck volume either.
        val duck = playerAudioFocusChanged(
            PlayerPauseState(), PlayerAudioFocus.LOSS_TRANSIENT_CAN_DUCK,
            isPlaying = true,
        )
        var volume = volumeAfter(duck.actions, 1f)
        assertEquals(0.2f, volume, 0f)

        val completed = playerManualControl(duck.state)
        volume = volumeAfter(completed.actions, volume)
        assertEquals(setOf(PlayerPlaybackAction.UNDUCK), completed.actions)
        assertFalse(completed.state.ducked)
        assertEquals(1f, volume, 0f)

        val replay = playerManualControl(completed.state)
        volume = volumeAfter(replay.actions, volume)
        assertFalse(replay.state.ducked)
        assertEquals(1f, volume, 0f)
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
