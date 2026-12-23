package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import com.nimrod.mirrorkiosk.Kiosk
import com.nimrod.mirrorkiosk.camera.CameraView

/**
 * The camera widget drawn natively (player/camera.js is the reference): a camera live in the widget's box, or nothing. Live while the
 * widget is shown and, with `live: presence` (the default), while someone is at the mirror (a display with no presence sensor
 * counts as someone there). A camera Home Assistant reports unavailable shows "Offline" without a try; one that says it is
 * switched off shows "Camera off" (unless `when_off: hide`). Looks plain / rounded (name + Live dot), fit cover / contain.
 * The picture is Home Assistant's HLS stream (CameraView); a camera with only WebRTC plays in a browser box over the widget (PaneIsland).
 */
object PaneCamera {
    private val LOOK_RADIUS = mapOf("plain" to 0f, "rounded" to 18f)

    class Camera(spec: Map<String, Any?>, ctx: Context, private val host: PaneView) : PaneView.Native(spec, FrameLayout(ctx)) {
        private val entity = host.entityOf(id, "entity")
        private val look = opts.str("look") ?: "plain"
        private val showName = look == "rounded" || !opts.str("label").isNullOrBlank()
        private val cam = CameraView(ctx, CameraView.Look(
            radius = (opts.num("radius") ?: LOOK_RADIUS[look]?.toDouble() ?: 0.0).toFloat().coerceIn(0f, 200f),
            fit = if (opts.str("fit") == "contain") "contain" else "cover",
            label = if (showName) (opts.str("label")?.takeIf { it.isNotBlank() } ?: "") else null,
            whenOff = if (opts.str("when_off") == "hide") "hide" else "card",
            textPx = 24f,
        )) { st ->
            // a camera that offers only WebRTC (a Wyze through wyzeapi): the browser plays it, in a box over this widget (WebRTC can't be
            // built into this app next to the browser engine); the rest of the pane stays native
            if (st == "web") Kiosk.main.post { toIsland() }
        }
        private var island: PaneIsland.Box? = null
        private var paused = false                          // memory stayed critical: a note instead of the box (PaneIsland.pausedNote)

        private fun toIsland() {
            if (island != null || paused) return
            cam.stop()
            val url = host.io.islandUrl(host.paneId, id)
                ?: return host.onUnsupported("the camera " + (entity ?: "?") + " offers only WebRTC, which the web player plays")
            if (Kiosk.skipBoxes) {
                paused = true
                (view as FrameLayout).removeView(cam)
                (view as FrameLayout).addView(PaneIsland.pausedNote(view.context, "$id (camera ${entity ?: "?"}: WebRTC only)"), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                return
            }
            val box = PaneIsland.Box(view.context, url, "$id (camera ${entity ?: "?"}: WebRTC only)", host.paneBackground)
            island = box
            (view as FrameLayout).removeView(cam)
            (view as FrameLayout).addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }

        init {
            (view as FrameLayout).addView(cam, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            if (entity == null) cam.showProblem("none")
        }

        override fun tick(now: Long, zone: String?) {
            if (island != null || paused) return            // the page in the box plays it, live or not as the player decides
            val e = entity ?: return
            val st = host.io.state(e)
            if (opts.str("label").isNullOrBlank()) (st?.get("attributes").obj().str("friendly_name"))?.let { if (it != cam.cardTitle) cam.setName(it) }
            val shown = view.isAttachedToWindow && view.visibility == View.VISIBLE && view.alpha > 0.05f &&
                (id == CornerCamera.ID || !host.io.cornerCamera)        // while a corner camera is up, the pane's own cameras wait
            if (st?.get("state") == "unavailable") { if (shown) { if (cam.state != "offline") cam.showProblem("offline") } else cam.stop(); return }
            val p = host.io.presenceEntity?.let { host.io.state(it)?.get("state") as? String }
            val presenceKnown = p != null && p != "unavailable" && p != "unknown"
            val live = shown && (opts.str("live") == "always" || !host.resting && (!presenceKnown || p == "on" || host.io.someoneHere))      // dark: nobody is looking, even while the sensor lags
            val login = host.io.cameraLogin()
            if (live && login != null) cam.play(login.first, login.second, e) else if (cam.entity != null || cam.state == "offline") cam.stop()
        }

        override fun destroy() { cam.stop(); island?.close() }
    }
}
