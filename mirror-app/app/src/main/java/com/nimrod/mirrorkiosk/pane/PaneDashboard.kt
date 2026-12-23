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
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.IslandLook
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.cardFailedInIsland
import dev.glassworks.engine.vitro.ui.islandPagesGone
import dev.glassworks.engine.vitro.ui.leaveForFrontend
import dev.glassworks.engine.vitro.ui.matchedNeedFrontend
import dev.glassworks.engine.vitro.ui.svgNeedsFrontend

/**
 * The ha_dashboard widget drawn natively (player/dashboard.js is the web version): a Home Assistant dashboard view in the widget's
 * box, drawn card by card with Android views by Vitro (Glassworks' native Lovelace renderer, compiled into the app), with no browser.
 * It has its own connection to Home Assistant, signed in with the display's login, and follows only the entities its view shows.
 *
 * Exactly like the player or not at all: a custom card Vitro has no native version of runs in a small island page of its own (Vitro's
 * islands, at most PaneIsland.VitroPages.MAX on the mirror, none while memory stays critical). A view that needs more of those than
 * are left, a card or option Vitro cannot draw at all, or a dashboard Home Assistant makes up on the fly (no saved config), is drawn by
 * Home Assistant's own frontend in a browser box over the widget instead (PaneIsland.Box), as the player does. Options: zoom, hide_header (Vitro's tab row), transparent (no page background, cards keep theirs), dark.
 *
 * The ha_card widget is the same thing for ONE card from the user's own dashboards (`options.card`, its Lovelace config): Vitro gets a
 * one-view dashboard holding it ([cardDashboard]) and no dashboard of Home Assistant's is loaded, only its themes and resources.
 */
object PaneDashboard {
    /** The player's check of a dashboard address (dashboard.js PATH): lovelace/0, dashboard-mirror/home, ang-day. */
    private val PATH = Regex("^[a-z0-9][a-z0-9_-]*(/[A-Za-z0-9_-]+)?$")

    fun cleanPath(raw: Any?): String? = (raw as? String)?.trim('/')?.takeIf { PATH.matches(it) }

    /** The options the native dashboard handles; NativeSupport sends any other to the web player. */
    val OPTIONS = setOf("path", "zoom", "fit", "hide_header", "transparent", "dark")

    /** The options the native ha_card widget handles (one Lovelace card from the user's own dashboards, drawn by Vitro). */
    val CARD_OPTIONS = setOf("card", "templates", "theme", "zoom", "fit", "transparent", "dark", "source")   // source: where the builder picked it, unused here

    /** null when the widget can be drawn natively before its dashboard is fetched (an empty or bad address shows the player's note). */
    fun problem(w: Map<String, Any?>): String? =
        if (cleanPath(w["options"].obj()["path"]) == null) "ha_dashboard: no dashboard view picked" else null

    /** null when an ha_card widget has a card to draw: a Lovelace card config with a type. */
    fun cardProblem(w: Map<String, Any?>): String? =
        if (cardOf(w["options"].obj()) == null) "ha_card: no card picked" else null

    /** Whether a view that settled [was] px tall and is now [now] px needs fitting again: it no longer fits, or it left room to grow. Pure (tested). */
    fun refit(was: Int, now: Int, boxH: Int, atMax: Boolean): Boolean =
        now > 0 && kotlin.math.abs(now - was) > 2 && (now > boxH || (now < boxH * 0.85f && !atMax))

    private fun cardOf(opts: Map<String, Any?>): Map<String, Any?>? =
        opts["card"].obj().takeIf { (it["type"] as? String).orEmpty().isNotBlank() }

    /**
     * The dashboard Vitro is given for an ha_card widget: one panel view holding the card (a panel view gives its one card the
     * whole width, as the widget's box does), with the widget's theme on the view, and the source dashboard's
     * `button_card_templates` at the top, where button-card looks for them. Other template keys in `templates` (decluttering-card's)
     * are left out: Vitro has no native decluttering-card, so such a card goes to the browser box anyway. Pure (unit-tested).
     */
    fun cardDashboard(opts: Map<String, Any?>): Map<String, Any?>? {
        val card = cardOf(opts) ?: return null
        val view = LinkedHashMap<String, Any?>()
        view["type"] = "panel"
        view["cards"] = listOf(card)
        (opts["theme"] as? String)?.takeIf { it.isNotBlank() }?.let { view["theme"] = it }
        val out = LinkedHashMap<String, Any?>()
        out["views"] = listOf(view)
        opts["templates"].obj()["button_card_templates"].obj().takeIf { it.isNotEmpty() }?.let { out["button_card_templates"] = it }
        return out
    }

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

    /** The app's browser engine draws one CSS pixel as one glass pixel for the player's address (MainActivity.runtime). */
    private const val ENGINE_RATIO = 1f
    private const val RECHECK_MS = 10 * 60_000L

    /**
     * ha_card's narrowing, as the player does it (dashboard.js): a card that keeps its shape (a square button-card) is as tall at any
     * zoom, so when even the smallest zoom cuts it off, it is made narrower (centred) until it fits or is a third of the box wide.
     * After a fit that ended at zoom [next] with the card [tall] px in a box [boxH] high, at [narrow] of the box's width: the next width
     * (1: back to full width and stop, because the last narrowing, from [from] px, made it no shorter, as wrapping words do), or null to
     * keep it. Pure (tested).
     */
    fun narrowNext(narrow: Float, from: Int, tall: Int, next: Float, boxH: Int): Float? = when {
        from > 0 && tall >= from - 1 -> 1f
        narrow > 0.34f && next <= MIN_FIT + 0.005f && tall > boxH + 1 -> maxOf(0.33f, narrow * boxH / tall * 0.98f)
        else -> null
    }

    /** Entities one dashboard widget follows beyond its view's own because an island card read them (Glassworks keeps a cap too). */
    const val MAX_EXTRA = 50

    /** The widget's spot. It says when it is on screen or not (the mirror's screen off, another app in front), so the cards can rest. */
    private class Stage(ctx: Context) : FrameLayout(ctx) {
        var onShown: (Boolean) -> Unit = {}
        private fun tell() = onShown(windowVisibility == View.VISIBLE && isShown)
        override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); tell() }
        override fun onVisibilityChanged(changedView: View, visibility: Int) { super.onVisibilityChanged(changedView, visibility); if (isAttachedToWindow) tell() }
    }

    class Dashboard(spec: Map<String, Any?>, private val ctx: Context, private val host: PaneView) : PaneView.Native(spec, Stage(ctx)) {
        /** ha_card: the one card's dashboard ([cardDashboard]); null for ha_dashboard, which loads the view at [path]. */
        private val cardDash: Map<String, Any?>? = if (spec["type"] == "ha_card") cardDashboard(opts) else null
        /** What the log and the browser box call this widget: the dashboard view's address, or "card <its type>". */
        private val path = if (cardDash != null) "card " + cardOf(opts)?.get("type") else cleanPath(opts["path"]) ?: ""
        private val fit = if (spec["type"] == "ha_card") opts["fit"] != false else opts["fit"] == true   // ha_card fits by default
        private val maxZoom = ((opts.num("zoom") ?: if (fit) 2.0 else 1.0).coerceIn(0.5, 2.0)).toFloat()
        private val boxW = (spec.num("w") ?: 1080.0).toInt().coerceAtLeast(1)       // glass pixels: drawn at full resolution
        private val boxH = (spec.num("h") ?: 1920.0).toInt().coerceAtLeast(1)
        private val main = Handler(Looper.getMainLooper())
        private val store = EntityStore()
        // the zoom this dashboard was last fitted at in a box this size (kept across restarts): start there, not at the top
        private val fitKey = "dash_fit:" + (if (cardDash != null) "card:$id" else path) + ":" + boxW + "x" + boxH
        private val remembered: Float? = if (!fit) null else try {
            Kiosk.prefs(ctx).getFloat(fitKey, 0f).takeIf { it in MIN_FIT..maxZoom }
        } catch (e: Exception) { null }
        private var zoom = remembered ?: maxZoom
        // ha_card: the card's width as a part of the box ([narrowNext]), kept with the zoom
        private var narrow: Float = if (cardDash == null || remembered == null) 1f else try {
            Kiosk.prefs(ctx).getFloat("$fitKey:narrow", 1f).coerceIn(0.33f, 1f)
        } catch (e: Exception) { 1f }
        private var narrowFrom = 0
        private var narrowGaveUp = false
        private val drawW: Int get() = maxOf(1, Math.round(boxW * narrow))
        private fun placed() = FrameLayout.LayoutParams(drawW, boxH, android.view.Gravity.CENTER_HORIZONTAL)
        private var vctx = BoxContext(ctx, drawW, boxH, zoom)
        private var client: HaDashboardClient? = null
        @Volatile private var closed = false
        private var shown = false
        private var onScreen = true
        private val login: Pair<String, String>? = host.io.haLogin()
        private var viewPath: String? = null
        private var config: DashboardConfig? = null
        private var catalog: ThemeCatalog? = null
        private var resources: List<LovelaceResource> = emptyList()
        private var search: FitSearch? = null
        private val measure = Runnable { fitStep() }
        private val seeThrough = opts["transparent"] != false
        private var settledH = 0
        // cards that grow later (a busier calendar) get a new fit; the same height as last time changes nothing, so nothing blinks
        private val recheck = Runnable { recheckFit() }
        private fun recheckFit() {
            if (closed || !fit) return
            if (!refit(settledH, vitro.contentHeightPx(), boxH, zoom >= maxZoom - 0.01f)) { main.postDelayed(recheck, RECHECK_MS); return }
            narrowFrom = 0; narrowGaveUp = false; search = FitSearch(maxZoom, boxH); fitStep()
        }
        private fun settle() {
            settledH = 0
            main.removeCallbacks(recheck)
            main.postDelayed({ if (!closed) settledH = vitro.contentHeightPx() }, 1000)      // once the last zoom is laid out
            main.postDelayed(recheck, RECHECK_MS)
        }
        private var vitro = makeVitro()

        init {
            (view as Stage).apply {
                onShown = { on -> onScreen = on; if (!closed) vitro.activityShown = on }
                clipChildren = true
                addView(vitro, placed())
            }
            start()
        }

        /** A Vitro view drawn at the current [zoom] (its context's density), wired to this widget. */
        private fun makeVitro(): VitroView {
            val cardCtx = vctx
            val v = VitroView(cardCtx, store, 0x00000000)
            v.hideHeader = opts["hide_header"] != false
            v.seeThrough = seeThrough
            v.layoutWidthOverridePx = drawW                            // the box (in dp: box / zoom), not the screen, sets HA's columns
            if (opts["dark"] != false) v.darkMode = true               // off: Android's own light/dark, as the player follows the system
            v.alpha = if (shown) 1f else 0f
            v.hideStatus()
            // a view Vitro doesn't draw (a built-in card or option it has no renderer for, such as map or the energy cards, or an SVG
            // or auto-entities row it can't draw as HA does): HA's own frontend draws the dashboard instead, in a browser box
            v.onWebView = { _, reason -> main.post { toIsland(reason) } }
            // Island pages: the view opens only as many as the mirror has left (PaneIsland.VitroPages); a view that needs more goes
            // to HA's frontend in a box (Vitro asks this before it builds a view, and onWebView above takes it from there)
            v.islandBudgetNow = { minOf(v.islands.islandBudget, PaneIsland.VitroPages.budgetFor(this)) }
            v.onViewSelected = { cfg ->
                val pages = IslandBudget.islandCount(cfg, IslandScripts.of(v.resourcesList))
                PaneIsland.VitroPages.hold(this, pages)
                if (pages > 0) Kiosk.log("native", "dashboard $path: $pages card(s) in island pages")
                val refs = if (CardRouter.followsAllEntities(cfg)) emptySet() else CardRouter.referencedEntities(cfg)
                client?.subscribeViewEntities(refs)
            }
            // What every card of this dashboard shares (Vitro's session): the display's Home Assistant and login, and this widget's
            // connection. A mirror pane stays on its view and opens no more-info sheets.
            val base = login?.first.orEmpty()
            login?.let { PaneIsland.VitroPages.login = it }
            val islandServer = if (login != null) PaneIsland.VitroPages.server(ctx.applicationContext) else null
            v.session = VitroSession(
                haBase = base,
                store = store,
                accessToken = { login?.second },
                haConfig = { client?.haConfig ?: org.json.JSONObject() },
                haUser = { client?.currentUser ?: org.json.JSONObject() },
                callService = { domain, service, data, target -> client?.callService(domain, service, data, target) },
                callServiceThen = { domain, service, data, target, done -> client?.callService(domain, service, data, target, done) ?: done(false) },
                callWs = { msg, done -> client?.callWs(msg, done) ?: done(false, null, null) },
                navigate = { _ -> },
                openMoreInfo = { _ -> },
                fetchHistory = { ids, hours, done -> client?.fetchHistory(ids, hours, done) },
                subscribeForecast = { id, kind, onForecast -> client?.subscribeForecast(id, kind, onForecast) ?: {} },
                subscribeTemplate = { tpl, onRendered -> client?.subscribeTemplate(tpl, onRendered) ?: {} },
                subscribeWs = { msg, onEvent, onError -> client?.subscribeWs(msg, onEvent, onError) ?: run { onError(null); {} } },
                subscribeWsFresh = { message, onEvent, onError -> client?.subscribeWsFresh(message, onEvent, onError) ?: run { onError(null); {} } },
                loadDisplay = { ids -> client?.loadDisplayFor(ids) ?: false },
                islandLook = IslandLook(ENGINE_RATIO, if (fit) minOf(MIN_FIT, maxZoom)..maxZoom else null, if (seeThrough) host.paneBackground or 0xFF000000.toInt() else null),
                touch = false,                                             // a mirror has no touch screen
                matchedNeedFrontend = { card, reason -> v.matchedNeedFrontend(card, reason) },   // ends in onWebView (above)
                svgNeedsFrontend = { url, reason -> v.svgNeedsFrontend(url, reason) },
                // Vitro's islands (as Glassworks wires them in its VitroEngine): the loopback server, a page in the app's browser engine,
                // and the island's reports: a card that needs HA's own elements or keeps failing sends its view to HA's frontend
                islandServer = islandServer,
                openIslandPage = { _ ->
                    if (islandServer == null || closed) null
                    else PaneIsland.VitroPages.open(ctx, islandServer, host.paneBackground) { page -> if (!closed && vitro === v) v.islandPagesGone(setOf(page)) }
                },
                needsFrontend = { view, card, tags, owners -> v.cardNeedsFrontend(card, tags, owners, view.resources) },
                islandCardSize = { view, card, size -> v.islandCardSize(card, size, view.serverGen) },
                islandFailed = { view, card, reason -> v.cardFailedInIsland(card, reason, view.resources) },
                // an island's own subscription (its card's subscribeMessage), on this connection only: the island starts it again itself
                subscribeWsStarted = { msg, onStarted, onEvent, onError ->
                    client?.subscribeWs(msg, onEvent, onError, resubscribe = false, onStarted = onStarted) ?: run { onError(null); {} }
                },
                // an island card read an entity its config doesn't name: follow it too (at most MAX_EXTRA per widget)
                watchEntity = { id -> main.post { followExtra(id) } },
                // an island card walks every entity (hass.states): follow them all, or HA's frontend when there are too many for the mirror
                watchAllEntities = { _ -> main.post {
                    if (closed) return@post
                    if (client?.everyEntityTooLarge == true) v.leaveForFrontend() else client?.followEntities(emptySet())
                } },
            )
            return v
        }

        /** The dashboard again at zoom [z]: a new Vitro view at that density, fed what the old one had. */
        private fun redraw(z: Float) {
            if (closed) return
            zoom = z
            vctx = BoxContext(ctx, drawW, boxH, z)
            val old = vitro
            val fresh = makeVitro()
            catalog?.let { fresh.setThemes(it) }
            fresh.resourcesList = resources
            (view as FrameLayout).addView(fresh, placed())
            vitro = fresh
            fresh.activityShown = onScreen
            // the old view's island pages close before the new one opens its own, so the mirror never holds both sets
            (view as FrameLayout).removeView(old)
            old.resetForServer()
            config?.let { fresh.setDashboard(it, viewPath) }
        }

        private val extra = HashSet<String>()

        /** An entity an island card reads that its config doesn't name: followed from now on, [MAX_EXTRA] at most. */
        private fun followExtra(id: String) {
            if (closed || id in extra || extra.size >= MAX_EXTRA) return
            extra += id
            client?.followEntities(setOf(id), additive = true)
        }

        /** One step of the fit: measure the view on screen, then keep this zoom or draw at the next one and measure again. */
        private fun fitStep() {
            val s = search ?: return
            if (closed || s.done) return
            val h = vitro.contentHeightPx()
            if (h <= 0) { main.postDelayed(measure, 500); return }
            val next = s.next(zoom, h)
            if (s.done && cardDash != null && !narrowGaveUp) narrowNext(narrow, narrowFrom, h, next, boxH)?.let { f ->
                if (f >= 1f) narrowGaveUp = true else narrowFrom = h
                narrow = f
                Kiosk.log("native", "dashboard $path: " + if (f >= 1f) "narrower made it no shorter, back to full width" else "too tall even at the smallest zoom, " + Math.round(f * 100) + " % wide")
                search = FitSearch(maxZoom, boxH)
                redraw(if (f >= 1f) zoom else next)
                main.postDelayed(measure, 1000)
                return
            }
            if (kotlin.math.abs(next - zoom) > 0.005f) redraw(next)
            if (s.done) {
                Kiosk.log("native", "dashboard $path: fitted at zoom " + String.format(java.util.Locale.ROOT, "%.2f", next))
                try { Kiosk.prefs(ctx).edit().putFloat(fitKey, next).putFloat("$fitKey:narrow", narrow).apply() } catch (e: Exception) { }
                settle()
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
                    settle()
                } else { search = FitSearch(maxZoom, boxH); fitStep() }
            }
        }

        private fun start() {
            val (base, token) = login ?: return host.onUnsupported("the dashboard needs the display's login")
            val (dash, vp) = if (cardDash != null) null to null else LovelaceParser.parseRoute("$base/$path")
            viewPath = vp
            Kiosk.log("native", "dashboard $path: connecting")
            val c = HaDashboardClient(
                haBase = base,
                tokenProvider = { _, done -> done(HaToken.Ok(token)) },
                store = store,
                listener = object : HaDashboardClient.Listener {
                    private fun post(block: () -> Unit) { main.post { if (!closed) block() } }
                    override fun onResources(resources: List<LovelaceResource>) = post {
                        this@Dashboard.resources = resources; vitro.resourcesList = resources
                        PaneIsland.VitroPages.setResources(this@Dashboard, resources.map { it.url })
                        // ha_card: the card goes on once the Lovelace resources are known (Vitro needs them to tell a custom card's script)
                        if (cardDash != null && config == null) show(LovelaceParser.parseDashboard(org.json.JSONObject(cardDash)))
                    }
                    override fun onThemes(catalog: ThemeCatalog) = post { this@Dashboard.catalog = catalog; vitro.setThemes(catalog) }
                    // the player shows the cards in Home Assistant's default theme, not the display user's own pick (dashboard.js)
                    override fun onUserTheme(themeName: String?, dark: Boolean?) {}
                    override fun onDashboardConfig(urlPath: String?, config: DashboardConfig) = post { show(config) }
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
            // ha_card: no dashboard of Home Assistant's to load (its themes and resources still come), the widget's own one card instead
            if (cardDash != null) c.releaseDashboard()
        }

        private fun show(config: DashboardConfig) {
            this.config = config
            vitro.setConnectionBanner(null)
            vitro.setDashboard(config, viewPath)
            client?.dashboardShown()
            if (!shown) { shown = true; vitro.animate().alpha(1f).setDuration(600).start() }
            Kiosk.log("native", "dashboard $path: shown")
            startFit()
        }

        private var island: PaneIsland.Box? = null

        /** Home Assistant's own frontend draws this dashboard instead, in a browser box over the widget; the rest of the pane stays native. */
        private fun toIsland(why: String) {
            if (island != null || closed) return
            closed = true
            client?.close(); client = null
            vitro.closeIslands(); PaneIsland.VitroPages.release(this)
            val url = host.io.islandUrl(host.paneId, id) ?: return host.onUnsupported("the dashboard $path: $why")
            if (Kiosk.skipBoxes) {                              // memory stayed critical: a note instead of the box (PaneIsland.pausedNote)
                (view as FrameLayout).removeView(vitro)
                (view as FrameLayout).addView(PaneIsland.pausedNote(view.context, "$id (dashboard $path: $why)"), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                return
            }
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
            PaneIsland.VitroPages.release(this)
        }
    }
}
