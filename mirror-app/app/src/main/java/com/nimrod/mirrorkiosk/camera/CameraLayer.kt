package com.nimrod.mirrorkiosk.camera

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.FrameLayout

/**
 * Web mode's live camera: a CameraView over the page, in the box the page's camera widget asked for (/camera/start). One at a time,
 * because the mirror has one video decoder: a start for another camera replaces the one playing, a start for the same camera only
 * moves it. The page renews its start every 2 s while it wants the picture; a camera nobody renewed for [CameraLogic.LEASE_MS]
 * (the page reloaded, switched panes without saying so, or stopped) is stopped, so a picture can never outlive its widget.
 * Main thread only.
 */
class CameraLayer(
    private val root: FrameLayout,
    /** The Home Assistant address and the mirror's login, or null when the mirror is not set up. */
    private val login: () -> Pair<String, String>?,
    private val note: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var view: CameraView? = null
    private var look: CameraView.Look? = null
    private var box: CameraLogic.Box? = null
    private var renewed = 0L
    @Volatile var status: String = CameraLogic.statusJson(null, "stopped"); private set

    private val lease = object : Runnable {
        override fun run() {
            if (view == null) return
            if (SystemClock.elapsedRealtime() - renewed > CameraLogic.LEASE_MS) { note("camera: nobody renewed it, stopped"); stop(null); return }
            main.postDelayed(this, 2_000)
        }
    }

    /** null = playing (or starting); else why not. */
    fun start(entity: String, b: CameraLogic.Box, l: CameraView.Look): String? {
        val (ha, token) = login() ?: return "the mirror is not set up with Home Assistant yet"
        renewed = SystemClock.elapsedRealtime()
        val v = view
        if (v != null && v.entity == entity && look == l) {
            if (box != b) { place(v, b); box = b }
            return null
        }
        if (v != null) { note("camera: " + (v.entity ?: "?") + " replaced by $entity"); remove() }
        val nv = CameraView(root.context, l) { s -> status = CameraLogic.statusJson(view?.entity ?: entity, s); if (s != "starting") note("camera $entity: $s") }
        view = nv; look = l; box = b
        root.addView(nv, 1.coerceAtMost(root.childCount), FrameLayout.LayoutParams(b.w, b.h).apply { leftMargin = b.x; topMargin = b.y })
        nv.play(ha, token, entity)
        status = CameraLogic.statusJson(entity, nv.state)
        main.removeCallbacks(lease); main.postDelayed(lease, 2_000)
        return null
    }

    /** Stop the camera playing; with [entity], only if that is the one. */
    fun stop(entity: String?) {
        val v = view ?: return
        if (entity != null && v.entity != entity) return
        remove()
        status = CameraLogic.statusJson(null, "stopped")
    }

    val isUp: Boolean get() = view != null

    private fun remove() {
        main.removeCallbacks(lease)
        view?.let { it.stop(); root.removeView(it) }
        view = null; look = null; box = null
    }

    private fun place(v: CameraView, b: CameraLogic.Box) {
        val lp = v.layoutParams as FrameLayout.LayoutParams
        lp.width = b.w; lp.height = b.h; lp.leftMargin = b.x; lp.topMargin = b.y
        v.layoutParams = lp
    }
}
