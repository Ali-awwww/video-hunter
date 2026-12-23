package com.abumuadh.videohunter

import org.junit.Assert.assertFalse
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

    @Test fun diagnosticDetailShowsExceptionChain() {
        val msg = classifyEngineInitError(
            RuntimeException("failed to initialize", IllegalAccessException("Entry is outside"))
        )
        assertTrue(msg.contains("تفصيل تقني"))
        assertTrue(msg.contains("IllegalAccessException"))
        assertTrue(msg.contains("Entry is outside"))
    }

    @Test fun deeplyWrappedIoFailureIsClassified() {
        val msg = classifyEngineInitError(
            RuntimeException("a", RuntimeException("b", IOException("disk full")))
        )
        assertTrue(msg.contains("مساحة التخزين"))
    }

    @Test fun detailTruncationDoesNotSplitEmojiAtLimit() {
        // 119 chars then an emoji: take(120) would keep only its high
        // surrogate, showing a corrupt character in the detail line.
        val msg = classifyEngineInitError(RuntimeException("a".repeat(119) + "😀tail"))
        assertFalse(msg.any { Character.isSurrogate(it) })
        assertTrue(msg.contains("a".repeat(119)))
    }
}
