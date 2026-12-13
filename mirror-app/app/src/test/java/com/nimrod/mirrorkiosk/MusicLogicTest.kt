package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicLogicTest {
    private val enc = EspLogic.Link.ENCRYPTED

    @Test fun theIdGoesToHomeAssistantOnlyWhileOnAndOnlyEncrypted() {
        assertEquals(MusicLogic.FEATURE_PAIRING_TOKEN to "abc", MusicLogic.capabilities(true, enc, "abc"))
        assertEquals(0 to "", MusicLogic.capabilities(false, enc, "abc"))
        assertEquals(0 to "", MusicLogic.capabilities(true, EspLogic.Link.PLAIN, "abc"))
        assertEquals(0 to "", MusicLogic.capabilities(true, EspLogic.Link.PROVISIONING, "abc"))
    }

    @Test fun theTokenLeavesOnlyOverTheEncryptedLinkOfARunningPlayer() {
        assertEquals(MusicLogic.TOKEN_OK, MusicLogic.tokenStatus(enc, on = true, started = true, failed = false, secretsReadable = true))
        // never in clear, nor on the zero-key handover link, whatever else is true
        for (l in listOf(EspLogic.Link.PLAIN, EspLogic.Link.PROVISIONING))
            assertEquals(MusicLogic.TOKEN_ENCRYPTION_REQUIRED, MusicLogic.tokenStatus(l, true, true, false, true))
        assertEquals(MusicLogic.TOKEN_DISABLED, MusicLogic.tokenStatus(enc, false, false, false, true))
        assertEquals(MusicLogic.TOKEN_NOT_READY, MusicLogic.tokenStatus(enc, true, false, false, true))
        assertEquals(MusicLogic.TOKEN_NOT_READY, MusicLogic.tokenStatus(enc, true, true, false, false))
        assertEquals(MusicLogic.TOKEN_FAILED, MusicLogic.tokenStatus(enc, true, false, true, true))
    }

    @Test fun theMusicGoesQuietForTheSpeakerCastsAndVoice() {
        assertFalse(MusicLogic.duck(false, false, false))
        assertTrue(MusicLogic.duck(true, false, false))
        assertTrue(MusicLogic.duck(false, true, false))
        assertTrue(MusicLogic.duck(false, false, true))
    }

    @Test fun namesAreCleanedAndShort() {
        assertEquals("Hall mirror", MusicLogic.cleanName("  Hall \n  mirror "))
        assertEquals("Mirror", MusicLogic.cleanName(null))
        assertEquals("Mirror", MusicLogic.cleanName(" \u0001 "))
        assertEquals("Bobs", MusicLogic.cleanName("Bob\"s"))
        assertEquals(MusicLogic.MAX_NAME, MusicLogic.cleanName("x".repeat(100)).length)
    }

    @Test fun oneWordPerState() {
        fun st(on: Boolean = true, started: Boolean = true, failed: Boolean = false, phase: String = "READY", paired: Boolean = true) =
            MusicLogic.state(MusicLogic.View(on, started, failed, phase, paired))
        assertEquals("off", st(on = false))
        assertEquals("failed", st(failed = true))
        assertEquals("starting", st(started = false))
        assertEquals("ready", st())
        assertEquals("ready_guest", st(paired = false))
        assertEquals("playing", st(phase = "PLAYING"))
        assertEquals("waiting_for_pairing", st(phase = "HELD"))
        assertEquals("waiting_for_pairing", st(phase = "PAIRING"))
        assertEquals("looking_for_music_assistant", st(phase = "CLOSED"))
        assertEquals("connecting", st(phase = "HANDSHAKE"))
    }

    @Test fun theStatusBlockIsJsonWithNoSecrets() {
        val v = MusicLogic.View(true, true, false, "PLAYING", true)
        assertEquals("{\"on\":true,\"state\":\"playing\",\"paired\":true,\"server\":\"Music Assistant\",\"volume\":40,\"status\":\"playing \\\"A\\\"\"}",
            MusicLogic.json(v, "playing \"A\"", "Music Assistant", 40))
        assertTrue(MusicLogic.json(MusicLogic.View(false, false, false, "CLOSED", false), "off", null, 0).contains("\"server\":null"))
    }

    @Test fun capabilitiesCarryTheSameFlagsAsDeviceInfoPlusTheMusicPlayer() {
        val d = EspProto.DeviceInfo("n", "F", "02:11:22:33:44:55", "02:11:22:33:44:56", "2025.9.0", 33, 37)
        val f = EspProto.parse(EspProto.capabilitiesResponse(d, MusicLogic.FEATURE_PAIRING_TOKEN, "id43"))
        val bt = EspProto.parse(f.bytes(1)); val va = EspProto.parse(f.bytes(2)); val ss = EspProto.parse(f.bytes(6))
        assertEquals(33, bt.int(1)); assertEquals("02:11:22:33:44:56", bt.string(2))
        assertEquals(37, va.int(1))
        assertEquals(1, ss.int(1)); assertEquals("id43", ss.string(2))
        // all off: nothing at all
        val off = EspProto.DeviceInfo("n", "F", "02:11:22:33:44:55", "02:11:22:33:44:56", "2025.9.0", 0, 0)
        assertEquals(0, EspProto.capabilitiesResponse(off, 0, "").size)
    }

    @Test fun theTokenIsSentOnlyWithOk() {
        val ok = EspProto.parse(EspProto.pairingTokenResponse(MusicLogic.TOKEN_OK, "SP:0ABC"))
        assertEquals(1, ok.int(1)); assertEquals("SP:0ABC", ok.string(2))
        val no = EspProto.parse(EspProto.pairingTokenResponse(MusicLogic.TOKEN_ENCRYPTION_REQUIRED, "SP:0ABC"))
        assertEquals(2, no.int(1)); assertEquals("", no.string(2))
    }

    @Test fun theServerRunsForTheMusicPlayerAlone() {
        assertTrue(EspLogic.serverRuns(EspLogic.Switches(false, false, false, false, music = true)))
        assertFalse(EspLogic.serverRuns(EspLogic.Switches(false, false, true, true, music = false)))
    }
}
