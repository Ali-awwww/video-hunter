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

    /** Regression (كونان المراجع): alternate IP spellings bypassed the guard. */
    @Test fun rejectsAlternateIpSpellings() {
        // 127.0.0.1 as a single decimal, hex, octal and shortened form.
        assertNotNull(validateUrl("http://2130706433/v.mp4"))
        assertNotNull(validateUrl("http://0x7f000001/v.mp4"))
        assertNotNull(validateUrl("http://0177.0.0.1/v.mp4"))
        assertNotNull(validateUrl("http://127.1/v.mp4"))
        assertNotNull(validateUrl("http://0.0.0.0/v.mp4"))
        assertNotNull(validateUrl("http://0/v.mp4"))
        assertNotNull(validateUrl("http://169.254.1.1/v.mp4"))
        assertNotNull(validateUrl("http://100.64.1.1/v.mp4"))
        assertNotNull(validateUrl("http://[fe80::1]/v.mp4"))
        assertNotNull(validateUrl("http://[fc00::1]/v.mp4"))
        assertNotNull(validateUrl("http://[fd12::1]/v.mp4"))
        assertNotNull(validateUrl("http://[::1]/v.mp4"))
        assertNotNull(validateUrl("http://[::ffff:127.0.0.1]/v.mp4"))
        assertNotNull(validateUrl("http://nas.local/v.mp4"))
        assertNotNull(validateUrl("http://router/v.mp4"))
        // More spellings of the same local targets.
        assertNotNull(validateUrl("http://0x7f.1/v.mp4"))
        assertNotNull(validateUrl("http://017700000001/v.mp4")) // octal 127.0.0.1
        assertNotNull(validateUrl("http://localhost./v.mp4"))
        assertNotNull(validateUrl("http://www.youtube.com@127.0.0.1/v.mp4"))
        assertNotNull(validateUrl("http://127..0.1/v.mp4"))
        assertNotNull(validateUrl("http://[::]/v.mp4"))
        assertNotNull(validateUrl("http://[0:0:0:0:0:ffff:7f00:1]/v.mp4"))
        assertNotNull(validateUrl("http://[64:ff9b:1::7f00:1]/v.mp4")) // local NAT64
        assertNotNull(validateUrl("http://[2002:7f00:1::]/v.mp4")) // 6to4 of 127.0.0.1
        assertNotNull(validateUrl("http://[2001:0:4136:e378:8000:63bf:80ff:fffe]/v.mp4")) // Teredo
        assertNotNull(validateUrl("http://[fe80::1%25eth0]/v.mp4"))
    }

    @Test fun acceptsPublicAddresses() {
        assertNull(validateUrl("http://8.8.8.8/v.mp4"))
        assertNull(validateUrl("http://172.32.0.1/v.mp4")) // just outside 172.16/12
        assertNull(validateUrl("http://192.169.1.1/v.mp4"))
        assertNull(validateUrl("https://[2606:4700:4700::1111]/v.mp4"))
        // Alternate spellings of a public address stay public.
        assertNull(validateUrl("http://0x08080808/v.mp4"))
        assertNull(validateUrl("http://010.010.010.010/v.mp4")) // octal 8.8.8.8
        assertNull(validateUrl("http://[2002:0808:0808::]/v.mp4")) // 6to4 of 8.8.8.8
        assertNull(validateUrl("https://www.youtube.com./watch?v=abc")) // trailing dot
        // Legitimate public hosts Java leaves unparsed must not be refused.
        assertNull(validateUrl("https://مثال.com/v.mp4")) // IDN
        assertNull(validateUrl("http://my_host.example.com/v.mp4")) // underscore
        assertNull(validateUrl("https://user:pass@www.youtube.com/watch?v=abc"))
    }

    /** Regression (كونان المراجع): a public URL redirecting into the LAN. */
    @Test fun redirectChainRejectsLocalTarget() {
        val noDns: (String) -> List<ByteArray> = { emptyList() }
        val toLocal = checkRedirectChain("https://example.com/v", resolve = noDns) { url ->
            if (url == "https://example.com/v") 302 to "http://2130706433/admin"
            else 200 to null
        }
        assertNotNull(toLocal)
        val toPublic = checkRedirectChain("https://example.com/v", resolve = noDns) { url ->
            if (url == "https://example.com/v") 302 to "/watch?v=1" else 200 to null
        }
        assertNull(toPublic)
        // An unprobeable hop stays best-effort and does not block.
        assertNull(checkRedirectChain("https://example.com/v", resolve = noDns) {
            throw RuntimeException("offline")
        })
        // Protocol-relative redirect into the LAN.
        assertNotNull(checkRedirectChain("https://example.com/v", resolve = noDns) {
            302 to "//192.168.1.1/admin"
        })
        // Public name resolving into the LAN (split DNS / rebinding).
        assertNotNull(checkRedirectChain(
            "https://example.com/v",
            resolve = { listOf(byteArrayOf(192.toByte(), 168.toByte(), 1, 1)) },
        ) { 200 to null })
        // VPN fake-IP answers (198.18.0.0/15) stay allowed.
        assertNull(checkRedirectChain(
            "https://example.com/v",
            resolve = { listOf(byteArrayOf(198.toByte(), 18, 0, 7)) },
        ) { 200 to null })
        // Endless redirect loop is refused, not followed forever.
        assertNotNull(checkRedirectChain("https://example.com/v", resolve = noDns) {
            302 to "https://example.com/v"
        })
    }
    @Test fun formatsDuration() {
        assertEquals("1:05", formatDuration(65))
        assertEquals("1:01:01", formatDuration(3661))
    }
}
