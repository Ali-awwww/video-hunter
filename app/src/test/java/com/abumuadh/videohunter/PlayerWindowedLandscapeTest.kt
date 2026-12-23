package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Windowed player in landscape (Konan's bug at 217c73a8a6): leaving
 * fullscreen restores UNSPECIFIED orientation, so a landscape phone stays
 * landscape at ~360-412dp tall. The fixed 240dp video made the content
 * ~462dp and pushed the play, fullscreen and back buttons off the bottom
 * of a non-scrollable column. The windowed video height must shrink so
 * the whole content, buttons included, fits the screen height.
 */
class PlayerWindowedLandscapeTest {

    @Test
    fun buttonsFitOn360dpLandscapeScreen() {
        // Content (title, video, slider, time, buttons row) fits 360dp,
        // so the three buttons are on screen, and the video stays visible.
        assertTrue(windowedPlayerContentHeightDp(360) <= 360)
        assertTrue(windowedPlayerVideoHeightDp(360) > 0)
    }

    @Test
    fun buttonsFitOn412dpLandscapeScreen() {
        assertTrue(windowedPlayerContentHeightDp(412) <= 412)
        assertTrue(windowedPlayerVideoHeightDp(412) > windowedPlayerVideoHeightDp(360))
    }

    @Test
    fun portraitKeepsFull240dpVideo() {
        assertEquals(240, windowedPlayerVideoHeightDp(800))
        assertEquals(240, windowedPlayerVideoHeightDp(480))
    }

    @Test
    fun veryShortScreenNeverGivesNegativeVideo() {
        assertEquals(0, windowedPlayerVideoHeightDp(200))
    }
}
