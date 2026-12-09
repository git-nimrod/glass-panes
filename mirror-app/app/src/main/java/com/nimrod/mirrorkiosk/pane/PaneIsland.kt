package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.nimrod.mirrorkiosk.Kiosk
import com.nimrod.mirrorkiosk.MainActivity
import com.nimrod.mirrorkiosk.Origins
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Web islands: the pane stays native, and only a widget the app can't draw itself is drawn by the browser engine, in a small browser
 * box exactly over the widget's spot (owner, Nov 28: "native should be default, webview only for some things"). The box loads the
 * player in island mode (player/island.js: that one widget, at the top left, on the pane's background and theme, no pane switching).
 * Used for: a camera that offers only WebRTC (native WebRTC can't be built into this app next to GeckoView), a dashboard view with a
 * card Vitro can't draw, and any widget or option the native code doesn't have yet. The browser engine starts with the first island
 * and is left alone when a pane has none, so a fully native pane still costs nothing in the browser.
 */
object PaneIsland {
    private val DROP = setOf("kiosk", "pane", "island", "follow", "force", "debug")

    /** The island address for widget [widgetId] of pane [paneId], from the mirror's page address [pageUrl]; the login goes in the
     *  fragment (#t=, never sent to a server; the player saves it and takes it out). null when [pageUrl] is not one. */
    fun url(pageUrl: String, paneId: String, widgetId: String, token: String): String? = try {
        val u = URI(pageUrl.substringBefore('#'))
        if (u.scheme == null || u.rawAuthority == null) null else {
            val keep = (u.rawQuery ?: "").split("&").filter { it.isNotEmpty() && URLDecoder.decode(it.substringBefore('='), "UTF-8") !in DROP }
            val q = (keep + listOf("pane=" + URLEncoder.encode(paneId, "UTF-8"), "island=" + URLEncoder.encode(widgetId, "UTF-8"))).joinToString("&")
            u.scheme + "://" + u.rawAuthority + (u.rawPath ?: "/") + "?" + q + (if (token.isNotEmpty()) "#t=$token" else "")   // as the page itself gets it (MainActivity.loadPage)
        }
    } catch (e: Exception) { null }

    /** The browser box itself: its own session in the app's one browser engine, held to the Home Assistant address like the page. */
    class Box(ctx: Context, private val url: String, private val label: String, private val background: Int) : FrameLayout(ctx) {
        private val view = GeckoView(ctx)
        private var session: GeckoSession? = null
        private var crashes = 0
        private var closed = false

        init {
            setBackgroundColor(background)
            view.coverUntilFirstPaint(background)           // no white flash on a mirror
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            open()
        }

        private fun open() {
            val s = GeckoSession()
            s.navigationDelegate = object : GeckoSession.NavigationDelegate {
                // the same lock as the page: only the Home Assistant address the mirror was given
                override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
                    val ok = request.uri == "about:blank" || Origins.same(request.uri, url)
                    if (!ok) { Kiosk.blockedLoads++; Kiosk.log("blocked_load", "island: " + (Origins.of(request.uri) ?: "not a web address")) }
                    return GeckoResult.fromValue(if (ok) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
                }
            }
            s.permissionDelegate = object : GeckoSession.PermissionDelegate {
                // a live camera is a muted video: let it play without a tap (nobody taps a mirror); never sound, never the mirror's own camera or mic
                override fun onContentPermissionRequest(session: GeckoSession, perm: GeckoSession.PermissionDelegate.ContentPermission): GeckoResult<Int> =
                    GeckoResult.fromValue(if (perm.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE)
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                override fun onMediaPermissionRequest(session: GeckoSession, uri: String, video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                                                      audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?, callback: GeckoSession.PermissionDelegate.MediaCallback) = callback.reject()
            }
            s.contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onCrash(session: GeckoSession) = gone("crashed")
                override fun onKill(session: GeckoSession) = gone("was stopped")
            }
            s.open(MainActivity.runtime(context))
            // Start paused and draw only while the box is on a visible window (Glassworks, Dec 2026: a box reopened while the screen was
            // off kept drawing): onWindowVisibilityChanged switches it on when the box is shown and off when the screen goes dark.
            s.setActive(false)
            view.setSession(s)
            session = s
            if (isAttachedToWindow && windowVisibility == View.VISIBLE) s.setActive(true)
            s.loadUri(url)
            Kiosk.log("native", "island for $label: started")
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            try { session?.setActive(visibility == View.VISIBLE) } catch (e: Exception) { }
        }

        /** The engine's content process went away: open again after a calm wait, three times at most. */
        private fun gone(how: String) {
            Kiosk.log("native", "island for $label: the browser engine $how")
            Kiosk.main.post {
                if (closed) return@post
                try { view.releaseSession(); session?.close() } catch (e: Exception) { }
                session = null
                if (++crashes <= 3) Kiosk.main.postDelayed({ if (!closed) open() }, 5_000L * crashes)
            }
        }

        /**
         * This box's picture for a screen capture (issue #33): a software canvas can't draw a GeckoView, so it came out solid white.
         * [ok] gets the engine's own picture of the box, [fail] is called when there is none. Main thread.
         */
        fun capture(ok: (Bitmap) -> Unit, fail: () -> Unit) {
            if (closed || session == null || width <= 0 || height <= 0) { fail(); return }
            try { view.capturePixels().accept({ b -> if (b != null) ok(b) else fail() }, { fail() }) } catch (e: Exception) { fail() }
        }

        /** What a capture shows when the engine gave no picture: the pane background and a plain label, never white. */
        fun drawPlaceholder(canvas: Canvas, at: RectF) {
            canvas.drawRect(at, Paint().apply { color = background })
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (Color.red(background) + Color.green(background) + Color.blue(background) > 384) Color.DKGRAY else Color.LTGRAY   // Color.luminance needs Android 7
                textSize = 22f; textAlign = Paint.Align.CENTER
            }
            canvas.drawText("browser box (not captured)", at.centerX(), at.centerY(), text)
        }

        fun close() {
            if (closed) return
            closed = true
            try { view.releaseSession(); session?.close() } catch (e: Exception) { }
            session = null
            Kiosk.log("native", "island for $label: closed")
        }
    }

    /** A widget drawn entirely in an island ([why] is the reason the native code gave, for the diary). */
    class Island(spec: Map<String, Any?>, ctx: Context, host: PaneView, why: String) : PaneView.Native(spec, FrameLayout(ctx)) {
        private val box: Box? = host.io.islandUrl(host.paneId, id)?.let { Box(ctx, it, "$id (${spec.str("type")}: $why)", host.paneBackground) }

        init {
            if (box != null) (view as FrameLayout).addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            else host.onUnsupported("${spec.str("type")}: $why")            // no browser box here (tests, no login): the whole pane goes to the web player
        }

        override fun destroy() { box?.close() }
    }

    /** The browser boxes shown under [root], for a screen capture. */
    fun boxesIn(root: View): List<Box> {
        val out = ArrayList<Box>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is Box) { out.add(v); return }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    /** The colour a box shows before its page draws: the pane's background (transparent pages are not a thing in this engine). */
    fun background(pane: Map<String, Any?>): Int = try { PaneLook.background(pane) } catch (e: Exception) { Color.BLACK }
}
