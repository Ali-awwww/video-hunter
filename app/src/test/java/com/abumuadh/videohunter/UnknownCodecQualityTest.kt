package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression (Konan): a codec field absent from the JSON was treated
 * exactly like the explicit "none". A 720p format with neither field
 * collapsed to a sole «صوت فقط» row (ba) although no audio was known,
 * hiding best quality; a merged vcodec=avc1 format missing acodec was
 * labelled «بلا صوت» although it may carry audio. Absent now means
 * unknown: sole audio-only needs known audio + known absence of
 * video, and «بلا صوت» needs acodec="none" in every format.
 */
class UnknownCodecQualityTest {

    @Test
    fun formatWithoutCodecFieldsShowsBestQualityNotAudioOnly() {
        val meta = parseInfoJson(
            """{"title":"T","formats":[
              {"format_id":"x","height":720,"width":1280,"filesize":20000000,"ext":"mp4"}
            ]}""",
        )
        val format = meta!!.formats.single()
        assertFalse(format.videoKnown)
        assertFalse(format.audioKnown)
        val options = buildQualityOptions(meta)
        assertEquals(listOf("أفضل جودة تلقائيًا", "720p"), options.map { it.label })
        assertEquals("bv*+ba/b", options[0].selector)
        assertTrue(options.none { it.audioOnly })
        for (row in options) {
            assertFalse(row.detail.contains("بلا صوت"))
        }
    }

    @Test
    fun mergedFormatWithoutAcodecIsNotLabelledSilent() {
        val meta = parseInfoJson(
            """{"title":"T","formats":[
              {"format_id":"18","height":720,"width":1280,"vcodec":"avc1","filesize":20000000,"ext":"mp4"}
            ]}""",
        )
        val options = buildQualityOptions(meta)
        assertEquals(listOf("أفضل جودة تلقائيًا", "720p"), options.map { it.label })
        assertEquals("bv*+ba/b", options[0].selector)
        for (row in options) {
            assertFalse("${row.label} must not claim بلا صوت", row.detail.contains("بلا صوت"))
        }
    }

    @Test
    fun trueAudioOnlySourceKeepsSoleAudioRow() {
        val meta = parseInfoJson(
            """{"title":"T","formats":[
              {"format_id":"140","vcodec":"none","acodec":"mp4a","filesize":3000000,"ext":"m4a"}
            ]}""",
        )
        val options = buildQualityOptions(meta)
        assertEquals(listOf("صوت فقط"), options.map { it.label })
        assertEquals("ba", options.single().selector)
        assertTrue(options.single().audioOnly)
    }

    @Test
    fun explicitSilentSourceKeepsNoAudioLabel() {
        val meta = parseInfoJson(
            """{"title":"T","formats":[
              {"format_id":"137","height":1080,"width":1920,"vcodec":"avc1","acodec":"none","filesize":50000000,"ext":"mp4"}
            ]}""",
        )
        val options = buildQualityOptions(meta)
        assertEquals(listOf("أفضل جودة تلقائيًا", "1080p"), options.map { it.label })
        assertEquals("bv*", options[0].selector)
        for (row in options) {
            assertTrue("${row.label} must say بلا صوت", row.detail.contains("بلا صوت"))
        }
    }
}
