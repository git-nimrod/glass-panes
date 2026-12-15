package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home Assistant moved to a new IP (router restart): the page may move with it, but only its scheme, host and port may change. */
class PageAddressTest {
    private val saved = "http://192.0.2.10:8123/glass_panes/player/index.html?display=mirror&kiosk=1&tokenkey=glass_panes_token"

    @Test fun originAndHostPort() {
        assertEquals("http://192.0.2.10:8123", PageAddress.origin(saved))
        assertEquals("192.0.2.10:8123", PageAddress.hostPort(saved))
        assertEquals("https://ha.example", PageAddress.origin("https://ha.example/glass_panes/player/index.html?display=a"))
        assertEquals("", PageAddress.origin(""))
        assertEquals("", PageAddress.origin("file:///sdcard/x"))
        assertEquals("", PageAddress.hostPort(null))
    }

    @Test fun movesOnlyTheOrigin() {
        val (next, problem) = PageAddress.withOrigin(saved, "http://192.0.2.32:8123")
        assertNull(problem)
        assertEquals("http://192.0.2.32:8123/glass_panes/player/index.html?display=mirror&kiosk=1&tokenkey=glass_panes_token", next)
        // a trailing slash and a dot after the host are taken off; https and no port are fine
        assertEquals("http://192.0.2.32:8123/glass_panes/player/index.html?display=mirror&kiosk=1&tokenkey=glass_panes_token",
            PageAddress.withOrigin(saved, " http://192.0.2.32.:8123/ ").first)
        assertEquals("https://ha.example/glass_panes/player/index.html?display=mirror&kiosk=1&tokenkey=glass_panes_token",
            PageAddress.withOrigin(saved, "https://ha.example").first)
    }

    @Test fun refusesAnythingButAnOrigin() {
        for (bad in listOf("http://192.0.2.32:8123/elsewhere", "http://192.0.2.32:8123?x=1", "ftp://192.0.2.32", "192.0.2.32:8123",
                "http://user:pw@192.0.2.32:8123", "http://192.0.2.32:99999", "http://192.0.2.32:0", "javascript:alert(1)", "",
                "http://192.0.2.32:8123#t=x", "http://bad host:8123")) {
            val (next, problem) = PageAddress.withOrigin(saved, bad)
            assertNull(bad, next)
            assertTrue(bad, problem != null)
        }
    }

    @Test fun refusesTheSameAddressAndAMirrorWithNoPage() {
        assertEquals("the mirror already uses that address", PageAddress.withOrigin(saved, "http://192.0.2.10:8123").second)
        assertEquals("the mirror already uses that address", PageAddress.withOrigin(saved, "HTTP://192.0.2.10:8123/").second)
        assertNull(PageAddress.withOrigin("", "http://192.0.2.32:8123").first)
    }

    @Test fun neverMakesSomethingThatIsNotAPlayerAddress() {
        // a saved page that is not a player address (an old hand-typed one) is not moved
        val (next, problem) = PageAddress.withOrigin("http://192.0.2.10:8123/lovelace/0", "http://192.0.2.32:8123")
        assertNull(next)
        assertEquals("the new page address is not a Lemon Glass Panes player address", problem)
    }

    @Test fun theLoadingScreenLine() {
        assertEquals("Can't reach Home Assistant at 192.0.2.10:8123 · 75 s", PageAddress.cantReachLine("192.0.2.10:8123", 75))
        assertEquals("Can't reach Home Assistant at 192.0.2.10:8123 · 16 min", PageAddress.cantReachLine("192.0.2.10:8123", 16 * 60 + 5))
        assertEquals("Can't reach Home Assistant · 2 min", PageAddress.cantReachLine("", 120))
    }
}
