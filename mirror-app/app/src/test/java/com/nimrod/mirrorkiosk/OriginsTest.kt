package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The navigation lock lets the mirror load only its own Home Assistant address. These are the cases it must get right. */
class OriginsTest {
    private val page = "http://homeassistant.local:8123/glass_panes/player/index.html?display=mirror#t=secret"

    @Test fun samePlaceIsAllowed() {
        assertTrue(Origins.same("http://homeassistant.local:8123/glass_panes/player/index.html", page))
        assertTrue(Origins.same("http://HomeAssistant.LOCAL:8123/auth", page))       // host case does not matter
        assertTrue(Origins.same("https://ha.example:443/x", "https://ha.example/y"))   // the usual port, written or not
    }

    @Test fun anywhereElseIsRefused() {
        assertFalse(Origins.same("http://homeassistant.local:8124/", page))            // another port
        assertFalse(Origins.same("https://homeassistant.local:8123/", page))           // another scheme
        assertFalse(Origins.same("http://evil.example/", page))
        assertFalse(Origins.same("http://homeassistant.local.evil.example:8123/", page))
        assertFalse(Origins.same("http://evil.example/?http://homeassistant.local:8123/", page))
        assertFalse(Origins.same("file:///sdcard/x.html", page))
        assertFalse(Origins.same("javascript:alert(1)", page))
        assertFalse(Origins.same("data:text/html,hi", page))
    }

    @Test fun nothingParsesToNothing() {
        assertNull(Origins.of(""))
        assertNull(Origins.of("not a url"))
        assertFalse(Origins.same("", ""))                                            // no page set: nothing is allowed
        assertEquals("http://a:80", Origins.of("http://A/"))
    }

    @Test fun onlyThePlayersOwnPageSkipsTheKeyOnTheMirror() {
        val page = "http://homeassistant.local:8123"
        assertFalse(Origins.localNeedsKey("/video/start", page, page))                 // the player itself
        assertTrue(Origins.localNeedsKey("/update/rollback", "", page))                // an <img> in a foreign frame sends no Origin
        assertTrue(Origins.localNeedsKey("/renderer", "http://evil.example", page))
        assertTrue(Origins.localNeedsKey("/esphome/key/forget", "null", page))
        assertFalse(Origins.localNeedsKey("/alive", "", page))                         // harmless calls an older player makes with no-cors
        assertFalse(Origins.localNeedsKey("/brightness/40", "", page))
        assertFalse(Origins.localNeedsKey("/video/stop", "", page))
    }

    @Test fun aDotAfterTheHostIsTakenOff() {
        // "10.0.0.5." is a name to Android, not an IP: it goes to DNS and the page never loads (Discord, Dec 11)
        assertEquals("http://10.0.0.5:8123/glass_panes/player/index.html?display=m&kiosk=1",
            Origins.withoutHostDot("http://10.0.0.5.:8123/glass_panes/player/index.html?display=m&kiosk=1"))
        assertEquals("https://ha.example.com/x", Origins.withoutHostDot("https://ha.example.com./x"))
        assertEquals("http://h", Origins.withoutHostDot("http://h."))
        for (same in listOf("http://10.0.0.5:8123/x?a=b.c", "http://[::1]:8123/", "http://homeassistant.local:8123/x", ""))
            assertEquals(same, Origins.withoutHostDot(same))
    }

    @Test fun hostNamesAHomeNetworkUses() {
        for (ok in listOf("192.0.2.50:8099", "192.0.2.50", "[fe80::1]:8099", "localhost:8099", "mirror:8099", "mirror.local:8099",
                "Mirror.LAN", "mirror.home.arpa", "mirror.internal", "mirror.localdomain", "mirror.home", "mirror.local.", "")) {
            assertTrue(ok, Origins.hostOk(ok))
        }
    }

    @Test fun rebindingNamesAreRefused() {        // the same cases as the Linux kiosk (access.py)
        for (bad in listOf("evil.example:8099", "192.0.2.50.evil.example", "mirror.local.evil.example", "rebind.it:8099", "[::1")) {
            assertFalse(bad, Origins.hostOk(bad))
        }
    }
}

