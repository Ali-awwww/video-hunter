package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression (كونان المراجع): saveToDownloads knew only
 * mp4/m4v/webm/mkv/mp3/m4a/jpg/png, so opus/ogg/flac/wav/mov/avi
 * downloads were published to MediaStore as a generic
 * application/octet-stream. The type is now derived from the
 * extension via MimeTypeMap, with the explicit map kept first.
 * MimeTypeMap in the unit-test android.jar is a stub returning
 * null, so these tests inject a lookup mimicking Android's map;
 * the on-device default lookup itself is not exercised here.
 */
class MimeTypeTest {

    // Mimics android.webkit.MimeTypeMap for the extensions at issue.
    private val androidLookup: (String) -> String? = { ext ->
        mapOf(
            "opus" to "audio/opus",
            "ogg" to "audio/ogg",
            "flac" to "audio/flac",
            "wav" to "audio/x-wav",
            "mov" to "video/quicktime",
            "avi" to "video/x-msvideo",
        )[ext]
    }

    @Test
    fun derivedFromExtensionViaLookup() {
        assertEquals("audio/opus", mimeForExtension("opus", androidLookup))
        assertEquals("video/quicktime", mimeForExtension("mov", androidLookup))
        assertEquals("audio/ogg", mimeForExtension("ogg", androidLookup))
        assertEquals("audio/flac", mimeForExtension("flac", androidLookup))
        assertEquals("audio/x-wav", mimeForExtension("wav", androidLookup))
        assertEquals("video/x-msvideo", mimeForExtension("avi", androidLookup))
        // Case and a leading dot do not matter.
        assertEquals("audio/opus", mimeForExtension(".OPUS", androidLookup))
        assertEquals("video/quicktime", mimeForExtension("MOV", androidLookup))
    }

    @Test
    fun explicitMapStillWinsAndUnknownStaysGeneric() {
        // The shipped explicit types must not change, whatever the
        // platform lookup would say (or fail to say).
        assertEquals("video/mp4", mimeForExtension("mp4", androidLookup))
        assertEquals("audio/mpeg", mimeForExtension("mp3", androidLookup))
        assertEquals("video/mp4", mimeForExtension("m4v") { null })
        assertEquals("video/webm", mimeForExtension("webm") { null })
        assertEquals("video/x-matroska", mimeForExtension("mkv") { null })
        assertEquals("audio/mp4", mimeForExtension("m4a") { null })
        assertEquals("image/jpeg", mimeForExtension("jpg") { null })
        assertEquals("image/jpeg", mimeForExtension("jpeg") { null })
        assertEquals("image/png", mimeForExtension("png") { null })
        // Neither map knows it: generic, as before.
        assertEquals(
            "application/octet-stream",
            mimeForExtension("xyzunknown", androidLookup),
        )
        assertEquals("application/octet-stream", mimeForExtension("", androidLookup))
    }
}
