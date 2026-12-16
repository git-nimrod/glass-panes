package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class RequestCountTest {
    @Before fun fresh() = RequestCount.clear()

    @Test fun countsFullMinutesPerPath() {
        repeat(3) { RequestCount.note("/status", 60_000L * 10 + it) }
        RequestCount.note("/presence", 60_000L * 11)
        RequestCount.note("/status", 60_000L * 12)            // the running minute: not counted yet
        assertEquals("{\"last_min\":1,\"last_5_min\":4,\"by_path_5_min\":{\"/status\":3,\"/presence\":1}}", RequestCount.json(60_000L * 12 + 5))
    }

    @Test fun oddPathsAreNeverShown() {
        assertEquals("other", RequestCount.clean("/status?key=secret"))
        assertEquals("other", RequestCount.clean(""))
        assertEquals("/events", RequestCount.clean("/events"))
    }

    @Test fun oldMinutesAreDropped() {
        RequestCount.note("/status", 0)
        RequestCount.note("/status", 60_000L * 20)
        assertEquals("{\"last_min\":0,\"last_5_min\":0,\"by_path_5_min\":{}}", RequestCount.json(60_000L * 20 + 1))
    }
}
