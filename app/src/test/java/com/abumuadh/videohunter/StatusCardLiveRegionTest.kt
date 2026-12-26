package com.abumuadh.videohunter

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Konan task_03b8b21b1b5a98b92e0d43e62e3a1d07 (2557): StatusCard
 * phase/result texts were plain Text with no liveRegion anywhere,
 * so TalkBack never announced reaching quality choice, success,
 * failure or cancellation. Phase/result texts are now polite live
 * regions; the percent/speed line is not, so progress updates do
 * not chatter. Quality and cancel buttons are unchanged.
 */
class StatusCardLiveRegionTest {
    private val source = File(
        "app/src/main/java/com/abumuadh/videohunter/MainActivity.kt",
    ).readText()
    private val card = source.substring(
        source.indexOf("private fun StatusCard"),
        source.indexOf("internal class PlayerPollLoop"),
    )

    @Test fun phaseAndResultTextsArePoliteLiveRegions() {
        assertTrue(
            source.contains(
                "semantics { liveRegion = LiveRegionMode.Polite }",
            ),
        )
        // Quality choice, preparing, fetching, downloading stage,
        // saving, done, failed, cancelled, and the side notice
        // (كونان 3017, e.g. empty clipboard beside the DONE card):
        // nine announced texts.
        assertEquals(
            9,
            card.split("Modifier.liveRegionPolite()").size - 1,
        )
        for (phase in listOf(
            "اختر جودة التنزيل:", "جارٍ تجهيز محرك التنزيل…",
            "جارٍ جلب معلومات الفيديو…", "اكتمل التنزيل، جارٍ الحفظ",
            "تم التنزيل بنجاح", "فشل التنزيل.", "أُلغي التنزيل.",
        )) {
            val line = card.lines().first { it.contains(phase) }
            assertTrue("$phase announced", line.contains("liveRegionPolite"))
        }
    }

    @Test fun percentLineIsNotAnnounced() {
        val partsLine = card.lines().first { it.contains("Text(parts") }
        assertFalse(partsLine.contains("liveRegion"))
        val stageLine = card.lines().first { it.contains("Text(stageText") }
        assertTrue(stageLine.contains("liveRegionPolite"))
    }

    @Test fun qualityAndCancelButtonsUnchanged() {
        assertTrue(
            card.contains(
                "contentDescription = \"جودة \${option.label}\"",
            ),
        )
        assertTrue(source.contains("contentDescription = \"زر إلغاء التنزيل\""))
        assertTrue(card.contains("onChooseQuality(option)"))
    }
}
