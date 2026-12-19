package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression (Konan): formatSize thresholds were on raw bytes while the
 * value was rounded with %.0f, so 999500..999999 bytes showed
 * "1000 كيلوبايت" and 999500000..999999999 showed "1000 ميغابايت"
 * instead of promoting to the next unit.
 */
class FormatSizeTest {
    @Test fun kilobytesPromoteAtRoundingBoundary() {
        assertEquals("1.0 ميغابايت", formatSize(999_999))
        assertEquals("1.0 ميغابايت", formatSize(999_500))
        assertEquals("999 كيلوبايت", formatSize(999_499))
    }

    @Test fun megabytesPromoteAtRoundingBoundary() {
        assertEquals("1.0 غيغابايت", formatSize(999_999_999))
        assertEquals("1.0 غيغابايت", formatSize(999_500_000))
        assertEquals("999 ميغابايت", formatSize(999_499_999))
    }

    @Test fun ordinarySizesUnchanged() {
        assertNull(formatSize(0))
        assertEquals("500 بايت", formatSize(500))
        assertEquals("53 ميغابايت", formatSize(53_000_000))
        assertEquals("1.5 غيغابايت", formatSize(1_500_000_000))
    }
}
