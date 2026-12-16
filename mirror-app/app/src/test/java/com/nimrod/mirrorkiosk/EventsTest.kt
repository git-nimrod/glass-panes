package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** GET /events: a call that waits for a change, so Home Assistant need not ask every few seconds. The Linux kiosk has the same rules. */
class EventsTest {
    private val marks = hashMapOf<String, Any?>("presence" to false, "audio" to "idle", "screen" to "idle", "page" to true)
    private var t = 0L
    private var onSleep: () -> Unit = {}
    private val ev = Events({ HashMap(marks) }, { t }, { t += it; onSleep() })

    @Test fun firstCallNamesEverySubjectAtOnce() {
        assertEquals("""{"ok":true,"seq":4,"changed":["presence","audio","screen","page"],"topics":{"presence":1,"audio":2,"screen":3,"page":4}}""", ev.waitFor(0, 25_000))
        assertEquals(0L, t)
    }

    @Test fun nothingChangedWaitsTheWholeTime() {
        ev.waitFor(0, 0)
        assertTrue(ev.waitFor(4, 25_000).contains("\"seq\":4,\"changed\":[]"))
        assertTrue(t >= 25_000)
    }

    @Test fun aChangeEndsTheWaitAndNamesOnlyThatSubject() {
        ev.waitFor(0, 0)
        onSleep = { if (t >= 1000) marks["presence"] = true }
        assertTrue(ev.waitFor(4, 25_000).startsWith("""{"ok":true,"seq":5,"changed":["presence"],"topics":{"presence":5,"""))
        assertTrue(t < 2000)
    }

    @Test fun anAppThatRestartedNamesEverything() {
        assertTrue(ev.waitFor(900, 25_000).contains("\"changed\":[\"presence\",\"audio\",\"screen\",\"page\"]"))
        assertEquals(0L, t)
    }

    @Test fun marksThatFailDoNotEndTheWait() {
        val broken = Events({ throw IllegalStateException("restarting") }, { t }, { t += it })
        assertTrue(broken.waitFor(0, 1000).contains("\"seq\":0,\"changed\":[]"))
    }

    @Test fun onlyAFewCallsWaitAtOnce() {
        ev.waitFor(0, 0)
        var calls = 0
        var fourthWaited: Boolean? = null
        // each waiting call's sleep starts one more call: three wait, the fourth is answered without waiting
        onSleep = {
            if (calls < Events.MAX_WAITERS) {
                val n = ++calls
                val before = t
                ev.waitFor(4, 1000)
                if (n == Events.MAX_WAITERS) fourthWaited = t != before
            }
        }
        ev.waitFor(4, 1000)
        assertEquals(false, fourthWaited)
    }

    @Test fun theNumbersInTheAddress() {
        assertEquals(25_000L, Events.waitMs("25")); assertEquals(25_000L, Events.waitMs("99")); assertEquals(0L, Events.waitMs("-3"))
        assertEquals(0L, Events.waitMs("x")); assertEquals(0L, Events.waitMs(null)); assertEquals(0L, Events.waitMs("NaN")); assertEquals(1500L, Events.waitMs("1.5"))
        assertEquals(0L, Events.since(null)); assertEquals(7L, Events.since("7")); assertEquals(null, Events.since("-1")); assertEquals(null, Events.since("x"))
    }
}
