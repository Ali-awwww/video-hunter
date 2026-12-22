package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression (كونان المراجع): jackson-databind was pinned at 2.11.1,
 * vulnerable to CVE-2020-36518 — deeply nested JSON (yt-dlp metadata
 * from an untrusted site the user chose) overflowed the stack in
 * ObjectMapper.readTree and crashed the app while fetching info.
 * Upgraded to 2.18.2, whose StreamReadConstraints cap nesting depth:
 * parseInfoJson must return null quietly, and ordinary info JSON must
 * still parse.
 */
class DeepNestedInfoJsonTest {

    @Test
    fun deeplyNestedJsonReturnsNullInsteadOfCrashing() {
        val depth = 5_000
        val json = buildString {
            repeat(depth) { append("{\"a\":") }
            append("1")
            repeat(depth) { append("}") }
        }
        assertNull(parseInfoJson(json))
    }

    @Test
    fun ordinaryInfoJsonStillParses() {
        val meta = parseInfoJson(
            """{"title":"فيديو","extractor_key":"youtube","duration":61,""" +
                """"formats":[{"height":720,"vcodec":"avc1","acodec":"mp4a","ext":"mp4"}]}""",
        )
        assertEquals("فيديو", meta?.title)
        assertEquals("youtube", meta?.platform)
        assertEquals(61, meta?.durationSec)
        assertEquals(1, meta?.formats?.size)
    }
}
