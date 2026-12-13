package com.nimrod.mirrorkiosk.pane

/**
 * A camera in a corner over whatever pane is on screen (glass_panes.show_camera): picture in picture. Home Assistant puts
 * `camera_overlay: {entity, corner, size}` on the display's pane select while it is up; player/camera.js overlaySpec is the reference.
 * It is drawn as an ordinary camera widget, in a see-through view of its own on top of the pane.
 */
object CornerCamera {
    const val ID = "_corner_camera"
    private val WIDTH = mapOf("small" to 360, "medium" to 480, "large" to 640)

    /** The camera's box on the 1080x1920 canvas: 16:9, 40 px in from the chosen corner (bottom right, medium when unknown). */
    fun box(corner: String?, size: String?): IntArray {
        val w = WIDTH[size] ?: 480
        val h = Math.round(w * 9 / 16.0).toInt()
        val c = corner ?: "bottom_right"
        val x = if (c.endsWith("left")) 40 else 1080 - 40 - w
        val y = if (c.startsWith("top")) 40 else 1920 - 40 - h
        return intArrayOf(x, y, w, h)
    }

    /** The select's `camera_overlay`, or null when no camera is up (or it names no camera). */
    fun from(attributes: Map<String, Any?>): Map<String, Any?>? =
        attributes["camera_overlay"].obj().takeIf { (it.str("entity") ?: "").startsWith("camera.") }

    /** The one-widget pane drawn for it: a rounded camera that plays whether or not someone is at the mirror (someone asked for it). */
    fun pane(overlay: Map<String, Any?>): Map<String, Any?> {
        val b = box(overlay.str("corner"), overlay.str("size"))
        val widget = mapOf(
            "id" to ID, "type" to "camera", "x" to b[0].toDouble(), "y" to b[1].toDouble(), "w" to b[2].toDouble(), "h" to b[3].toDouble(),
            "options" to mapOf("live" to "always", "look" to "rounded", "when_off" to "show", "fit" to "cover"),
        )
        return mapOf("id" to ID, "widgets" to listOf(widget))
    }

    fun bindings(overlay: Map<String, Any?>): Map<String, Any?> = mapOf(ID to mapOf("entity" to overlay.str("entity")))
}
