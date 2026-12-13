package com.nimrod.mirrorkiosk

import com.nimrod.mirrorkiosk.pane.CornerCamera
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The corner camera sits where player/camera.js overlayBox puts it (the player's own tests check the same numbers). */
class CornerCameraTest {
    @Test fun bottomRightMedium() = assertArrayEquals(intArrayOf(560, 1610, 480, 270), CornerCamera.box("bottom_right", "medium"))
    @Test fun topLeftSmall() = assertArrayEquals(intArrayOf(40, 40, 360, 203), CornerCamera.box("top_left", "small"))
    @Test fun topRightLarge() = assertArrayEquals(intArrayOf(400, 40, 640, 360), CornerCamera.box("top_right", "large"))
    @Test fun unknownSizeIsMedium() = assertArrayEquals(intArrayOf(40, 1610, 480, 270), CornerCamera.box("bottom_left", "huge"))

    @Test fun onlyACameraCounts() {
        assertNull(CornerCamera.from(emptyMap()))
        assertNull(CornerCamera.from(mapOf("camera_overlay" to mapOf("entity" to "light.kitchen"))))
        val o = CornerCamera.from(mapOf("camera_overlay" to mapOf("entity" to "camera.door", "corner" to "top_left", "size" to "small")))!!
        assertEquals("camera.door", (CornerCamera.bindings(o)[CornerCamera.ID] as Map<*, *>)["entity"])
        val w = (CornerCamera.pane(o)["widgets"] as List<*>).single() as Map<*, *>
        assertEquals("camera", w["type"]); assertEquals(40.0, w["x"]); assertEquals(360.0, w["w"])
        assertEquals("always", (w["options"] as Map<*, *>)["live"])
    }
}
