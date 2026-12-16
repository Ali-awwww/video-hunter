package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UrlValidationTest {
    @Test fun acceptsHttps() = assertNull(validateUrl("https://www.youtube.com/watch?v=abc"))
    @Test fun rejectsBlank() = assertNotNull(validateUrl("  "))
    @Test fun rejectsNonHttp() = assertNotNull(validateUrl("ftp://example.com/v.mp4"))
    @Test fun rejectsLocalNetwork() {
        assertNotNull(validateUrl("http://192.168.1.5/v.mp4"))
        assertNotNull(validateUrl("http://localhost:8080/v.mp4"))
        assertNotNull(validateUrl("http://172.16.0.9/v.mp4"))
    }
    @Test fun formatsDuration() {
        assertEquals("1:05", formatDuration(65))
        assertEquals("1:01:01", formatDuration(3661))
    }
}
