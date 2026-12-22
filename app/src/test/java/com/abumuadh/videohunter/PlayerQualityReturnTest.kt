package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Playing a library video while info was being fetched hid the quality
 * rows and the cancel button when CHOOSING_QUALITY arrived: the player
 * showed regardless of the busy state, library play stayed enabled, and
 * the download thread waited on the quality latch with no UI to choose
 * or cancel. The player must return home when the choice is needed.
 */
class PlayerQualityReturnTest {

    @Test
    fun playingDuringFetchingReturnsHomeAtChoosingQuality() {
        // The exact sequence: play tapped during FETCHING_INFO, then the
        // phase reaches CHOOSING_QUALITY with the player still open.
        var playing = true
        assertFalse(
            "watching while fetching must stay allowed",
            playerMustReturnHome(playing, Phase.FETCHING_INFO),
        )
        assertTrue(
            "choosing quality must bring the user home to the rows/cancel",
            playerMustReturnHome(playing, Phase.CHOOSING_QUALITY),
        )
        // Applying the return closes the player; home (rows + cancel) shows.
        playing = false
        assertFalse(playerMustReturnHome(playing, Phase.CHOOSING_QUALITY))
    }

    @Test
    fun onlyChoosingQualityForcesReturn() {
        for (phase in Phase.values()) {
            assertEquals(
                "phase $phase",
                phase == Phase.CHOOSING_QUALITY,
                playerMustReturnHome(playing = true, phase),
            )
            assertFalse(
                "no player open in $phase: nothing to return from",
                playerMustReturnHome(playing = false, phase),
            )
        }
    }
}
