package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/** FCast v3 as the mirror speaks it (docs.fcast.org/protocol/v3), and what it agrees to play. */
class CastLogicTest {
    @Test fun packetsAreLengthOpcodeAndJson() {
        val bytes = CastLogic.encode(CastLogic.VERSION_MSG, "{\"version\":3}")
        assertEquals(5 + 13, bytes.size)
        assertEquals(14, bytes[0].toInt())                       // 1 opcode byte + 13 body bytes, little-endian
        assertEquals(0, bytes[1].toInt())
        assertEquals(CastLogic.VERSION_MSG, bytes[4].toInt())
        val bare = CastLogic.encode(CastLogic.PING)
        assertEquals(listOf<Byte>(1, 0, 0, 0, 12), bare.toList())
        val input = ByteArrayInputStream(bytes + bare)
        val first = CastLogic.read(input)!!
        assertEquals(CastLogic.VERSION_MSG, first.opcode); assertEquals("{\"version\":3}", first.body)
        val second = CastLogic.read(input)!!
        assertEquals(CastLogic.PING, second.opcode); assertNull(second.body)
        assertNull(CastLogic.read(input))                       // the end of the connection
    }

    @Test(expected = IllegalArgumentException::class)
    fun aHugePacketIsRefused() {
        CastLogic.read(ByteArrayInputStream(byteArrayOf(0x10, 0x27, 0x01, 0, 1)))   // 75 536 bytes
    }

    @Test fun aPlayMessageBecomesSomethingToPlay() {
        val (play, problem) = CastLogic.parsePlay("{\"container\":\"video/mp4\",\"url\":\"http://nas.local/a.mp4\",\"time\":12.5,\"volume\":0.4,\"metadata\":{\"type\":0,\"title\":\"Holiday\"}}")
        assertNull(problem)
        assertEquals("video", play!!.kind); assertEquals("Holiday", play.title); assertEquals(12.5, play.startS, 0.001); assertEquals(0.4, play.volume!!, 0.001)
        assertEquals("image", CastLogic.parsePlay("{\"container\":\"image/jpeg\",\"url\":\"https://x/p.jpg\"}").first!!.kind)
        assertEquals("video", CastLogic.parsePlay("{\"container\":\"application/vnd.apple.mpegurl\",\"url\":\"https://x/a.m3u8\"}").first!!.kind)
    }

    @Test fun dashAndRtspPlay() {
        val dash = CastLogic.parsePlay("{\"container\":\"application/dash+xml\",\"url\":\"https://x/manifest\"}")
        assertNull(dash.second)
        assertEquals("video", dash.first!!.kind); assertEquals(CastLogic.DASH, dash.first!!.mime)
        assertEquals("video", CastLogic.kindOf(null, "https://x/a.mpd?sig=1"))
        val hls = CastLogic.parsePlay("{\"container\":\"application/x-mpegURL\",\"url\":\"https://x/live\"}").first!!
        assertEquals(CastLogic.HLS, hls.mime)
        assertNull(CastLogic.parsePlay("{\"container\":\"video/mp4\",\"url\":\"http://x/a.mp4\"}").first!!.mime)
        val cam = CastLogic.parsePlay("{\"container\":\"\",\"url\":\"rtsp://user:pw@cam.test:554/h264Preview_01_main\"}")
        assertNull(cam.second)
        assertEquals("video", cam.first!!.kind)
        assertNull(CastLogic.urlProblem("rtsp://cam.local/stream"))
        assertNotNull(CastLogic.urlProblem("rtsp://127.0.0.1/stream"))
    }

    @Test fun failuresSayWhyAndNeverTheAddress() {
        val cam = CastLogic.failReason("ERROR_CODE_IO_UNSPECIFIED", "rtsp://admin:secret%3F1@cam.test:554/h264Preview_01_sub")
        assertTrue(cam.startsWith("the camera could not be reached or refused the login"))
        assertTrue(cam.endsWith("(ERROR_CODE_IO_UNSPECIFIED)"))
        assertFalse(cam.contains("secret") || cam.contains("cam.test"))
        assertTrue(CastLogic.failReason("ERROR_CODE_IO_BAD_HTTP_STATUS", "https://x/a.mp4").startsWith("the address answered with an error"))
        assertTrue(CastLogic.failReason("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", "http://x/a.mp4").startsWith("the address could not be reached"))
        assertTrue(CastLogic.failReason("ERROR_CODE_DECODING_FORMAT_UNSUPPORTED", "http://x/a.mkv").startsWith("the mirror cannot play this format"))
        assertEquals("it would not play (ERROR_CODE_UNSPECIFIED)", CastLogic.failReason("ERROR_CODE_UNSPECIFIED", null))
    }

    @Test fun anInlineDashManifestBecomesADataAddress() {
        val mpd = "<?xml version=\"1.0\"?><MPD type=\"static\"><BaseURL>https://x/v ü+1</BaseURL></MPD>"
        val (play, problem) = CastLogic.parsePlay("{\"container\":\"application/dash+xml\",\"content\":" + CastLogic.q(mpd) + ",\"metadata\":{\"title\":\"Clip\"}}")
        assertNull(problem)
        assertEquals(CastLogic.DASH, play!!.mime); assertEquals("Clip", play.title)
        assertTrue(play.url.startsWith("data:application/dash+xml,"))
        val encoded = play.url.substringAfter(',')
        assertTrue(encoded.none { it == ' ' || it == '+' || it == '<' || it == '"' })
        assertEquals(mpd, java.net.URLDecoder.decode(encoded, "UTF-8"))      // no '+' left in it, so URL decoding gives the manifest back
        assertTrue(CastLogic.manifestAddress("a b").endsWith(",a%20b"))
    }

    @Test fun whatTheMirrorWontPlaySaysWhy() {
        assertNotNull(CastLogic.parsePlay("{\"container\":\"application/x-mpegURL\",\"content\":\"#EXTM3U\"}").second)   // sent HLS playlists
        assertNotNull(CastLogic.parsePlay("{\"container\":\"application/dash+xml\",\"content\":\"not a manifest\"}").second)
        assertNotNull(CastLogic.parsePlay("{\"container\":\"application/dash+xml\",\"content\":\"<MPD>" + "x".repeat(CastLogic.MAX_MANIFEST) + "</MPD>\"}").second)
        assertNotNull(CastLogic.parsePlay("{\"container\":\"video/mp4\",\"url\":\"file:///sdcard/a.mp4\"}").second)
        assertNotNull(CastLogic.parsePlay("{\"container\":\"video/mp4\",\"url\":\"http://127.0.0.1:8099/status\"}").second)
        assertNotNull(CastLogic.parsePlay("{\"container\":\"application/json\",\"url\":\"http://x/a.json\"}").second)
        assertNotNull(CastLogic.parsePlay("not json").second)
        assertNotNull(CastLogic.urlProblem("rtsps://cam.local/stream"))
        assertNull(CastLogic.urlProblem("https://example.com/v.mp4"))
    }

    @Test fun updatesAreFcastsOwnShape() {
        assertTrue(CastLogic.playbackUpdate(1000, CastLogic.PLAYING, 3.0, 60.0, 1.0).startsWith("{\"generationTime\":1000,\"state\":1,\"time\":3.000"))
        assertEquals(CastLogic.PAUSED, CastLogic.stateNumber("paused"))
        assertEquals(CastLogic.IDLE, CastLogic.stateNumber("error"))
        assertEquals("\"a \\\"b\\\"\"", CastLogic.q("a \"b\""))
        assertEquals(2.0, CastLogic.parseSeek("{\"time\":2}")!!, 0.0)
        assertEquals(4.0, CastLogic.parseSpeed("{\"speed\":9}")!!, 0.0)
    }
}
