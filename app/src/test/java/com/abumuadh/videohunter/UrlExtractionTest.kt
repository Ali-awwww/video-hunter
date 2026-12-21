package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression (كونان المراجع): extracting a link from surrounding text kept
 * the sentence's trailing punctuation inside the URL — the clipboard path
 * cleaned nothing at all, and the share path cleaned only ".", "," and ")",
 * deleting even a legitimate closing parenthesis of a real link.
 */
class UrlExtractionTest {
    @Test fun arabicTextAroundLink() {
        assertEquals(
            "https://youtu.be/abc123",
            extractUrlFromText("شاهد هذا الفيديو https://youtu.be/abc123. رائع جدًا"),
        )
        assertEquals(
            "https://youtu.be/abc123",
            extractUrlFromText("شاهد https://youtu.be/abc123، ثم شاركه مع أصدقائك"),
        )
        assertEquals(
            "https://youtu.be/abc123",
            extractUrlFromText("هل شاهدت https://youtu.be/abc123؟"),
        )
        assertEquals(
            "https://youtu.be/abc123",
            extractUrlFromText("قال: «https://youtu.be/abc123»؛ لا تفوّته"),
        )
    }

    @Test fun bracketsAndQuotesAroundLink() {
        assertEquals("https://youtu.be/abc", extractUrlFromText("(https://youtu.be/abc)"))
        assertEquals("https://youtu.be/abc", extractUrlFromText("[رابط](https://youtu.be/abc)"))
        assertEquals("https://youtu.be/abc", extractUrlFromText("رابط: https://youtu.be/abc]"))
        assertEquals("https://youtu.be/abc", extractUrlFromText("رابط: https://youtu.be/abc}"))
        assertEquals("https://youtu.be/abc", extractUrlFromText("\"https://youtu.be/abc\""))
        assertEquals("https://youtu.be/abc", extractUrlFromText("'https://youtu.be/abc'"))
        assertEquals("https://youtu.be/abc", extractUrlFromText("<https://youtu.be/abc>"))
        // Stacked closers come off one by one.
        assertEquals("https://youtu.be/abc", extractUrlFromText("(https://youtu.be/abc)."))
        assertEquals("https://youtu.be/abc", extractUrlFromText("شاهد https://youtu.be/abc..."))
    }

    @Test fun legitimateClosingBracketIsKept() {
        assertEquals(
            "https://en.wikipedia.org/wiki/Foo_(bar)",
            extractUrlFromText("https://en.wikipedia.org/wiki/Foo_(bar)"),
        )
        // Wrapped in sentence parentheses: only the outer one comes off.
        assertEquals(
            "https://en.wikipedia.org/wiki/Foo_(bar)",
            extractUrlFromText("(https://en.wikipedia.org/wiki/Foo_(bar))"),
        )
        assertEquals(
            "https://example.com/a[b]",
            extractUrlFromText("[https://example.com/a[b]]"),
        )
    }

    @Test fun queryAndPlainLinkUntouched() {
        assertEquals(
            "https://www.youtube.com/watch?v=abc&t=10s",
            extractUrlFromText("شاهد https://www.youtube.com/watch?v=abc&t=10s."),
        )
        assertEquals(
            "https://youtu.be/abc",
            extractUrlFromText("  https://youtu.be/abc  "),
        )
    }

    @Test fun uppercaseSchemeInsideArabicText() {
        // Shared message (extractSharedUrl) and clipboard paste
        // (pasteFromClipboard) both go through extractUrlFromText.
        assertEquals(
            "HTTPS://youtu.be/abc123",
            extractUrlFromText("شاهد هذا الفيديو HTTPS://youtu.be/abc123. رائع جدًا"),
        )
        assertEquals(
            "Http://youtu.be/abc123",
            extractUrlFromText("جرّب هذا الرابط Http://youtu.be/abc123، ثم شاركه"),
        )
        // The extracted link must pass validation as-is.
        assertNull(validateUrl(extractUrlFromText("شاهد HTTPS://youtu.be/abc123 الآن")!!))
        assertNull(validateUrl(extractUrlFromText("الصق Http://youtu.be/abc123 هنا")!!))
    }

    @Test fun markdownEmphasisAroundLink() {
        // Regression (كونان المراجع، task_47e436d1c820fa2ad13878816e3b3b00):
        // a link shared as **url** or _url_ was extracted with the closing
        // markdown marks still attached, passed validateUrl, then failed
        // yt-dlp on the mangled path.
        assertEquals("https://youtu.be/abc", extractUrlFromText("**https://youtu.be/abc**"))
        assertEquals("https://youtu.be/abc", extractUrlFromText("_https://youtu.be/abc_"))
        assertEquals("https://youtu.be/abc", extractUrlFromText("~~https://youtu.be/abc~~"))
        assertEquals(
            "https://youtu.be/abc",
            extractUrlFromText("شاهد **https://youtu.be/abc** الآن"),
        )
        // Stacked with sentence punctuation, both come off.
        assertEquals("https://youtu.be/abc", extractUrlFromText("**https://youtu.be/abc**."))
        // A legitimate link with marks inside it is unchanged.
        assertEquals(
            "https://example.com/my_video~1",
            extractUrlFromText("https://example.com/my_video~1"),
        )
        assertEquals(
            "https://www.youtube.com/watch?v=a_b-c",
            extractUrlFromText("شاهد https://www.youtube.com/watch?v=a_b-c الآن"),
        )
        assertNull(validateUrl(extractUrlFromText("**https://youtu.be/abc**")!!))
    }

    @Test fun noLinkReturnsNull() {
        assertNull(extractUrlFromText("لا يوجد رابط هنا"))
        assertNull(extractUrlFromText(""))
    }
}
