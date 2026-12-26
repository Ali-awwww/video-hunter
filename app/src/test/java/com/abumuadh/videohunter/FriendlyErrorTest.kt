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
        // 404 inside the id is not a status; the real status is 403, a
        // platform refusal, not "video unavailable" nor a connection error.
        assertTrue(byId.contains("رفضت المنصة الطلب"))
        assertFalse(byId.contains("تعذّر الاتصال"))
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

    @Test fun http403And429ArePlatformRefusalNotConnectionError() {
        // Konan 2760: yt-dlp's generic "Unable to download" prefix used to
        // send 403/429 to the network branch ("check your internet") even
        // though the connection worked and the platform refused/limited.
        for (text in listOf(
            "ERROR: Unable to download webpage: HTTP Error 403: Forbidden",
            "ERROR: Unable to download webpage: HTTP Error 429: Too Many Requests",
            "ERROR: [youtube] abc: HTTP Error 429"
        )) {
            val msg = friendlyError(Exception(text))
            assertTrue(text, msg.contains("رفضت المنصة الطلب أو حدّت عدد الطلبات"))
            assertTrue(text, msg.contains("انتظر قليلًا"))
            assertFalse(text, msg.contains("تعذّر الاتصال"))
            assertFalse(text, msg.contains("تحقق من الإنترنت"))
        }
        // A longer status-like number is not 403/429 either.
        assertFalse(
            friendlyError(Exception("ERROR: Unable to download webpage: HTTP Error 4030"))
                .contains("رفضت المنصة الطلب")
        )
        // A real connection failure and a real 404 keep their messages.
        assertTrue(
            friendlyError(Exception("ERROR: Unable to download webpage: Connection timed out"))
                .contains("تعذّر الاتصال بالمنصة. تحقق من الإنترنت")
        )
        assertTrue(
            friendlyError(Exception("ERROR: Unable to download webpage: HTTP Error 404: Not Found"))
                .contains("الفيديو غير متاح")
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

    @Test fun privateOrLoginInsideUrlWithNetworkErrorIsConnectionError() {
        // private/login as URL path segments are not privacy wording: the
        // network cause must win and stay retryable-sounding.
        val byPrivate = friendlyError(
            Exception("Unable to download https://example.com/private/clip.mp4: Connection timed out")
        )
        assertTrue(byPrivate.contains("تعذّر الاتصال"))
        assertFalse(byPrivate.contains("خاص أو يتطلب تسجيل دخول"))
        val byLogin = friendlyError(
            Exception("ERROR: Unable to download https://example.com/login/video: Connection timed out")
        )
        assertTrue(byLogin.contains("تعذّر الاتصال"))
        assertFalse(byLogin.contains("خاص أو يتطلب تسجيل دخول"))
    }

    @Test fun unavailableRemovedAgeWordsInsideUrlWithNetworkErrorAreConnectionError() {
        // unavailable/removed/age-restricted as URL path segments are not
        // classification wording: the network cause must win in every
        // branch, not just the privacy one.
        for (path in listOf("unavailable/clip.mp4", "removed-video", "age-restricted/clip")) {
            val msg = friendlyError(
                Exception("ERROR: Unable to download https://example.com/$path: Connection timed out")
            )
            assertTrue(path, msg.contains("تعذّر الاتصال"))
            assertFalse(path, msg.contains("الفيديو غير متاح"))
            assertFalse(path, msg.contains("مقيد بالعمر"))
        }
    }

    @Test fun realUnavailableAndAgeWordingStaysClassified() {
        assertTrue(
            friendlyError(Exception("ERROR: [youtube] abc: Video unavailable"))
                .contains("الفيديو غير متاح")
        )
        assertTrue(
            friendlyError(Exception("ERROR: This video has been removed by the uploader"))
                .contains("الفيديو غير متاح")
        )
        assertTrue(
            friendlyError(Exception("ERROR: This video is age-restricted and only available to signed-in users"))
                .contains("مقيد بالعمر")
        )
    }

    @Test fun realPrivateWordingStaysPrivate() {
        assertTrue(
            friendlyError(Exception("ERROR: [youtube] abc: This video is private"))
                .contains("خاص أو يتطلب تسجيل دخول")
        )
        assertTrue(
            friendlyError(Exception("ERROR: Sign in to view this video"))
                .contains("خاص أو يتطلب تسجيل دخول")
        )
    }

    @Test fun fullStorageTellsUserToFreeSpace() {
        // Regression (Konan 2937): a full phone showed generic
        // «فشل التنزيل» with English detail. Both the yt-dlp wording
        // and the save-path IOException must say to free space.
        val ytdlp = friendlyError(
            Exception("ERROR: Unable to download video data: [Errno 28] No space left on device")
        )
        assertTrue(ytdlp.contains("التخزين ممتلئ، حرّر مساحة"))
        val save = friendlyError(java.io.IOException("No space left on device"))
        assertTrue(save.contains("التخزين ممتلئ، حرّر مساحة"))
        // A bare 28 inside an id/URL of a network error is not Errno 28.
        val network = friendlyError(
            Exception("ERROR: Unable to download webpage: https://example.com/v28x connection reset")
        )
        assertFalse(network.contains("التخزين ممتلئ"))
        assertTrue(network.contains("تعذّر الاتصال"))
    }

    @Test fun detailTruncationDoesNotSplitEmojiAtLimit() {
        // 179 chars then an emoji: take(180) would keep only its high
        // surrogate, showing a corrupt character in the detail line.
        val msg = friendlyError(Exception("x".repeat(179) + "😀tail"))
        assertFalse(msg.any { Character.isSurrogate(it) })
        assertTrue(msg.contains("x".repeat(179)))
    }
}
