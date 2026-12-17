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
