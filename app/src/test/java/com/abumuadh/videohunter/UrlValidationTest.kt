package com.abumuadh.videohunter

import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    /**
     * Regression (كونان المراجع): the translated ::ffff:0:0/96 form and
     * the non-global 2001:2::/48, 2001:20::/28 and 3fff::/20 ranges
     * passed validateUrl, so [::ffff:0:7f00:1] reached 127.0.0.1.
     * The translated form is classified by its embedded IPv4, like the
     * mapped form; an ordinary public address stays accepted.
     */
    @Test fun rejectsTranslatedAndNonGlobalIpv6() {
        assertNotNull(validateUrl("http://[::ffff:0:7f00:1]/v.mp4")) // embeds 127.0.0.1
        assertNotNull(validateUrl("http://[::ffff:0:c0a8:101]/v.mp4")) // embeds 192.168.1.1
        assertNotNull(validateUrl("http://[2001:2::1]/v.mp4")) // benchmarking /48
        assertNotNull(validateUrl("http://[2001:20::1]/v.mp4")) // ORCHIDv2 /28
        assertNotNull(validateUrl("http://[2001:2f::1]/v.mp4")) // ORCHIDv2 edge
        assertNotNull(validateUrl("http://[3fff::1]/v.mp4")) // documentation /20
        assertNotNull(validateUrl("http://[3fff:fff::1]/v.mp4")) // documentation edge
        // Classified by the embedded address, not refused wholesale:
        // ::ffff:0:808:808 embeds the public 8.8.8.8.
        assertNull(validateUrl("https://[::ffff:0:808:808]/v.mp4"))
        assertNull(validateUrl("https://[2606:4700:4700::1111]/v.mp4"))
    }

    @Test fun acceptsPublicAddresses() {
        assertNull(validateUrl("https://8.8.8.8/v.mp4"))
        assertNull(validateUrl("https://172.32.0.1/v.mp4")) // just outside 172.16/12
        assertNull(validateUrl("https://192.169.1.1/v.mp4"))
        assertNull(validateUrl("https://[2606:4700:4700::1111]/v.mp4"))
        // Alternate spellings of a public address stay public.
        assertNull(validateUrl("https://0x08080808/v.mp4"))
        assertNull(validateUrl("https://010.010.010.010/v.mp4")) // octal 8.8.8.8
        assertNull(validateUrl("https://[2002:0808:0808::]/v.mp4")) // 6to4 of 8.8.8.8
        assertNull(validateUrl("https://www.youtube.com./watch?v=abc")) // trailing dot
        // Legitimate public hosts Java leaves unparsed must not be refused.
        assertNull(validateUrl("https://مثال.com/v.mp4")) // IDN
        assertNull(validateUrl("https://my_host.example.com/v.mp4")) // underscore
        assertNull(validateUrl("https://user:pass@www.youtube.com/watch?v=abc"))
    }

    /**
     * Regression (كونان المراجع): validateUrl never inspected the port
     * and the host fallback cut at the first ':' ignoring the rest, so
     * :99999, :0 and :abc passed as valid and only failed later with a
     * generic message. A present port must now be numeric 1..65535,
     * while legitimate hosts (IDN, underscore) and valid ports stay
     * accepted.
     */
    @Test fun rejectsInvalidPortsAcceptsValidOnes() {
        assertEquals(
            "هذا الرابط غير صالح، تأكد منه وحاول مجددًا.",
            validateUrl("https://example.com:99999/x"),
        )
        assertNotNull(validateUrl("https://example.com:0/x"))
        assertNotNull(validateUrl("https://example.com:abc/x"))
        assertNotNull(validateUrl("https://example.com:65536/x"))
        assertNotNull(validateUrl("https://example.com:/x"))
        assertNotNull(validateUrl("https://example.com:80:90/x"))
        assertNotNull(validateUrl("https://user:pass@example.com:abc/x"))
        assertNotNull(validateUrl("https://[2606:4700:4700::1111]:99999/x"))
        // Valid ports, including on hosts Java leaves unparsed.
        assertNull(validateUrl("https://example.com:8443/x"))
        assertNull(validateUrl("https://example.com:1/x"))
        assertNull(validateUrl("https://example.com:65535/x"))
        assertNull(validateUrl("https://مثال.com:8443/v.mp4")) // IDN + port
        assertNull(validateUrl("https://my_host.example.com:8080/v.mp4")) // underscore + port
        assertNull(validateUrl("https://user:pass@example.com:8443/x"))
        assertNull(validateUrl("https://[2606:4700:4700::1111]:8443/x"))
        assertNull(validateUrl("https://example.com/x")) // no port at all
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
    /**
     * Regression (كونان المراجع, مهمة 2587): validateUrl accepted http,
     * but cleartext is blocked by default (no usesCleartextTraffic,
     * targetSdk 35), so the redirect probe threw before any request and
     * the chain check treated that as no error — a public http link
     * redirecting into the LAN passed with no hop checked, and yt-dlp
     * (own sockets, no cleartext policy) followed it. http is now
     * upgraded to https before validation/probe/download, and an http
     * hop inside a chain is refused. An ordinary https link still passes.
     */
    @Test fun httpUpgradedToHttpsAndHttpChainToLocalRejected() {
        // Upgrade preserves host/path/query and non-default ports, drops
        // an explicit :80, is case-insensitive, and leaves https and
        // other schemes untouched for validateUrl's own message.
        assertEquals(
            "https://www.youtube.com/watch?v=abc",
            upgradeToHttps("http://www.youtube.com/watch?v=abc"),
        )
        assertEquals("https://example.com/v", upgradeToHttps("Http://example.com:80/v"))
        assertEquals(
            "https://example.com:8080/v",
            upgradeToHttps("http://example.com:8080/v"),
        )
        assertEquals(
            "https://user:pass@example.com/v",
            upgradeToHttps("http://user:pass@example.com:80/v"),
        )
        assertEquals("https://example.com/v", upgradeToHttps("https://example.com/v"))
        assertEquals("ftp://example.com/v", upgradeToHttps("ftp://example.com/v"))
        // http reaching validation un-upgraded (a redirect downgrade) is
        // refused; the same link upgraded is accepted.
        assertNotNull(validateUrl("http://example.com/v"))
        assertNull(validateUrl(upgradeToHttps("http://example.com/v")))
        // A public http link whose chain ends at a local address is
        // refused, and the probe is never handed an http URL.
        val noDns: (String) -> List<ByteArray> = { emptyList() }
        val probed = mutableListOf<String>()
        val toLocal = checkRedirectChain(
            upgradeToHttps("http://example.com/v"), resolve = noDns,
        ) { url ->
            probed += url
            if (url == "https://example.com/v") 302 to "http://192.168.1.1/admin"
            else 200 to null
        }
        assertNotNull(toLocal)
        assertTrue(probed.isNotEmpty() && probed.all { it.startsWith("https://") })
        // A downgrade to a public http hop is refused too: that hop
        // could not be probed under the cleartext policy.
        assertNotNull(checkRedirectChain("https://example.com/v", resolve = noDns) { url ->
            if (url == "https://example.com/v") 302 to "http://cdn.example.net/v.mp4"
            else 200 to null
        })
        // An ordinary https link, and an upgraded http link whose chain
        // stays on https, both pass.
        assertNull(checkRedirectChain("https://example.com/v", resolve = noDns) { url ->
            if (url == "https://example.com/v") 302 to "/watch?v=1" else 200 to null
        })
        assertNull(checkRedirectChain(
            upgradeToHttps("http://example.com/v"), resolve = noDns,
        ) { 200 to null })
    }

    /**
     * Regression (كونان المراجع): a hostile server told the probe apart
     * from yt-dlp — HEAD, a User-Agent naming the app, or a Range header
     * (yt-dlp's first request carries none) got 200 with no redirect while
     * the real GET was redirected into the LAN. The probe is now a plain
     * GET with a generic User-Agent and no Range, so this server's GET
     * redirect to a local address must be seen and refused.
     */
    @Test fun probeCannotBeToldApartFromRealGet() {
        val seen = AtomicReference<String>()
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val thread = Thread {
            server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                val request = StringBuilder()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    request.append(line).append('\n')
                }
                seen.set(request.toString())
                val method = request.lineSequence().first().substringBefore(' ')
                val namesApp = request.contains("VideoHunter")
                val hasRange = request.contains("Range:")
                val response = if (method == "HEAD" || namesApp || hasRange) {
                    "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                } else {
                    "HTTP/1.1 302 Found\r\nLocation: http://192.168.1.1/admin\r\n" +
                        "Content-Length: 0\r\nConnection: close\r\n\r\n"
                }
                socket.getOutputStream().write(response.toByteArray())
                socket.getOutputStream().flush()
            }
        }
        thread.isDaemon = true
        thread.start()
        try {
            val error = checkRedirectChain("http://127.0.0.1:${server.localPort}/v")
            assertNotNull(error)
        } finally {
            server.close()
            thread.join(5_000)
        }
        val request = seen.get()
        assertTrue(request.startsWith("GET "))
        assertFalse(request.contains("Range:"))
        assertFalse(request.contains("VideoHunter"))
    }

    /**
     * Regression (كونان المراجع): the probe carried Range: bytes=0-0 while
     * yt-dlp's first request carries no Range, so a hostile server could
     * answer the probe 200 and redirect yt-dlp into the LAN. This fake
     * connection is that server (200 when Range is present, 302 to a local
     * address when absent) without needing a real socket; the chain must
     * refuse it, and a plain public 200 must still pass.
     */
    @Test fun probeWithoutRangeSeesHostileRedirect() {
        class HostileConnection(url: URL, private val redirect: Boolean) :
            HttpURLConnection(url) {
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun connect() {}
            override fun getResponseCode(): Int = when {
                getRequestProperty("Range") != null -> 200
                redirect -> 302
                else -> 200
            }
            override fun getHeaderField(name: String?): String? =
                if (name == "Location" && getResponseCode() == 302) {
                    "http://192.168.1.1/admin"
                } else {
                    null
                }
        }
        val noDns: (String) -> List<ByteArray> = { emptyList() }
        var seen: HostileConnection? = null
        val error = checkRedirectChain("https://example.com/v", resolve = noDns) { url ->
            probeRedirect(url) { HostileConnection(it, redirect = true).also { c -> seen = c } }
        }
        assertNotNull(error)
        assertEquals("GET", seen!!.requestMethod)
        assertNull(seen!!.getRequestProperty("Range"))
        assertFalse(seen!!.getRequestProperty("User-Agent").contains("VideoHunter"))
        // An ordinary public link (200, no redirect) still passes.
        assertNull(checkRedirectChain("https://example.com/v", resolve = noDns) { url ->
            probeRedirect(url) { HostileConnection(it, redirect = false) }
        })
    }

    /**
     * Regression (كونان المراجع): the redirect chain had no cancel check
     * between hops and no overall deadline, so 10 slow hops could hold
     * the app ~100s after cancel. Cancel stops it before the next hop
     * (null; the caller ends CANCELLED), and the deadline bounds the
     * whole chain — fail-closed since 0.3.43, see the next test.
     */
    @Test fun redirectChainHonoursCancelAndDeadline() {
        val noDns: (String) -> List<ByteArray> = { emptyList() }
        // Cancelled from the start: no hop is probed at all.
        var probes = 0
        assertNull(checkRedirectChain(
            "https://example.com/v", resolve = noDns, isCancelled = { true },
        ) { probes++; 302 to "https://example.com/next" })
        assertEquals(0, probes)
        // Cancel landing mid-chain stops before the remaining hops.
        probes = 0
        assertNull(checkRedirectChain(
            "https://example.com/v", resolve = noDns,
            isCancelled = { probes >= 2 },
        ) { probes++; 302 to "https://example.com/next$probes" })
        assertEquals(2, probes)
        // Deadline: fake clock advances 6s per probe, 20s budget stops
        // the chain well before 10 hops, with an error, not null.
        probes = 0
        var clock = 0L
        assertEquals(
            "تعذّر التحقق من الرابط، حاول مجددًا.",
            checkRedirectChain(
                "https://example.com/v", resolve = noDns,
                deadlineMs = 20_000, nowMs = { clock },
            ) { probes++; clock += 6_000; 302 to "https://example.com/next$probes" },
        )
        assertTrue("deadline stopped chain early (probes=$probes)", probes in 1..5)
    }

    /**
     * Regression (كونان المراجع): deadline expiry used to return null
     * exactly like cancel, and the caller treated null as no error, so a
     * slow chain (each probe ~3s) exhausted the 20s deadline before its
     * later hops were checked and yt-dlp then followed the unverified
     * remainder into the local network. Expiry with hops still
     * unverified now refuses (fail-closed); cancel still returns null.
     */
    @Test fun slowRedirectChainTimesOutClosedBeforeLocalHop() {
        val noDns: (String) -> List<ByteArray> = { emptyList() }
        var clock = 0L
        var probedLocal = false
        val error = checkRedirectChain(
            "https://example.com/hop0", resolve = noDns,
            deadlineMs = 20_000, nowMs = { clock },
        ) { url ->
            clock += 3_000 // every probe is slow
            val hop = url.substringAfterLast("hop").toInt()
            when {
                hop >= 8 -> { probedLocal = true; 302 to "http://192.168.1.1/admin" }
                else -> 302 to "https://example.com/hop${hop + 1}"
            }
        }
        // Refused with the retry error, and the local hop was never
        // reached, let alone passed through unchecked.
        assertEquals("تعذّر التحقق من الرابط، حاول مجددًا.", error)
        assertFalse(probedLocal)
        // The same chain fast enough is still refused at the local hop
        // itself, and a verified end within the deadline still passes.
        assertNotNull(checkRedirectChain(
            "https://example.com/hop8", resolve = noDns,
        ) { 302 to "http://192.168.1.1/admin" })
        clock = 0L
        assertNull(checkRedirectChain(
            "https://example.com/hop0", resolve = noDns,
            deadlineMs = 20_000, nowMs = { clock },
        ) { clock += 3_000; 200 to null })
    }

    @Test fun formatsDuration() {
        assertEquals("1:05", formatDuration(65))
        assertEquals("1:01:01", formatDuration(3661))
    }
}
