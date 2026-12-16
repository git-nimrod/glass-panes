package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Test

class NetLogicTest {
    @Test fun nothingWhileOnTheNetworkOrBeforeItWasEverOn() {
        assertEquals(NetLogic.NOTHING, NetLogic.decide(true, 0, 0, 0))
        assertEquals(NetLogic.NOTHING, NetLogic.decide(false, 9999, 0, 9999))
    }

    @Test fun aShortDropIsLeftAlone() {
        assertEquals(NetLogic.NOTHING, NetLogic.decide(true, 119, 0, 119))
    }

    @Test fun firstItAsksForTheWifiAgainThenTheRadioEveryFiveMinutes() {
        assertEquals(NetLogic.CONNECT, NetLogic.decide(true, 120, 0, 120))
        assertEquals(NetLogic.NOTHING, NetLogic.decide(true, 150, 1, 30))
        assertEquals(NetLogic.RADIO, NetLogic.decide(true, 420, 1, 300))
        assertEquals(NetLogic.NOTHING, NetLogic.decide(true, 450, 2, 30))
        assertEquals(NetLogic.RADIO, NetLogic.decide(true, 720, 2, 300))
    }

    @Test fun theStatusBlockHasTheLinuxKiosksFields() {
        assertEquals(
            "{\"online\":false,\"seen_online\":true,\"down_s\":130,\"tries\":1,\"drops\":2,\"last_step\":\"connect\",\"reconnect\":true,\"reboot_after_min\":0}",
            NetLogic.json(false, true, 130, 1, 2, "connect"))
    }
}
