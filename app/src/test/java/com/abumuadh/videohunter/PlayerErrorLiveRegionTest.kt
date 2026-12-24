package com.abumuadh.videohunter

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Konan task_caad2a6c688967a447bcdafea7d81a1e (2604): the player
 * error text in PlayerScreen was a plain Text with no liveRegion,
 * so when playback failed (unsupported codec or corrupt file) the
 * slider and play button died without TalkBack announcing why,
 * even though the liveRegionPolite helper already existed for
 * StatusCard. The error text is now a polite live region.
 */
class PlayerErrorLiveRegionTest {
    private val source = File(
        "app/src/main/java/com/abumuadh/videohunter/MainActivity.kt",
    ).readText()
    private val player = source.substring(
        source.indexOf("private fun PlayerScreen"),
        source.indexOf("private fun pasteFromClipboard"),
    )

    @Test fun playerErrorTextIsPoliteLiveRegion() {
        val errorLine = player.lines().first {
            it.contains("Text(message, color = Color(0xFFFFB4AB)")
        }
        assertTrue(
            "player error announced",
            errorLine.contains("modifier = Modifier.liveRegionPolite()"),
        )
        // Exactly one announced text inside PlayerScreen: the error.
        assertEquals(
            1,
            player.split("Modifier.liveRegionPolite()").size - 1,
        )
    }

    @Test fun errorBackButtonAndDisabledControlsUnchanged() {
        assertTrue(
            player.contains(
                "contentDescription = \"عودة من خطأ التشغيل\"",
            ),
        )
        // Slider and play stay disabled while an error is shown.
        assertEquals(
            2,
            player.split("enabled = errorMessage == null").size - 1,
        )
    }
}
