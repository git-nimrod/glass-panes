package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.View
import android.widget.FrameLayout
import com.nimrod.mirrorkiosk.Kiosk
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView

/**
 * The ha_dashboard widget drawn natively (player/dashboard.js is the web version): a Home Assistant dashboard view in the widget's
 * box, drawn card by card with Android views by Vitro (Glassworks' native Lovelace renderer, compiled into the app), with no browser.
 * It has its own connection to Home Assistant, signed in with the display's login, and follows only the entities its view shows.
 *
 * Exactly like the player or not at all: a view with a card Vitro cannot draw itself, or a dashboard Home Assistant makes up on the fly
 * (no saved config), is drawn by Home Assistant's own frontend in a browser box over the widget instead (PaneIsland), as the player does. Options: zoom, hide_header (Vitro's tab row), transparent (no page background, cards keep theirs), dark.
 */
object PaneDashboard {
    /** The player's check of a dashboard address (dashboard.js PATH): lovelace/0, dashboard-mirror/home, ang-day. */
    private val PATH = Regex("^[a-z0-9][a-z0-9_-]*(/[A-Za-z0-9_-]+)?$")

    fun cleanPath(raw: Any?): String? = (raw as? String)?.trim('/')?.takeIf { PATH.matches(it) }

    /** The options the native dashboard handles; NativeSupport sends any other to the web player. */
    val OPTIONS = setOf("path", "zoom", "fit", "hide_header", "transparent", "dark")

    /** null when the widget can be drawn natively before its dashboard is fetched (an empty or bad address shows the player's note). */
    fun problem(w: Map<String, Any?>): String? =
        if (cleanPath(w["options"].obj()["path"]) == null) "ha_dashboard: no dashboard view picked" else null

    /**
     * A context whose screen is the widget's box with [zoom] glass pixels per CSS pixel: Vitro's sizes are in dp, so its cards lay out
     * as Home Assistant's frontend does in a frame of box / zoom CSS pixels, and are DRAWN at the glass's full resolution. (Until Nov 29
     * they were drawn at 1 px per CSS pixel and the finished view was scaled up by the zoom, which blurred text and icons on the
     * mirror, owner: "a bit out of focus".) The column count comes from VitroView.layoutWidthOverridePx, since Android 6 keeps the real
     * screen's width in these display metrics.
     */
    @Suppress("DEPRECATION")
    private class BoxContext(base: Context, w: Int, h: Int, zoom: Float) : ContextWrapper(base) {
        private val res: Resources = run {
            val dpi = Math.round(DisplayMetrics.DENSITY_MEDIUM * zoom)
            val m = DisplayMetrics().apply {
                setTo(base.resources.displayMetrics)
                density = zoom; scaledDensity = zoom; densityDpi = dpi
                widthPixels = w; heightPixels = h
                xdpi = dpi.toFloat(); ydpi = xdpi
            }
            val c = Configuration(base.resources.configuration).apply {
                densityDpi = dpi; screenWidthDp = Math.round(w / zoom); screenHeightDp = Math.round(h / zoom); fontScale = 1f
            }
            Resources(base.assets, m, c)
        }
        override fun getResources(): Resources = res
    }

    /**
     * Fitting a dashboard to its box (option `fit`, on for panes made with New pane > A dashboard): the largest zoom, up to the widget's
     * own `zoom` (or 2), at which the whole view fits the box without being cut off at the bottom, never below [MIN_FIT]. Each try lays
     * the cards out again for the box / zoom and draws them at the glass's full resolution (never a picture scaled up), so a fitted
     * dashboard is as sharp as one at a fixed zoom. Pure, so it is unit-tested: feed it each try's measured height, it says the next.
     */
    class FitSearch(val maxZoom: Float, val boxH: Int, val minZoom: Float = MIN_FIT, val maxTries: Int = 6) {
        private var lo = -1f                     // the largest zoom seen to fit
        private var hi = -1f                     // the smallest zoom seen not to fit
        private var tries = 0
        var done = false; private set

        /** The zoom at [zoom] measured [heightPx] tall: the next zoom to try, or the one to keep ([done]). */
        fun next(zoom: Float, heightPx: Int): Float {
            tries++
            if (heightPx <= boxH) lo = maxOf(lo, zoom) else hi = if (hi < 0) zoom else minOf(hi, zoom)
            val guess: Float? = when {
                lo >= maxZoom - 0.01f -> null                                                // fits at the biggest: done
                hi > 0 && hi <= minZoom + 0.01f -> null                                      // too tall even at the smallest
                lo > 0 && hi > 0 -> if (hi - lo < 0.05f) null else (lo + hi) / 2            // between a fit and a miss
                hi > 0 -> (zoom * boxH / heightPx.toFloat() * 0.98f).coerceIn(minZoom, hi - 0.01f)    // only misses so far
                else -> (zoom * minOf(1.3f, boxH / heightPx.toFloat())).coerceIn(lo + 0.01f, maxZoom) // only fits so far: grow
            }
            if (guess == null || tries >= maxTries) { done = true; return if (lo > 0) lo else minZoom }
            return Math.round(guess * 100) / 100f
        }
    }

    const val MIN_FIT = 0.75f

    class Dashboard(spec: Map<String, Any?>, private val ctx: Context, private val host: PaneView) : PaneView.Native(spec, FrameLayout(ctx)) {
        private val path = cleanPath(opts["path"]) ?: ""
        private val fit = opts["fit"] == true
        private val maxZoom = ((opts.num("zoom") ?: if (fit) 2.0 else 1.0).coerceIn(0.5, 2.0)).toFloat()
        private val boxW = (spec.num("w") ?: 1080.0).toInt().coerceAtLeast(1)       // glass pixels: drawn at full resolution
        private val boxH = (spec.num("h") ?: 1920.0).toInt().coerceAtLeast(1)
        private val main = Handler(Looper.getMainLooper())
        private val store = EntityStore()
        // the zoom this dashboard was last fitted at in a box this size (kept across restarts): start there, not at the top
        private val fitKey = "dash_fit:" + path + ":" + boxW + "x" + boxH
        private val remembered: Float? = if (!fit) null else try {
            Kiosk.prefs(ctx).getFloat(fitKey, 0f).takeIf { it in MIN_FIT..maxZoom }
        } catch (e: Exception) { null }
        private var zoom = remembered ?: maxZoom
        private var vctx = BoxContext(ctx, boxW, boxH, zoom)
        private var client: HaDashboardClient? = null
        @Volatile private var closed = false
        private var shown = false
        private val login: Pair<String, String>? = host.io.haLogin()
        private var viewPath: String? = null
        private var config: DashboardConfig? = null
        private var catalog: ThemeCatalog? = null
        private var resources: List<LovelaceResource> = emptyList()
        private var search: FitSearch? = null
        private val measure = Runnable { fitStep() }
        private val recheck = Runnable { if (!closed && fit) { search = FitSearch(maxZoom, boxH); fitStep() } }
        private var vitro = makeVitro()

        init {
            (view as FrameLayout).apply {
                clipChildren = true
                addView(vitro, FrameLayout.LayoutParams(boxW, boxH))
            }
            start()
        }

        /** A Vitro view drawn at the current [zoom] (its context's density), wired to this widget. */
        private fun makeVitro(): VitroView {
            val cardCtx = vctx
            val v = VitroView(cardCtx, store, 0x00000000)
            v.hideHeader = opts["hide_header"] != false
            v.seeThrough = opts["transparent"] != false
            v.layoutWidthOverridePx = boxW                             // the box (in dp: box / zoom), not the screen, sets HA's columns
            if (opts["dark"] != false) v.darkMode = true               // off: Android's own light/dark, as the player follows the system
            v.alpha = if (shown) 1f else 0f
            v.hideStatus()
            v.onViewSelected = { cfg ->
                // a card that would need a browser island: Home Assistant's own frontend draws this dashboard instead, in a box
                val islands = CompatChecker.islands(cfg, IslandScripts.of(v.resourcesList))
                if (islands.isNotEmpty()) {
                    val types = islands.map { it.verdict.type }.distinct().take(3).joinToString(", ")
                    main.post { toIsland("cards only the browser draws ($types)") }
                } else {
                    val refs = if (CardRouter.followsAllEntities(cfg)) emptySet() else CardRouter.referencedEntities(cfg)
                    client?.subscribeViewEntities(refs)
                }
            }
            v.contextFactory = { theme ->
                val base = login?.first.orEmpty()
                VitroCardContext(
                    context = cardCtx,
                    haBase = base,
                    store = store,
                    theme = theme,
                    resources = v.resourcesList,
                    accessToken = { login?.second },
                    haConfig = { client?.haConfig ?: org.json.JSONObject() },
                    haUser = { client?.currentUser ?: org.json.JSONObject() },
                    callService = { domain, service, data, target -> client?.callService(domain, service, data, target) },
                    callWs = { msg, done -> client?.callWs(msg, done) ?: done(false, null, null) },
                    navigate = { _ -> },                               // a mirror pane stays on its view
                    openMoreInfo = { _ -> },
                    fetchHistory = { ids, hours, done -> client?.fetchHistory(ids, hours, done) },
                    subscribeForecast = { id, kind, onForecast -> client?.subscribeForecast(id, kind, onForecast) ?: {} },
                    subscribeTemplate = { tpl, onRendered -> client?.subscribeTemplate(tpl, onRendered) ?: {} },
                )
            }
            return v
        }

        /** The dashboard again at zoom [z]: a new Vitro view at that density, fed what the old one had. */
        private fun redraw(z: Float) {
            if (closed) return
            zoom = z
            vctx = BoxContext(ctx, boxW, boxH, z)
            val old = vitro
            val fresh = makeVitro()
            catalog?.let { fresh.setThemes(it) }
            fresh.resourcesList = resources
            (view as FrameLayout).addView(fresh, FrameLayout.LayoutParams(boxW, boxH))
            config?.let { fresh.setDashboard(it, viewPath) }
            vitro = fresh
            (view as FrameLayout).removeView(old)
            old.resetForServer()
        }

        /** One step of the fit: measure the view on screen, then keep this zoom or draw at the next one and measure again. */
        private fun fitStep() {
            val s = search ?: return
            if (closed || s.done) return
            val h = vitro.contentHeightPx()
            if (h <= 0) { main.postDelayed(measure, 500); return }
            val next = s.next(zoom, h)
            if (kotlin.math.abs(next - zoom) > 0.005f) redraw(next)
            if (s.done) {
                Kiosk.log("native", "dashboard $path: fitted at zoom " + String.format(java.util.Locale.ROOT, "%.2f", next))
                try { Kiosk.prefs(ctx).edit().putFloat(fitKey, next).apply() } catch (e: Exception) { }
                main.removeCallbacks(recheck)
                main.postDelayed(recheck, 10 * 60_000L)            // cards that grow later (a busier calendar) get a new fit
            } else main.postDelayed(measure, 700)
        }

        /** A new or changed dashboard: fit it from the top again once its cards have had a moment to fill in. */
        private fun startFit() {
            if (!fit) return
            main.removeCallbacks(measure)
            if (remembered != null && zoom == remembered) { main.postDelayed(check, 1500); return }
            search = FitSearch(maxZoom, boxH)
            main.postDelayed(measure, 1500)
        }

        /** Drawn at the remembered zoom: keep it when the view still fits and fills most of the box, else fit from the top. */
        private val check = object : Runnable {
            override fun run() {
                if (closed) return
                val h = vitro.contentHeightPx()
                if (h <= 0) { main.postDelayed(this, 500); return }
                if (h <= boxH && (h >= boxH * 0.85f || zoom >= maxZoom)) {
                    Kiosk.log("native", "dashboard $path: the remembered zoom " + String.format(java.util.Locale.ROOT, "%.2f", zoom) + " still fits")
                    main.removeCallbacks(recheck); main.postDelayed(recheck, 10 * 60_000L)
                } else { search = FitSearch(maxZoom, boxH); fitStep() }
            }
        }

        private fun start() {
            val (base, token) = login ?: return host.onUnsupported("the dashboard needs the display's login")
            val (dash, vp) = LovelaceParser.parseRoute("$base/$path")
            viewPath = vp
            Kiosk.log("native", "dashboard $path: connecting")
            val c = HaDashboardClient(
                haBase = base,
                tokenProvider = { _, done -> done(token) },
                store = store,
                listener = object : HaDashboardClient.Listener {
                    private fun post(block: () -> Unit) { main.post { if (!closed) block() } }
                    override fun onResources(resources: List<LovelaceResource>) = post { this@Dashboard.resources = resources; vitro.resourcesList = resources }
                    override fun onThemes(catalog: ThemeCatalog) = post { this@Dashboard.catalog = catalog; vitro.setThemes(catalog) }
                    // the player shows the cards in Home Assistant's default theme, not the display user's own pick (dashboard.js)
                    override fun onUserTheme(themeName: String?, dark: Boolean?) {}
                    override fun onDashboardConfig(urlPath: String?, config: DashboardConfig) = post {
                        this@Dashboard.config = config
                        vitro.setConnectionBanner(null)
                        vitro.setDashboard(config, this@Dashboard.viewPath)
                        client?.dashboardShown()
                        if (!shown) { shown = true; vitro.animate().alpha(1f).setDuration(600).start() }
                        Kiosk.log("native", "dashboard $path: shown")
                        startFit()
                    }
                    override fun onDashboardConfigFailed(urlPath: String?, code: String) {
                        if (code == HaDashboardClient.DISCONNECTED || code == HaDashboardClient.SEND_FAILED) return
                        // no saved config: Home Assistant's frontend makes this dashboard up itself, which only the web player can show
                        post { toIsland("no saved cards ($code)") }
                    }
                    override fun onAuthRequired() = post { host.onUnsupported("Home Assistant refused the display's login for the dashboard $path") }
                    override fun onDisconnected(reason: String) = post { if (shown) vitro.setConnectionBanner("Connection lost. Reconnecting…") }
                },
            )
            client = c
            c.start(dash)
        }

        private var island: PaneIsland.Box? = null

        /** Home Assistant's own frontend draws this dashboard instead, in a browser box over the widget; the rest of the pane stays native. */
        private fun toIsland(why: String) {
            if (island != null || closed) return
            closed = true
            client?.close(); client = null
            val url = host.io.islandUrl(host.paneId, id) ?: return host.onUnsupported("the dashboard $path: $why")
            Kiosk.log("native", "dashboard $path: in a browser box ($why)")
            val box = PaneIsland.Box(view.context, url, "$id (dashboard $path: $why)", host.paneBackground)
            island = box
            (view as FrameLayout).removeView(vitro)
            (view as FrameLayout).addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }

        override fun destroy() {
            main.removeCallbacks(measure); main.removeCallbacks(recheck); main.removeCallbacks(check)
            island?.close()
            closed = true
            client?.close()
            client = null
            vitro.resetForServer()
        }
    }
}
