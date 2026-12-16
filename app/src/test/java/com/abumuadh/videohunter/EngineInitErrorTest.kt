package com.abumuadh.videohunter

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Regression: engine init failure on Hot 50 showed only a generic message. */
class EngineInitErrorTest {
    @Test fun nativeLibFailureIsClassified() {
        val msg = classifyEngineInitError(UnsatisfiedLinkError("libpython not found"))
        assertTrue(msg.contains("مكتبات محرك التنزيل الأصلية"))
    }

    @Test fun wrappedNativeLibFailureIsClassified() {
        val msg = classifyEngineInitError(RuntimeException("init", UnsatisfiedLinkError("x")))
        assertTrue(msg.contains("مكتبات محرك التنزيل الأصلية"))
    }

    @Test fun ioFailureHintsAtStorage() {
        val msg = classifyEngineInitError(IOException("No space left on device"))
        assertTrue(msg.contains("مساحة التخزين"))
    }

    @Test fun unknownFailureStaysGeneric() {
        val msg = classifyEngineInitError(IllegalStateException("boom"))
        assertTrue(msg.contains("تعذّر تجهيز محرك التنزيل"))
    }
}
