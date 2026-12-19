package com.abumuadh.videohunter

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression (Konan): friendlyError matched the bare substring "age", which
 * also occurs inside "webpage", "message" and "storage", so ordinary
 * extraction errors were shown as age-restricted.
 */
class FriendlyErrorTest {
    @Test fun webpageErrorIsNotAgeRestricted() {
        val msg = friendlyError(Exception("Failed to download webpage data"))
        assertFalse(msg.contains("مقيد بالعمر"))
        assertTrue(msg.contains("Failed to download webpage data"))
    }

    @Test fun messageAndStorageErrorsAreNotAgeRestricted() {
        assertFalse(
            friendlyError(Exception("ERROR: extractor message: storage full"))
                .contains("مقيد بالعمر")
        )
    }

    @Test fun confirmYourAgeStaysAgeRestricted() {
        val msg = friendlyError(
            Exception("Sign in to confirm your age. This video may be inappropriate")
        )
        assertTrue(msg.contains("مقيد بالعمر"))
        assertTrue(
            friendlyError(Exception("Please confirm your age to watch this video"))
                .contains("مقيد بالعمر")
        )
    }

    @Test fun requestedFormatUnavailableIsQualityErrorNotVideoGone() {
        // Height-capped selectors fail with this yt-dlp wording when no
        // format matches the chosen height; it must not read as the video
        // being deleted or region-blocked.
        val msg = friendlyError(
            Exception("ERROR: [youtube] abc: Requested format is not available")
        )
        assertTrue(msg.contains("الجودة المختارة غير متاحة"))
        assertFalse(msg.contains("محذوفًا"))
    }

    @Test fun idContaining404WithNetworkErrorIsConnectionError() {
        // 404 inside a video id or URL is not an HTTP status: a network
        // failure must stay retryable-sounding, not "video unavailable".
        val byId = friendlyError(
            Exception("ERROR: [youtube] x404abc1234: Unable to download webpage: HTTP Error 403")
        )
        assertTrue(byId.contains("تعذّر الاتصال"))
        assertFalse(byId.contains("محذوفًا"))
        val byUrl = friendlyError(
            Exception("ERROR: Unable to download https://example.com/v/4040: Connection timed out")
        )
        assertTrue(byUrl.contains("تعذّر الاتصال"))
        assertFalse(byUrl.contains("محذوفًا"))
    }

    @Test fun realHttpError404StaysUnavailable() {
        val msg = friendlyError(
            Exception("ERROR: [youtube] abc123: Unable to download webpage: HTTP Error 404: Not Found")
        )
        assertTrue(msg.contains("الفيديو غير متاح"))
        // A longer status-like number is not 404 either.
        val longer = friendlyError(
            Exception("ERROR: Unable to download webpage: HTTP Error 4040")
        )
        assertFalse(longer.contains("محذوفًا"))
    }

    @Test fun ageRestrictedAndAgeGatePhrasesAreAgeRestricted() {
        assertTrue(
            friendlyError(Exception("This video is age-restricted"))
                .contains("مقيد بالعمر")
        )
        assertTrue(
            friendlyError(Exception("Blocked by age gate"))
                .contains("مقيد بالعمر")
        )
    }
}
