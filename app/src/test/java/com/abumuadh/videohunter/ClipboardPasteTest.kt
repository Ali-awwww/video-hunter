package com.abumuadh.videohunter

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression (كونان 3015): «لصق من الحافظة» was silent when the clipboard
 * was empty or held no text, so the button looked broken. It must show a
 * clear Arabic message without touching the field, while a clipboard link
 * still pastes as before.
 *
 * Regression (كونان 3017): that message replaced the whole
 * [DownloadUiState] with FAILED, so an empty paste after a successful
 * download wiped the DONE card (savedUri/savedTo/title) and its
 * «شغّل الآن» button. The message now rides in
 * [DownloadUiState.notice] beside the card, which stays untouched.
 */
class ClipboardPasteTest {

    @Test
    fun emptyClipboardShowsMessageAndKeepsField() {
        val vm = DownloadViewModel(SavedStateHandle())
        vm.url = "https://www.youtube.com/watch?v=old"
        vm.onPasteFromClipboard(null)
        assertEquals("https://www.youtube.com/watch?v=old", vm.url)
        assertEquals(Phase.IDLE, vm.state.phase)
        assertNull(vm.state.message)
        assertEquals(EMPTY_CLIPBOARD_MESSAGE, vm.state.notice)
        assertEquals("الحافظة فارغة، انسخ رابط الفيديو أولاً", vm.state.notice)
    }

    @Test
    fun blankClipboardShowsMessageAndKeepsField() {
        val vm = DownloadViewModel(SavedStateHandle())
        vm.onPasteFromClipboard("   ")
        assertEquals("", vm.url)
        assertEquals(EMPTY_CLIPBOARD_MESSAGE, vm.state.notice)
    }

    @Test
    fun emptyPasteAfterDoneKeepsDoneCardAndPlayNow() {
        val vm = DownloadViewModel(SavedStateHandle())
        val savedUri = "content://media/external/downloads/42"
        vm.state = DownloadUiState(
            phase = Phase.DONE,
            title = "فيديو",
            message = "تم التنزيل بنجاح ✅",
            savedTo = "حُفظ في: التنزيلات/صائد الفيديو/فيديو.mp4",
            savedUri = savedUri,
        )
        vm.onPasteFromClipboard(null)
        // The clipboard message shows…
        assertEquals(EMPTY_CLIPBOARD_MESSAGE, vm.state.notice)
        // …and the DONE card survives whole, «شغّل الآن» condition intact
        // (StatusCard shows it only while DONE with a savedUri).
        assertEquals(Phase.DONE, vm.state.phase)
        assertEquals(savedUri, vm.state.savedUri)
        assertEquals("حُفظ في: التنزيلات/صائد الفيديو/فيديو.mp4", vm.state.savedTo)
        assertEquals("فيديو", vm.state.title)
        assertEquals("تم التنزيل بنجاح ✅", vm.state.message)
        assertTrue(
            "play-now must stay visible",
            vm.state.phase == Phase.DONE && vm.state.savedUri != null,
        )
    }

    @Test
    fun clipboardLinkPastesAsBefore() {
        val vm = DownloadViewModel(SavedStateHandle())
        vm.onPasteFromClipboard("https://www.youtube.com/watch?v=abc")
        assertEquals("https://www.youtube.com/watch?v=abc", vm.url)
        assertEquals(Phase.IDLE, vm.state.phase)
        assertNull(vm.state.notice)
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
        assertTrue(
            "empty paste must set the side notice, not replace the state",
            source.contains("state = state.copy(notice = EMPTY_CLIPBOARD_MESSAGE)"),
        )
        assertTrue(
            "StatusCard must render the notice beside the card",
            source.contains("state.notice?.let {"),
        )
        assertTrue(
            "a notice alone (IDLE) must still show the card",
            source.contains("state.phase != Phase.IDLE || state.notice != null"),
        )
    }
}
