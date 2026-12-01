package com.nimrod.mirrorkiosk.camera

import com.nimrod.mirrorkiosk.pane.Json
import com.nimrod.mirrorkiosk.pane.obj
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraLogicTest {
    private fun msg(s: String) = Json.parse(s).obj()

    @Test fun problems() {
        assertEquals("off", CameraLogic.problemOf("home_assistant_error", "Camera is off"))
        assertEquals("offline", CameraLogic.problemOf("not_found", "Entity camera.x not found"))
        assertEquals("offline", CameraLogic.problemOf(null, "lost the connection: disconnected"))
        assertEquals("error", CameraLogic.problemOf("webrtc_offer_failed", "Codec mismatch"))
    }

    @Test fun retries() {
        assertEquals(5_000L, CameraLogic.retryMs("offline", 0))
        assertEquals(15_000L, CameraLogic.retryMs("error", 1))
        assertEquals(60_000L, CameraLogic.retryMs("offline", 9))
        assertEquals(60_000L, CameraLogic.retryMs("off", 0))
    }

    @Test fun entities() {
        assertTrue(CameraLogic.validEntity("camera.living_room"))
        assertFalse(CameraLogic.validEntity("light.kitchen"))
        assertFalse(CameraLogic.validEntity("camera.x\"y"))
        assertFalse(CameraLogic.validEntity(null))
    }

    @Test fun boxes() {
        assertEquals(CameraLogic.Box(10, 20, 640, 360), CameraLogic.box(mapOf("x" to "10", "y" to "20", "w" to "640", "h" to "360"), 1080, 1920))
        assertNull(CameraLogic.box(mapOf("x" to "0", "y" to "0", "w" to "8", "h" to "360"), 1080, 1920))
        assertNull(CameraLogic.box(mapOf("x" to "0", "y" to "0", "w" to "640"), 1080, 1920))
        // larger than the screen is cut to it, and a box far off screen is pulled back to an edge
        assertEquals(CameraLogic.Box(1080, 0, 1080, 360), CameraLogic.box(mapOf("x" to "5000", "y" to "0", "w" to "4000", "h" to "360"), 1080, 1920))
    }

    @Test fun contain() {
        assertEquals(640 to 360, CameraLogic.containSize(640, 640, 1920, 1080))
        assertEquals(360 to 640, CameraLogic.containSize(640, 640, 1080, 1920))
        assertEquals(640 to 640, CameraLogic.containSize(640, 640, 0, 0))
    }

    @Test fun cover() {
        assertEquals(1138 to 640, CameraLogic.coverSize(640, 640, 1920, 1080))
        assertEquals(640 to 360, CameraLogic.coverSize(640, 360, 1920, 1080))
        assertEquals(640 to 360, CameraLogic.coverSize(640, 360, 0, 0))
    }

    @Test fun messages() {
        assertEquals(mapOf("id" to 1.0, "type" to "camera/capabilities", "entity_id" to "camera.door"), msg(CameraLogic.capabilitiesMsg(1, "camera.door")))
        assertEquals(mapOf("id" to 2.0, "type" to "camera/stream", "entity_id" to "camera.door", "format" to "hls"), msg(CameraLogic.streamMsg(2, "camera.door")))
        assertEquals(mapOf("type" to "auth", "access_token" to "t\"k"), msg(CameraLogic.authMsg("t\"k")))
        assertEquals(mapOf("entity" to null, "state" to "stopped"), msg(CameraLogic.statusJson(null, "stopped")))
    }

    @Test fun steps() {
        assertEquals(CameraLogic.Step.AskHls, CameraLogic.streamStep(msg("""{"id":1,"type":"result","success":true,"result":{"frontend_stream_types":["web_rtc","hls"]}}""")))
        assertEquals(CameraLogic.Step.Failed("web", "this camera only offers WebRTC"),
            CameraLogic.streamStep(msg("""{"id":1,"type":"result","success":true,"result":{"frontend_stream_types":["web_rtc"]}}""")))
        val off = CameraLogic.streamStep(msg("""{"id":1,"type":"result","success":false,"error":{"code":"home_assistant_error","message":"Camera is off"}}"""))
        assertEquals("off", (off as CameraLogic.Step.Failed).problem)
        assertEquals(CameraLogic.Step.Play("/api/hls/abc/master_playlist.m3u8"),
            CameraLogic.streamStep(msg("""{"id":2,"type":"result","success":true,"result":{"url":"/api/hls/abc/master_playlist.m3u8"}}""")))
        assertNull(CameraLogic.streamStep(msg("""{"id":7,"type":"result","success":true,"result":null}""")))
    }
}
