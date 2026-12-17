package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * System back inside the player (Konan's bug at 79f82c8cce): with no
 * BackHandler the default back finished the activity, and in fullscreen
 * the fixed-height video pushed the controls off a landscape screen so
 * that exit-the-app back was the only control left. Back must exit
 * fullscreen first, then return home — never close the app.
 */
class PlayerBackTest {

    @Test
    fun backInFullscreenOnlyExitsFullscreen() {
        assertEquals(PlayerBackAction.ExitFullscreen, playerBackAction(fullscreen = true))
    }

    @Test
    fun backWindowedReturnsHome() {
        assertEquals(PlayerBackAction.GoHome, playerBackAction(fullscreen = false))
    }
}
