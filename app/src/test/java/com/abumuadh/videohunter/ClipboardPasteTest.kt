package com.abumuadh.videohunter

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression (كونان 3015): «لصق من الحافظة» was silent when the clipboard
 * was empty or held no text, so the button looked broken. It must show a
 * clear Arabic message without touching the field, while a clipboard link
 * still pastes as before.
 */
class ClipboardPasteTest {

    @Test
    fun emptyClipboardShowsMessageAndKeepsField() {
        val vm = DownloadViewModel(SavedStateHandle())
        vm.url = "https://www.youtube.com/watch?v=old"
        vm.onPasteFromClipboard(null)
        assertEquals("https://www.youtube.com/watch?v=old", vm.url)
        assertEquals(Phase.FAILED, vm.state.phase)
        assertEquals(EMPTY_CLIPBOARD_MESSAGE, vm.state.message)
        assertEquals("الحافظة فارغة، انسخ رابط الفيديو أولاً", vm.state.message)
    }

    @Test
    fun blankClipboardShowsMessageAndKeepsField() {
        val vm = DownloadViewModel(SavedStateHandle())
        vm.onPasteFromClipboard("   ")
        assertEquals("", vm.url)
        assertEquals(EMPTY_CLIPBOARD_MESSAGE, vm.state.message)
    }

    @Test
    fun clipboardLinkPastesAsBefore() {
        val vm = DownloadViewModel(SavedStateHandle())
        vm.onPasteFromClipboard("https://www.youtube.com/watch?v=abc")
        assertEquals("https://www.youtube.com/watch?v=abc", vm.url)
        assertEquals(Phase.IDLE, vm.state.phase)
    }

    @Test
    fun buttonWiringAndNonTextClipReachTheMessage() {
        val source = File(
            "app/src/main/java/com/abumuadh/videohunter/MainActivity.kt",
        ).readText()
        assertTrue(
            "button must route through onPasteFromClipboard, not silent let",
            source.contains("viewModel.onPasteFromClipboard(pasteFromClipboard(context))"),
        )
        assertTrue(
            "non-text clip (no text/htmlText) must read as empty",
            source.contains("if (item.text == null && item.htmlText == null) return null"),
        )
    }
}
