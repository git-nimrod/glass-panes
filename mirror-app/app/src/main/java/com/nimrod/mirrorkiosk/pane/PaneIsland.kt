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
import android.view.Gravity
import android.util.TypedValue
import android.widget.TextView
import com.nimrod.mirrorkiosk.Kiosk
import com.nimrod.mirrorkiosk.MainActivity
import com.nimrod.mirrorkiosk.Origins
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.island.VitroIslandServer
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
    /** Something a browser engine draws on the pane, which a screen capture asks for its own picture (a software canvas draws it white). */
    interface Shot {
        val asView: View
        /** [ok] gets the engine's picture, [fail] is called when there is none. Main thread. */
        fun capture(ok: (Bitmap) -> Unit, fail: () -> Unit)
        /** What a capture shows when the engine gave no picture: never white. */
        fun drawPlaceholder(canvas: Canvas, at: RectF)
    }

    /** A labelled placeholder on [background] (shared by [Box] and Vitro's island pages). */
    internal fun placeholder(canvas: Canvas, at: RectF, background: Int) {
        canvas.drawRect(at, Paint().apply { color = background })
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (Color.red(background) + Color.green(background) + Color.blue(background) > 384) Color.DKGRAY else Color.LTGRAY   // Color.luminance needs Android 7
            textSize = 22f; textAlign = Paint.Align.CENTER
        }
        canvas.drawText("browser box (not captured)", at.centerX(), at.centerY(), text)
    }

    class Box(ctx: Context, private val url: String, private val label: String, private val background: Int) : FrameLayout(ctx), Shot {
        override val asView: View get() = this
        private val view = GeckoView(ctx)
        private var session: GeckoSession? = null
        private var crashes = 0
        private var closed = false
        private var owed = false                            // its browser went away while the screen was off: opened when the screen is back
        /** Is there a picture on the glass? (public issue #66: black after the screen came back on, until a tap) */
        private val watch = BoxWatch(ctx, view, label, reload = { session?.reload() }, reopen = { reopen() }, drew = { crashes = 0 })

        init {
            setBackgroundColor(background)
            view.coverUntilFirstPaint(background)           // no white flash on a mirror
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            open()
        }

        private val onGlass: Boolean get() = isAttachedToWindow && windowVisibility == View.VISIBLE && BoxScreen.lit

        /** The screen went off or came back on; the window's visibility doesn't say so on Android 6 (see [BoxScreen]). */
        private val screen: (Boolean) -> Unit = { on ->
            watch.screen(on)
            try { session?.setActive(onGlass) } catch (e: Exception) { }
            seen(onGlass && isShown)
        }
        override fun onAttachedToWindow() { super.onAttachedToWindow(); if (!closed) BoxScreen.add(screen) }
        override fun onDetachedFromWindow() { BoxScreen.remove(screen); super.onDetachedFromWindow() }

        private fun open(watched: Boolean = true) {
            owed = false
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
                override fun onCrash(session: GeckoSession) = gone(session, "crashed")
                override fun onKill(session: GeckoSession) = gone(session, "was stopped")
            }
            s.open(MainActivity.runtime(context))
            // Start paused and draw only while the box is on a visible window (Glassworks, Dec 2026: a box reopened while the screen was
            // off kept drawing): onWindowVisibilityChanged and [screen] switch it on when the box is shown and off when the screen goes dark.
            s.setActive(false)
            view.setSession(s)
            session = s
            if (onGlass) s.setActive(true)
            s.loadUri(url)
            Kiosk.log("native", "island for $label: started")
            if (isSeen && watched) watch.start(newPage = true)
        }

        /** Its browser session closed and a new one opened. The BoxWatch steps go on where they were. */
        private fun reopen() {
            if (closed) return
            drop()
            open(watched = false)
        }

        /** Start this box over (the Reload page button). */
        fun restart() {
            if (closed) return
            watch.stop()
            drop()
            crashes = 0
            if (onGlass) open() else owed = true
        }

        private fun drop() {
            try { view.releaseSession(); session?.close() } catch (e: Exception) { }
            session = null
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            val on = visibility == View.VISIBLE && BoxScreen.lit
            try { session?.setActive(on) } catch (e: Exception) { }
            seen(on && isShown)
        }

        /** Its widget or its pane was hidden or shown ("show when" rules): that takes the surface away and gives a new one too. */
        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            seen(onGlass && isShown)
        }

        private var isSeen = false
        private fun seen(on: Boolean) {
            if (closed || on == isSeen) return
            isSeen = on
            if (!on) { watch.stop(); return }
            if (session == null && owed) { crashes = 0; open() } else if (session != null) watch.start(newPage = false)
        }

        /** The engine's content process went away: open again after a calm wait, three times at most in a row (a picture on the glass
         *  starts the count again). With the screen off it waits for the screen: nobody is looking, and a night of low memory used to
         *  use up the three tries. */
        private fun gone(which: GeckoSession, how: String) {
            Kiosk.log("native", "island for $label: the browser engine $how")
            Kiosk.main.post {
                if (closed || which !== session) return@post
                watch.stop()
                drop()
                if (!onGlass) { owed = true; return@post }
                if (++crashes <= 3) Kiosk.main.postDelayed({ if (!closed && session == null) { if (onGlass) open() else owed = true } }, 5_000L * crashes)
                else owed = true                            // no more tries now: the next time the screen comes on
            }
        }

        /**
         * This box's picture for a screen capture (issue #33): a software canvas can't draw a GeckoView, so it came out solid white.
         * [ok] gets the engine's own picture of the box, [fail] is called when there is none. Main thread.
         */
        override fun capture(ok: (Bitmap) -> Unit, fail: () -> Unit) {
            if (closed || session == null || width <= 0 || height <= 0) { fail(); return }
            try { view.capturePixels().accept({ b -> if (b != null) ok(b) else fail() }, { fail() }) } catch (e: Exception) { fail() }
        }

        /** What a capture shows when the engine gave no picture: the pane background and a plain label, never white. */
        override fun drawPlaceholder(canvas: Canvas, at: RectF) = placeholder(canvas, at, background)

        fun close() {
            if (closed) return
            closed = true
            BoxScreen.remove(screen)
            watch.stop()
            drop()
            Kiosk.log("native", "island for $label: closed")
        }
    }

    /**
     * Vitro's own islands (owner, Dec 11 2026: yes, behind the memory guard, at most [MAX] on the mirror): a dashboard card Vitro can't
     * draw (a custom card's script) gets a small page of its own that runs only that card, served by Vitro's loopback island server,
     * instead of Home Assistant's whole frontend drawing the dashboard in a [Box]. Such a page costs about 24 MB; HA's frontend costs
     * several times that. A dashboard whose view needs more pages than are left ([budgetFor]), or any while memory has stayed
     * critical, goes to the [Box] as before. Main thread, except the server's reads of [login] and the resources.
     */
    object VitroPages {
        /** Island pages on the whole mirror, every dashboard and card widget together. */
        const val MAX = 4

        private val held = HashMap<Any, Int>()
        private var open = 0

        /** What every dashboard on the mirror shares: one Home Assistant, signed in with the display's login. */
        @Volatile var login: Pair<String, String>? = null
        private val resources = java.util.concurrent.ConcurrentHashMap<Any, List<String>>()
        private var server: VitroIslandServer? = null

        /** The pages [owner] (one dashboard widget) may open for the view it is opening: what the others don't hold, none while memory stays critical. */
        fun budgetFor(owner: Any): Int = budget(held.entries.filter { it.key !== owner }.map { it.value }, Kiosk.skipBoxes)

        /** The pages a dashboard may open when the others hold [others], none while memory stays [critical]. Pure (tested). */
        fun budget(others: Collection<Int>, critical: Boolean): Int = if (critical) 0 else (MAX - others.sum()).coerceAtLeast(0)

        /** [owner]'s view on screen opens [pages] island pages (0: none). */
        fun hold(owner: Any, pages: Int) { if (pages > 0) held[owner] = pages else held.remove(owner) }

        /** [owner] closed or went to a [Box]: its pages go back. */
        fun release(owner: Any) { held.remove(owner); resources.remove(owner) }

        /** The Lovelace resource addresses [owner]'s dashboard loads: the island server proxies only what is under them, /local/ and /hacsfiles/. */
        fun setResources(owner: Any, urls: List<String>) { resources[owner] = urls }

        /** The one loopback island server, started with the first island page. */
        fun server(ctx: Context): VitroIslandServer = server ?: VitroIslandServer(
            session = { login.let { (it?.first) to (it?.second) } },
            log = { msg -> android.util.Log.d("MirrorKiosk", "island server: " + msg.take(160)) },     // logcat only: it can be chatty
            resources = { resources.values.flatten().distinct() },
            portMemory = object : VitroIslandServer.PortMemory {
                override fun load(): Int = Kiosk.prefs(ctx).getInt("vitro_island_port", 0)
                override fun save(port: Int) { Kiosk.prefs(ctx).edit().putInt("vitro_island_port", port).apply() }
            },
            fonts = { name -> if (name == "inter.ttf") dev.glassworks.ui.Inter.fileBytes(ctx.applicationContext) else null },
        ).also { server = it }

        /** A new island page, or null past [MAX] open (Vitro then shows the card's name in its spot). [gone]: its content process died. */
        fun open(ctx: Context, server: VitroIslandServer, background: Int, gone: (Page) -> Unit): Page? {
            if (open >= MAX) { Kiosk.log("native", "vitro island: $MAX pages already open on this mirror, none more"); return null }
            open++
            return GeckoPage(ctx, server, background, gone) { open-- }
        }

        /** The pages open now, for the status page and tests. */
        val pagesOpen: Int get() = open
    }

    /** One island page in the app's browser engine, held to the island server's own island documents. */
    private class GeckoPage(ctx: Context, private val server: VitroIslandServer, private val background: Int, private val gone: (Page) -> Unit,
                            private val closed: () -> Unit) : Page {
        private val session = GeckoSession()
        private var ended = false
        private var shown = false                 // Vitro has its view on screen (setActive)
        private var lit = false                   // on a window Android is showing
        private var loaded = false
        private val gv = object : GeckoView(ctx), Shot {
            override fun onWindowVisibilityChanged(visibility: Int) {
                super.onWindowVisibilityChanged(visibility)
                lit = visibility == View.VISIBLE
                look(newPage = false)
            }
            override val asView: View get() = this
            override fun capture(ok: (Bitmap) -> Unit, fail: () -> Unit) {
                if (ended || width <= 0 || height <= 0) { fail(); return }
                try { capturePixels().accept({ b -> if (b != null) ok(b) else fail() }, { fail() }) } catch (e: Exception) { fail() }
            }
            override fun drawPlaceholder(canvas: Canvas, at: RectF) = placeholder(canvas, at, this@GeckoPage.background)   // not the view's own background (a Drawable)
        }
        override val view: View get() = gv
        /** The same look at the glass as [Box] (#66). Starting over is Vitro's own job, when the page's process dies. */
        private val watch = BoxWatch(ctx, gv, "a dashboard card", reload = { if (!ended) session.reload() }, reopen = null, drew = { })

        private fun look(newPage: Boolean) {
            if (!ended && shown && loaded && lit && BoxScreen.lit) watch.start(newPage) else watch.stop()
        }

        /** The screen went off or came back on, which Android 6 doesn't tell a window that shows over the lock screen ([BoxScreen]). */
        private val screen: (Boolean) -> Unit = { on ->
            watch.screen(on)
            try { session.setActive(shown && on) } catch (e: Exception) { }
            look(newPage = false)
        }

        init {
            gv.coverUntilFirstPaint(background)
            session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                // only island documents of this app's island server: a card's link would load another site at card size, with no way back
                override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
                    val ok = request.uri == "about:blank" || server.isIslandPage(request.uri)
                    if (!ok) { Kiosk.blockedLoads++; Kiosk.log("blocked_load", "vitro island: " + (Origins.of(request.uri) ?: "not a web address")) }
                    return GeckoResult.fromValue(if (ok) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
                }
            }
            session.permissionDelegate = object : GeckoSession.PermissionDelegate {
                override fun onContentPermissionRequest(session: GeckoSession, perm: GeckoSession.PermissionDelegate.ContentPermission): GeckoResult<Int> =
                    GeckoResult.fromValue(if (perm.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE)
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                override fun onMediaPermissionRequest(session: GeckoSession, uri: String, video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                                                      audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?, callback: GeckoSession.PermissionDelegate.MediaCallback) = callback.reject()
            }
            session.contentDelegate = object : GeckoSession.ContentDelegate {
                // Vitro builds the card again with a new page, and gives the card up (HA's frontend draws the view) if it keeps dying
                override fun onCrash(session: GeckoSession) { Kiosk.log("native", "vitro island: the browser engine crashed"); Kiosk.main.post { gone(this@GeckoPage) } }
                override fun onKill(session: GeckoSession) { Kiosk.log("native", "vitro island: the browser engine was stopped"); Kiosk.main.post { gone(this@GeckoPage) } }
            }
            session.open(MainActivity.runtime(ctx))
            session.setActive(false)                  // Vitro switches it on while its view is on screen (setActive)
            gv.setSession(session)
            BoxScreen.add(screen)
        }

        override fun load(url: String) { if (!ended) { session.loadUri(url); loaded = true; look(newPage = true) } }
        override fun setActive(active: Boolean) {
            if (ended) return
            try { session.setActive(active && BoxScreen.lit) } catch (e: Exception) { }
            if (active != shown) { shown = active; look(newPage = false) }
        }
        override fun close() {
            if (ended) return
            ended = true
            BoxScreen.remove(screen)
            watch.stop()
            try { gv.releaseSession(); session.close() } catch (e: Exception) { }
            closed()
        }
    }

    /** A widget drawn entirely in an island ([why] is the reason the native code gave, for the diary). */
    class Island(spec: Map<String, Any?>, ctx: Context, host: PaneView, why: String) : PaneView.Native(spec, FrameLayout(ctx)) {
        /** Memory has stayed critical (MemoryWatch.skipBoxes, owner's call Dec 11, 2026): no browser for this widget on this pane. */
        val paused = Kiosk.skipBoxes && host.io.islandUrl(host.paneId, id) != null
        private val box: Box? = if (paused) null else host.io.islandUrl(host.paneId, id)?.let { Box(ctx, it, "$id (${spec.str("type")}: $why)", host.paneBackground) }

        init {
            val fill = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            when {
                box != null -> (view as FrameLayout).addView(box, fill)
                paused -> (view as FrameLayout).addView(pausedNote(ctx, "$id (${spec.str("type")}: $why)"), fill)
                else -> host.onUnsupported("${spec.str("type")}: $why")      // no browser box here (tests, no login): the whole pane goes to the web player
            }
        }

        override fun destroy() { box?.close() }
    }

    /**
     * What goes in a widget's spot instead of a browser box while memory stays critical (Kiosk.skipBoxes): a quiet note, said in the
     * diary. Once memory recovers, MainActivity's memory watch redraws the pane on screen ([hasPaused]), which gives it its box back.
     */
    fun pausedNote(ctx: Context, what: String): View {
        Kiosk.log("memory", "paused $what: memory has stayed critical")
        return TextView(ctx).apply {
            tag = PAUSED
            text = "Paused to save memory"
            setTextColor(Color.argb(90, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f)
            gravity = Gravity.CENTER
        }
    }

    private const val PAUSED = "gp-paused-to-save-memory"

    /** True when a widget under [root] shows the [pausedNote]. */
    fun hasPaused(root: View): Boolean {
        if (root.tag == PAUSED) return true
        if (root is ViewGroup) for (i in 0 until root.childCount) if (hasPaused(root.getChildAt(i))) return true
        return false
    }

    /** The browser boxes and Vitro island pages shown under [root], for a screen capture. */
    fun boxesIn(root: View): List<Shot> {
        val out = ArrayList<Shot>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is Shot) { out.add(v); return }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    /** The colour a box shows before its page draws: the pane's background (transparent pages are not a thing in this engine). */
    fun background(pane: Map<String, Any?>): Int = try { PaneLook.background(pane) } catch (e: Exception) { Color.BLACK }
}
