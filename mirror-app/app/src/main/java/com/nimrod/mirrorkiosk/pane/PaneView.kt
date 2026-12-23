package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.MdiIcons
import kotlin.concurrent.thread

/**
 * A Glass Panes pane drawn with plain Android views, no browser: the 1080 x 1920 canvas scaled to the screen, every widget at its x, y,
 * w, h and z, the player's layout and show-when rules (PaneLayout, PaneRules), its colours and themes (PaneLook) and the phase-1 widgets.
 * Only panes NativeSupport accepts are shown here; anything else stays on the web player, so nothing looks different by accident.
 */
class PaneView(context: Context, internal val io: Io) : FrameLayout(context) {
    /** What the view needs from outside: a signed link for an uploaded picture, the Home Assistant address, the time zone. */
    interface Io {
        fun mediaUrl(id: String): String?
        fun absolute(path: String): String
        val zone: String?
        fun state(entityId: String): Map<String, Any?>?
        fun hasState(entityId: String): Boolean
        val presenceEntity: String?
        /** The mirror itself knows someone is here (its own camera saw them, or they swiped a moment ago): no waiting for Home
         *  Assistant's sensor, which can be a minute behind (a camera pane swiped to stayed blank until the sensor caught up). */
        val someoneHere: Boolean get() = false
        val fonts: PaneFonts? get() = null                 // the bundled fonts as .ttf (null: only Android's own Roboto)
        fun fontFile(name: String): java.io.File? = null    // a font file already fetched
        fun track(ids: Collection<String>) {}               // also follow these entities live (a light group's members)
        fun calendar(id: String, startMs: Long, endMs: Long): List<Map<String, Any?>> = throw IllegalStateException("no calendars here")
        fun service(domain: String, name: String, data: Map<String, Any?>): Map<String, Any?>? = null
        fun get(path: String): Any? = throw IllegalStateException("not connected")
        fun cameraLogin(): Pair<String, String>? = null      // Home Assistant's address and the display's login, for a live camera
        fun haLogin(): Pair<String, String>? = cameraLogin() // the same, for a native dashboard's own connection
        fun islandUrl(paneId: String, widgetId: String): String? = null   // the player in island mode for one widget (PaneIsland); null: no islands here
        /** A camera is up in a corner (CornerCamera): the pane's own cameras wait, as the app plays one camera at a time. */
        val cornerCamera: Boolean get() = false
        /** The select's picture_revisions number for [entityId] (glass_panes.refresh_picture, #65): an image widget showing that
         *  entity's picture fetches it again when it changes. Null when none was asked for. */
        fun pictureRevision(entityId: String): Any? = null
    }

    /** A widget slot's binding as bound: an entity id, a list, or rule objects (warnings checks). */
    internal fun slotValue(widgetId: String, slot: String): Any? = slots[widgetId].obj()[slot]

    /** The player's value formatter, with Home Assistant's state words (an asset copied from the player's states.js). */
    internal val format: PaneFormat by lazy {
        val words = try { context.assets.open("state-words.json").use { it.readBytes().toString(Charsets.UTF_8) } } catch (e: Exception) { "{}" }
        PaneFormat(Json.parse(words).obj())
    }

    /** The pane's theme (null: none), for the colours player.css and themes.js derive from it. */
    internal val theme: String? get() = pane.str("theme")
    internal val colorTokens: Map<String, String> get() = tokens
    internal val paneId: String get() = pane.str("id") ?: ""
    /** The pane's background colour (what an island box shows before its page draws). */
    internal val paneBackground: Int get() = PaneIsland.background(pane)

    /** Called (main thread) when something on screen turns out not to be drawable exactly (a character a font lacks). */
    var onUnsupported: (String) -> Unit = {}

    private val typefaces = HashMap<String, android.graphics.Typeface>()

    /** The typeface the browser would draw [style] with: a bundled font's file, else Android's Roboto in the nearest weight. */
    internal fun typefaceFor(style: Map<String, Any?>): Pair<android.graphics.Typeface, String?> {
        val weight = (style["weight"] as? Double)?.toInt() ?: (style["weight"] as? String)?.toIntOrNull() ?: 400
        val file = io.fonts?.resolve(style.str("font"), weight, style.bool("italic"))?.file
        if (file != null) {
            val tf = typefaces[file] ?: io.fontFile(file)?.let { f ->
                com.nimrod.mirrorkiosk.Kiosk.log("native", "opening font $file")
                try { android.graphics.Typeface.createFromFile(f) } catch (e: Exception) { null }
            }?.also { typefaces[file] = it }
            if (tf != null) return tf to file
            onUnsupported("the font file $file could not be read")
        }
        return PaneLook.typeface(style.str("font"), style["weight"], style.bool("italic")) to null
    }

    private val main = Handler(Looper.getMainLooper())
    private val stage = FrameLayout(context)
    private var pane: Map<String, Any?> = emptyMap()
    private var slots: Map<String, Any?> = emptyMap()
    private var tokens = PaneLook.tokens(null)
    private val widgets = ArrayList<Native>()
    /** The widgets that wait to be built until their rule holds (PaneDefer), and are taken down again when it no longer does. */
    private var deferIds: Set<String> = emptySet()
    private var stillMode = false
    private var backdrop: Native? = null

    init {
        setBackgroundColor(0xFF000000.toInt())
        stage.clipChildren = false          // like the player's `overflow: visible`: a widget's drawing may spill past its box
        addView(stage, LayoutParams(1080, 1920))
        MdiIcons.init(context)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val w = (r - l).toFloat(); val h = (b - t).toFloat()
        val scale = minOf(w / 1080f, h / 1920f)
        stage.pivotX = 0f; stage.pivotY = 0f
        stage.scaleX = scale; stage.scaleY = scale
        stageScale = scale
        baseX = (w - 1080f * scale) / 2f
        baseY = (h - 1920f * scale) / 2f
        placeStage()
    }

    // pane.burn_in_saver: the whole stage wanders 6 px, one lap every 40 minutes (PaneDrift), as the player's gp-pane-drift
    private var stageScale = 1f; private var baseX = 0f; private var baseY = 0f
    private var driftOn = false
    private val drift = object : Runnable { override fun run() { placeStage(); if (driftOn) main.postDelayed(this, 5_000) } }
    private fun placeStage() {
        val (dx, dy) = if (driftOn) PaneDrift.at(android.os.SystemClock.elapsedRealtime()) else 0f to 0f
        stage.translationX = baseX + dx * stageScale
        stage.translationY = baseY + dy * stageScale
    }

    /** Show a pane (NativeSupport has accepted it) with its bindings: { widget id: { slot: entity } }. */
    fun show(p: Map<String, Any?>, bindings: Map<String, Any?>) {
        clear()
        pane = p; slots = bindings
        tokens = PaneLook.tokens(p.str("theme"))
        stage.setBackgroundColor(PaneLook.background(p))
        // photo_background (engine.js _mountBackdrop): the slideshow filling the stage behind every widget, with an optional dark veil
        p["photo_background"].obj().takeIf { it.str("folder") != null }?.let { bg ->
            val spec = mapOf("id" to "", "type" to "slideshow", "x" to 0.0, "y" to 0.0, "w" to 1080.0, "h" to 1920.0, "options" to mapOf(
                "folder" to bg.str("folder"), "photo" to bg.str("photo"), "interval_s" to (bg.num("interval_s")?.takeIf { it != 0.0 } ?: 300.0),
                "shuffle" to (bg["shuffle"] != false), "fade" to (bg["fade"] != false), "fit" to "cover"))
            val n = PaneSlides.Slideshow(spec, context, this)
            backdrop = n                                   // not one of the pane's widgets: nothing lays it out
            stage.addView(n.view, LayoutParams(1080, 1920))
            val dim = minOf(maxOf(bg.num("dim") ?: 0.0, 0.0), 0.8)
            if (dim > 0) stage.addView(View(context).apply { setBackgroundColor(Math.round(dim * 255).toInt() shl 24) }, LayoutParams(1080, 1920))
        }
        val specs = p["widgets"].list().map { it.obj() }
        deferIds = PaneDefer.deferrableIds(specs, p["motion"].obj().str("widgets"))
        val startsOff = if (deferIds.isEmpty()) emptySet() else offNow(specs).intersect(deferIds)
        for (w in specs) {
            // a widget that may wait and is off right now gets an empty stand-in; relayout builds it when its rule first holds
            val n = (if (w.str("id") in startsOff) Waiting(w, View(context)) else Native.make(context, w, this)) ?: continue
            widgets.add(n)
            if (n.fullScreen) {
                // a whole-screen decoration: its own layer over the whole pane, behind every widget (the player's z-index -1 layer)
                stage.addView(n.view, 0, LayoutParams(1080, 1920))
                continue
            }
            stage.addView(n.view, LayoutParams((w.num("w") ?: 0.0).toInt(), if (w.bool("auto_height")) LayoutParams.WRAP_CONTENT else (w.num("h") ?: 0.0).toInt()).apply {
                leftMargin = (w.num("x") ?: 0.0).toInt(); topMargin = (w.num("y") ?: 0.0).toInt()
            })
            w.num("z")?.let { n.view.translationZ = it.toFloat() }
        }
        restyle()
        tick()
        relayout(first = true)
        main.removeCallbacks(clockTick); main.postDelayed(clockTick, 1000); ticking = true
        driftOn = p["burn_in_saver"] == true
        main.removeCallbacks(drift); drift.run()
    }

    /** Draw only the corner camera (CornerCamera), see-through, so the pane underneath shows around it. */
    fun showCorner(overlay: Map<String, Any?>) {
        show(CornerCamera.pane(overlay), CornerCamera.bindings(overlay))
        setBackgroundColor(0); stage.setBackgroundColor(0)
    }

    /** Hidden in the keep-alive cache (NativePaneHost.kept): the clock and the drift stop; the views and their pictures stay. */
    fun pause() { ticking = false; main.removeCallbacks(clockTick); main.removeCallbacks(drift) }

    /** Shown again from the cache: catch up on the time and the states, then tick on as before. */
    fun resume() {
        tick(); entitiesChanged()
        main.removeCallbacks(clockTick); main.postDelayed(clockTick, 1000); ticking = true
        main.removeCallbacks(drift); drift.run()
    }

    fun clear() {
        ticking = false
        main.removeCallbacks(clockTick)
        main.removeCallbacks(drift); driftOn = false
        widgets.forEach { try { it.destroy() } catch (e: Exception) { } }
        backdrop?.destroy(); backdrop = null
        widgets.clear()
        stage.removeAllViews()
    }

    /** Update style still: animations pause where they are (the decorations); clocks still tick, once a minute is enough. */
    fun setStill(still: Boolean) {
        if (still == stillMode) return
        stillMode = still
        widgets.forEach { redraw(it.view) }           // a paused decoration starts drawing frames again
    }
    /** [v] and everything in it: what moves can sit inside a widget (the playing bars, the record), and a box alone draws nothing. */
    private fun redraw(v: View) { v.invalidate(); if (v is android.view.ViewGroup) for (i in 0 until v.childCount) redraw(v.getChildAt(i)) }
    /** Nothing that moves on its own moves now: update style Still, or the screen is dark ([setResting]). */
    internal val isStill: Boolean get() = stillMode || resting

    /** The screen is dark, so nobody is looking (a camera that follows presence stops, the radar holds still). */
    internal var resting = false; private set
    /** The screen is dark (shown at 0: nobody there, or the brightness turned down): what moves on its own waits where it is, so a
     *  pane nobody can see is not drawn 20 to 30 times a second. The widgets are
     *  looked at once a minute instead of every second, and put right as the light comes back. */
    fun setResting(on: Boolean) {
        if (on == resting) return
        resting = on
        look()                                      // dark: once more, so a camera stops now
        if (!on) widgets.forEach { redraw(it.view) }
    }
    /** Every widget looks again now, not at the next second (or minute, in the dark). */
    fun look() { if (ticking) { main.removeCallbacks(clockTick); clockTick.run() } }
    private var ticking = false          // the clock runs: the pane is up, not hidden in the keep-alive cache

    /** The views of this pane's widgets that [which] picks, in the pane's order (weather particles sway the others in the wind). */
    internal fun widgetViews(which: (Native) -> Boolean): List<View> = widgets.filter(which).map { it.view }

    /** Entities changed (null = everything may have): redraw what depends on them and lay out again. */
    fun entitiesChanged() {
        if (resting) { missed = true; return }      // dark: the next look (once a minute, or as the light comes back) shows it
        try { restyle(); relayout() }
        catch (e: Exception) { onUnsupported("drawing failed: " + e.javaClass.simpleName + ": " + (e.message ?: "")) }
        catch (e: LinkageError) { onUnsupported("drawing failed: " + e.javaClass.simpleName + ": " + (e.message ?: "")) }
    }

    private var missed = false                      // entities changed while the screen was dark
    private var laidOutMinute = Long.MIN_VALUE      // the clock minute the pane was last laid out for (clockTick)

    private val clockTick = object : Runnable {
        override fun run() {
            try {
                tick()
                // time rules flip on the minute: lay the pane out again only when the minute (or day) changed, not every second.
                // Entity changes lay out on their own (entitiesChanged); a full relayout measures every auto-height widget.
                val c = PaneText.parts(com.nimrod.mirrorkiosk.ClockFix.now(), io.zone)
                val minute = ((c.y * 13L + c.mo) * 32 + c.d) * 1440 + c.h * 60 + c.mi
                if (missed) { missed = false; restyle(); laidOutMinute = minute; relayout() }
                else if (minute != laidOutMinute) { laidOutMinute = minute; relayout() }
            } catch (e: Exception) {
                onUnsupported("drawing failed: " + e.javaClass.simpleName + ": " + (e.message ?: ""))
                return
            } catch (e: LinkageError) {
                onUnsupported("drawing failed: " + e.javaClass.simpleName + ": " + (e.message ?: ""))
                return
            }
            main.postDelayed(this, if (isStill) 60_000 else 1_000)
        }
    }

    private fun tick() { val now = com.nimrod.mirrorkiosk.ClockFix.now(); widgets.forEach { it.tick(now, io.zone) }; backdrop?.tick(now, io.zone) }

    internal fun entityOf(widgetId: String, slot: String): String? {
        var v = slots[widgetId].obj()[slot]
        if (v is List<*>) v = v.firstOrNull()
        if (v is Map<*, *>) v = v["entity"]
        return v as? String
    }

    /** The state of the entity bound to a widget's slot, as text (null when nothing is bound or it is not known yet). */
    internal fun stateText(widgetId: String, slot: String): String? =
        entityOf(widgetId, slot)?.let { io.state(it)?.get("state") }?.let { jsString(it) }

    private fun stateFor(id: String?): Any? = when {
        id == null || !io.hasState(id) -> PaneRules.NOT_LOADED
        else -> io.state(id)
    }

    /** Style rules: each widget wears its own style plus the first matching rule's changes (PaneRules.styledFor). */
    private fun restyle() {
        widgets.forEach { n -> n.applyStyle(PaneRules.styledFor(n.spec, stateFor(entityOf(n.id, "entity"))), tokens) }
        backdrop?.applyStyle(emptyMap(), tokens)
    }

    /** pane.motion.fade_s in ms (0.6 to 2 s, 0.6 when left out), as engine.js fadeSeconds. */
    private fun fadeMs(p: Map<String, Any?>): Long =
        ((p["motion"].obj().num("fade_s")?.takeIf { it > 0 }?.coerceIn(0.6, 2.0) ?: 0.6) * 1000).toLong()

    /** The rule facts for one widget at [clock] (PaneLayout's env). */
    private fun envFor(w: Map<String, Any?>, hasContent: (String) -> Boolean, clock: PaneText.Parts) = PaneRules.Env(
        entityState = { slot -> stateFor(entityOf(w.str("id") ?: "", slot)) },
        hasContent = hasContent,
        clockMinutes = { clock.h * 60 + clock.mi },
        clockDay = { clock.day },
        presence = { if (io.someoneHere) true else io.presenceEntity?.let { io.state(it)?.get("state") == "on" } },
    )

    /** The ids of [specs] whose rule is off right now (only rules of the kinds PaneDefer allows are asked, so no content is needed). */
    private fun offNow(specs: List<Map<String, Any?>>): Set<String> {
        val clock = PaneText.parts(com.nimrod.mirrorkiosk.ClockFix.now(), io.zone)
        return specs.filter { it.str("id") in deferIds && !PaneRules.widgetShouldShow(it, envFor(it, { false }, clock)) }.mapNotNull { it.str("id") }.toSet()
    }

    /** A widget that waits for its rule (PaneDefer): an empty view in its spot, nothing fetched or drawn. */
    private class Waiting(spec: Map<String, Any?>, view: View) : Native(spec, view) {
        override fun isEmpty() = true
    }

    /** Put [n] in the place of [old] (same spot in the stage, same box), and in the widget list. */
    private fun replace(old: Native, n: Native) {
        val at = stage.indexOfChild(old.view)
        val lp = old.view.layoutParams
        try { old.destroy() } catch (e: Exception) { }
        stage.removeView(old.view)
        stage.addView(n.view, at, lp)
        old.spec.num("z")?.let { n.view.translationZ = it.toFloat() }
        widgets[widgets.indexOf(old)] = n
        n.applyStyle(PaneRules.styledFor(n.spec, stateFor(entityOf(n.id, "entity"))), tokens)
        n.tick(com.nimrod.mirrorkiosk.ClockFix.now(), io.zone)
    }

    /** PaneLayout with each auto_height widget measured at its width; then tops, visibility and fades. */
    private fun relayout(first: Boolean = false) {
        val byId = widgets.associateBy { it.id }
        val clock = PaneText.parts(com.nimrod.mirrorkiosk.ClockFix.now(), io.zone)
        val placed = PaneLayout.place(
            widgets.map { it.spec },
            natural = { id ->
                val n = byId.getValue(id)
                n.view.measure(MeasureSpec.makeMeasureSpec(n.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                if (n.isEmpty()) 0.0 else n.view.measuredHeight.toDouble()
            },
            env = { w, hasContent -> envFor(w, hasContent, clock) },
        )
        // waiting widgets whose rule now holds are built; built ones whose rule stopped holding go back to waiting
        if (deferIds.isNotEmpty()) for ((id, p) in placed) {
            if (id !in deferIds) continue
            val n = byId[id] ?: continue
            val show = p.state != "off"
            if (show && n is Waiting) Native.make(context, n.spec, this)?.let { replace(n, it) }
            else if (!show && n !is Waiting) replace(n, Waiting(n.spec, View(context)))
        }
        val shown = if (deferIds.isEmpty()) byId else widgets.associateBy { it.id }
        for ((id, p) in placed) {
            val n = shown[id] ?: continue
            if (n.fullScreen) continue          // the whole-screen layer stays put and shown, like the player's (it is not in the widget's box)
            (n.view.layoutParams as LayoutParams).let { if (it.topMargin != p.top.toInt()) { it.topMargin = p.top.toInt(); n.view.layoutParams = it } }
            val show = p.state != "off"
            val fade = PaneRules.usesPresence(n.spec) || pane["motion"].obj().str("widgets") == "fade"
            if (fade && first) n.view.alpha = if (show) n.baseAlpha else 0f      // a new pane starts as its rules say, with no fade (#15)
            else if (fade) {
                val ms = fadeMs(pane)
                // up to the widget's own opacity: a see-through widget (0.9) used to fade to where it already was at every relayout
                if (show && n.view.alpha < n.baseAlpha - 0.005f) n.view.animate().alpha(n.baseAlpha).setDuration(ms).start()
                else if (!show && n.view.alpha > 0f) n.view.animate().alpha(0f).setDuration(ms).start()
            } else n.view.visibility = if (show) View.VISIBLE else View.INVISIBLE
        }
    }

    // ---------------------------------------------------------------- the widgets

    abstract class Native(val spec: Map<String, Any?>, val view: View) {
        val id: String = spec.str("id") ?: ""
        val width: Int = (spec.num("w") ?: 0.0).toInt()
        val opts: Map<String, Any?> = spec["options"].obj()
        var baseAlpha = 1f
        /** Drawn on a layer covering the whole pane behind every widget, not in the widget's own box (sparkles' whole_screen). */
        open val fullScreen: Boolean get() = false
        open fun tick(now: Long, zone: String?) {}
        open fun destroy() {}                     // the pane is going away (a video stops)
        open fun isEmpty() = false
        open fun applyStyle(style: Map<String, Any?>, tokens: Map<String, String>) {
            baseAlpha = (style.num("opacity") ?: 1.0).toFloat()
            if (view.alpha > 0f) view.alpha = baseAlpha
        }

        companion object {
            /** The widget drawn natively, or, when the native code can't draw it exactly, in a browser box over its spot (PaneIsland). */
            fun make(ctx: Context, w: Map<String, Any?>, host: PaneView): Native? {
                NativeSupport.widgetProblem(w, host.io.fonts)?.let { why -> return PaneIsland.Island(w, ctx, host, why) }
                return native(ctx, w, host)
            }

            private fun native(ctx: Context, w: Map<String, Any?>, host: PaneView): Native? = PaneExtras.make(ctx, w, host) ?: when (w.str("type")) {
                "clock" -> PaneClocks.clock(w, ctx, host) ?: TextNative(w, ctx, host) { now, zone -> PaneText.clockLine(PaneText.parts(now, w["options"].obj().str("timezone") ?: zone), w["options"].obj()) }.also { it.singleLine() }
                "date" -> if ((w["options"].obj().str("cards") ?: "none") != "none") PaneClocks.Flip(w, ctx, host, clock = false) else TextNative(w, ctx, host) { now, zone -> PaneText.dateLine(now, w["options"].obj().str("timezone") ?: zone, w["options"].obj()) }.also { it.shrinkToFit() }
                "message" -> if (w["options"].obj().str("look") in setOf("bubble", "thought")) PaneLooks.Bubble(w, ctx, host) else TextNative(w, ctx, host) { now, _ ->
                    PaneText.messageLine(now, w["options"].obj(), host.stateText(w.str("id") ?: "", "entity"))
                }
                "text" -> TextNative(w, ctx, host) { _, _ -> w["options"].obj().str("text") ?: "" }.also { if (w["options"].obj().str("fit") == "shrink") it.shrinkToFit() }
                "divider" -> DividerNative(w, ctx)
                "status_summary" -> PaneWidgets.Status(w, ctx, host)
                "entity_value" -> if (host.entityOf(w.str("id") ?: "", "entity")?.let { it.startsWith("camera.") || it.startsWith("image.") } == true) PaneMedia.EntityPicture(w, ctx, host)
                    else if (w["options"].obj().str("look") in setOf("tile", "chip")) PaneLooks.Tile(w, ctx, host) else PaneWidgets.Value(w, ctx, host)
                "people" -> PaneWidgets.People(w, ctx, host)
                "lights_summary" -> PaneWidgets.Lights(w, ctx, host)
                "progress_ring" -> PaneWidgets.Ring(w, ctx, host)
                "video" -> PaneWidgets.Video(w, ctx, host)
                "camera" -> PaneCamera.Camera(w, ctx, host)
                "ha_dashboard", "ha_card" -> PaneDashboard.Dashboard(w, ctx, host)
                "weather" -> PaneData.Weather(w, ctx, host)
                "calendar_agenda" -> if ((w["options"].obj().str("view") ?: "list") != "list") PaneCalGrid.Grid(w, ctx, host) else PaneData.Agenda(w, ctx, host)
                "todo_list" -> PaneData.Todo(w, ctx, host)
                "sports" -> PaneData.Sports(w, ctx, host)
                "news" -> PaneMore.News(w, ctx, host)
                "now_playing" -> PaneMedia.NowPlaying(w, ctx, host)
                "rss" -> PaneMore.Rss(w, ctx, host)
                "countdown" -> PaneMore.Countdown(w, ctx, host)
                "table" -> PaneMore.Table(w, ctx, host)
                "slideshow" -> PaneSlides.Slideshow(w, ctx, host)
                "flights" -> PaneFlights.Flights(w, ctx, host)
                "sparkles" -> PaneFun.Sparkles(w, ctx, host)
                "petals" -> PaneFun.Petals(w, ctx, host)
                "weather_particles" -> PaneFun.Weather(w, ctx, host)
                "ascii_art" -> PaneAscii.AsciiArt(w, ctx, host)
                "moon" -> PaneSky.MoonWidget(w, ctx, host)
                // the live map (radarmap.js) when the radar asks for it and no radar picture entity is bound (a bound entity always wins)
                "radar" -> if (w["options"].obj().str("source") == "live_map" && host.entityOf(w.str("id") ?: "", "entity") == null) PaneRadarMap.LiveMap(w, ctx, host) else PaneRadar.Radar(w, ctx, host)
                "art_pond" -> PanePond.Pond(w, ctx, host)
                "icon" -> IconNative(w, ctx, host)
                "image" ->
                    // no picture chosen: a camera's or image entity's picture when one is bound, else empty, like the player
                    if (listOf("asset", "media").none { k -> w["options"].obj()[k] != null } && host.entityOf(w.str("id") ?: "", "entity") != null)
                        PaneMedia.EntityPicture(w, ctx, host)
                    else ImageNative(w, ctx, host.io)
                else -> null
            }
        }
    }

    /**
     * A TextView that lays its lines out the way the browser does: lines exactly `line-height` apart, the first one moved by CSS
     * half-leading, and, when it sizes itself, CSS's height (lines x line-height). Both draw the same Roboto, but the browser engine
     * rasterises it its own way: on the tested mirror its text comes out about 3% wider and 1-2 px shorter (measured with the screen
     * capture). Fractional letter positions made that slightly worse, so Android's own text drawing is kept.
     */
    open class CssTextView(ctx: Context) : TextView(ctx) {
        private var lineBox = 0f
        /** Empty px on every side for a glow in the text (PaneGlow.room). */
        var glowRoom = 0
            set(v) { field = v; setPadding(v, v, v, v) }
        init {
            includeFontPadding = false
        }

        /** Call after the size and typeface are set: [lineHeight] is the CSS line-height (a multiple of the size). */
        fun cssLines(lineHeight: Float) {
            val fm = paint.fontMetrics
            val content = fm.descent - fm.ascent
            lineBox = lineHeight * textSize
            if (content > 0f) setLineSpacing(0f, lineBox / content)
            translationY = PaneLook.halfLeading(lineBox, -fm.ascent, fm.descent)
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            super.onMeasure(widthSpec, heightSpec)
            if (MeasureSpec.getMode(heightSpec) != MeasureSpec.EXACTLY && lineBox > 0f) {
                setMeasuredDimension(measuredWidth, if (text.isEmpty()) 0 else glowRoom * 2 + Math.max(Math.round(lineCount * lineBox), lastGlyphBottom()))
            } else if (lineBox > 0f && background == null && text.isNotEmpty()) {
                // a box of a fixed height that the text is taller than (Pacifico at 52 px in an 80 px box): the browser lets the tails
                // of y and g hang out below, a view cuts them off flat. Nothing else is drawn in this view, so it is made as tall as
                // its text; the widget's place in the pane comes from its own h, not from this view
                val needed = glowRoom * 2 + lastGlyphBottom()
                if (needed > measuredHeight) setMeasuredDimension(measuredWidth, needed)
            }
        }

        /**
         * Where the last line's descenders end, inside this view. A font taller than its line box (Source Serif 4 at 1.12, say) draws
         * them below lines x line-height; the browser lets them hang out of the box, but a view cuts off what is outside it, so the
         * view is made that much taller (#18). 0 before the text is laid out.
         */
        private fun lastGlyphBottom(): Int {
            val l = layout ?: return 0
            if (l.lineCount == 0) return 0
            return Math.ceil((l.getLineBaseline(l.lineCount - 1) + paint.fontMetrics.descent).toDouble()).toInt()
        }
    }

    /** Text widgets: the player's text styling (size, weight, colour, italic, uppercase, spacing, line height, alignment). */
    class TextNative(spec: Map<String, Any?>, ctx: Context, private val host: PaneView, private val text: (Long, String?) -> String) :
        Native(spec, CssTextView(ctx)) {
        private val tv = view as CssTextView
        private var fontFile: String? = null
        private var font: String? = null
        private var shrink = false
        private var upper = false
        private var baseSize = 32f
        private var spacingPx: Float? = null
        private var lineHeight = 1.15f

        /** widgets.js oneLine (Text fit: shrink, and every Date): one line, 1 px smaller at a time until it fits (not below 8 px). */
        fun shrinkToFit() { shrink = true; singleLine() }

        private fun sizeTo(size: Float) {
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            tv.letterSpacing = spacingPx?.let { it / size } ?: 0f          // CSS letter-spacing stays in px while the size shrinks
            tv.cssLines(lineHeight)
        }

        private fun fit() {
            if (!shrink) return
            val shown = if (upper) tv.text.toString().uppercase() else tv.text.toString()
            val p = Paint(tv.paint)
            var size = baseSize
            fun tooWide(): Boolean {
                p.textSize = size; p.letterSpacing = spacingPx?.let { it / size } ?: 0f
                return Math.ceil(p.measureText(shown).toDouble()) > width + 1
            }
            while (tooWide() && size > 8f) size -= 1f
            if (size != tv.textSize) sizeTo(size)
        }

        /** A bundled font lacks a character: fine when the browser would also take it from Roboto, else the web player must draw it. */
        private fun checkCover() {
            val file = fontFile ?: return
            val fonts = host.io.fonts ?: return
            if (fonts.fallsBackToRoboto(font)) return
            val shown = if (upper) tv.text.toString().uppercase() else tv.text.toString()
            var i = 0
            while (i < shown.length) {
                val cp = shown.codePointAt(i)
                if (!Character.isWhitespace(cp) && !fonts.covers(file, cp)) {
                    host.onUnsupported("$id: the font '$font' has no '" + String(Character.toChars(cp)) + "' (the browser takes it from another font)")
                    return
                }
                i += Character.charCount(cp)
            }
        }
        fun singleLine() { tv.setSingleLine(true); tv.ellipsize = null; tv.setHorizontallyScrolling(true) }
        override fun isEmpty() = tv.text.isEmpty()
        override fun tick(now: Long, zone: String?) { val t = PaneText.collapse(text(now, zone)); if (tv.text.toString() != t) { tv.text = t; checkCover(); fit() } }
        override fun applyStyle(style: Map<String, Any?>, tokens: Map<String, String>) {
            super.applyStyle(style, tokens)
            val size = (style.num("size") ?: 32.0).toFloat()
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            val (typeface, file) = host.typefaceFor(style)
            tv.typeface = typeface
            fontFile = file; font = style.str("font")
            tv.setTextColor(PaneLook.color(style["color"], tokens))
            upper = style.bool("uppercase")
            tv.setAllCaps(upper)                    // (TextView.isAllCaps() only exists from Android 9, so the value is kept here)
            style.num("letter_spacing")?.let { tv.letterSpacing = (it / size).toFloat() }
            baseSize = size
            spacingPx = style.num("letter_spacing")?.toFloat()
            lineHeight = PaneLook.lineHeight(spec.str("type"), style)
            tv.cssLines(lineHeight)
            checkCover()
            fit()
            tv.gravity = when (style.str("align")) { "center" -> Gravity.CENTER_HORIZONTAL; "right" -> Gravity.END; else -> Gravity.START } or Gravity.TOP
        }
    }

    /** Divider: a line (solid, dashed, dotted, double, fade) or a rounded box with an optional soft fill (util.js dividerCss). */
    class DividerView(ctx: Context, private val opts: Map<String, Any?>) : View(ctx) {
        var color = 0xFFF2F2F2.toInt()
        var fill: Int? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val t = maxOf(1.0, minOf(20.0, Math.round(opts.num("thickness") ?: 2.0).toDouble())).toFloat()
            val style = opts.str("style")
            p.shader = null; p.pathEffect = null; p.color = color
            if (opts.str("look") == "box") {
                val r = maxOf(0.0, minOf(200.0, opts.num("radius") ?: 24.0)).toFloat()
                fill?.let { f ->
                    p.style = Paint.Style.FILL; p.color = f
                    p.alpha = (255 * maxOf(0.0, minOf(100.0, opts.num("fill_opacity") ?: 10.0)) / 100).toInt()
                    c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, p)
                    p.color = color
                }
                p.style = Paint.Style.STROKE; p.strokeWidth = t
                if (style == "dashed") p.pathEffect = DashPathEffect(floatArrayOf(t * 3, t * 3), 0f)
                if (style == "dotted") p.pathEffect = DashPathEffect(floatArrayOf(t, t), 0f)
                c.drawRoundRect(RectF(t / 2, t / 2, width - t / 2, height - t / 2), maxOf(0f, r - t / 2), maxOf(0f, r - t / 2), p)
                return
            }
            p.style = Paint.Style.FILL
            when (style) {
                "dashed", "dotted" -> { p.style = Paint.Style.STROKE; p.strokeWidth = t
                    p.pathEffect = DashPathEffect(if (style == "dashed") floatArrayOf(t * 3, t * 3) else floatArrayOf(t, t), 0f)
                    c.drawLine(0f, t / 2, width.toFloat(), t / 2, p) }
                "double" -> { c.drawRect(0f, 0f, width.toFloat(), t, p); c.drawRect(0f, t * 2, width.toFloat(), t * 3, p) }
                "fade" -> { p.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, intArrayOf(color and 0x00FFFFFF, color, color, color and 0x00FFFFFF),
                    floatArrayOf(0f, 0.2f, 0.8f, 1f), Shader.TileMode.CLAMP); c.drawRect(0f, 0f, width.toFloat(), t, p) }
                else -> c.drawRect(0f, 0f, width.toFloat(), t, p)
            }
        }
    }

    class DividerNative(spec: Map<String, Any?>, ctx: Context) : Native(spec, DividerView(ctx, spec["options"].obj())) {
        override fun applyStyle(style: Map<String, Any?>, tokens: Map<String, String>) {
            super.applyStyle(style, tokens)
            val d = view as DividerView
            d.color = PaneLook.color(style["color"], tokens)
            d.fill = opts.str("fill")?.let { PaneLook.color(it, tokens) }
            d.invalidate()
        }
    }

    /**
     * Icon: a Material Design icon by name (Vitro's icon set), in the style's colour and size, placed like the player's inline icon:
     * left, centre or right by the style's alignment, and as far down as `vertical-align: middle` puts it in a line of the widget's
     * text size (PaneLook.iconTop).
     */
    class IconView(ctx: Context, var name: String) : View(ctx) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var size = 48f
        var fontPx = 32f              // the widget's text size: its style's size, else the page's 32 px (player.css)
        var lineHeight = 1.3f
        var align: String? = null
        private val probe = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box = android.graphics.Rect()

        private fun top(): Float {
            probe.textSize = fontPx
            val fm = probe.fontMetrics
            probe.getTextBounds("x", 0, 1, box)
            return PaneLook.iconTop(fontPx, lineHeight, -fm.ascent, fm.descent, box.height().toFloat(), size)
        }

        override fun onDraw(c: Canvas) {
            val p = PaneLooks.path(PaneLooks.cleanIconName(name)) ?: return          // no such icon: nothing, like the player
            val left = when (align) { "right" -> width - size; "center" -> (width - size) / 2f; else -> 0f }
            p.transform(Matrix().apply { setScale(size / 24f, size / 24f); postTranslate(left, top()) })
            c.drawPath(p, paint)
        }

        override fun onMeasure(w: Int, h: Int) {
            val natural = Math.round(maxOf(lineHeight * fontPx, top() + size))
            setMeasuredDimension(MeasureSpec.getSize(w), if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else natural)
        }
    }

    class IconNative(spec: Map<String, Any?>, ctx: Context, private val host: PaneView) : Native(spec, IconView(ctx, "")) {
        override fun applyStyle(style: Map<String, Any?>, tokens: Map<String, String>) {
            super.applyStyle(style, tokens)
            val v = view as IconView
            // the widget's icon, or with an entity and no icon chosen, the entity's own ("auto")
            val entity = host.entityOf(id, "entity")
            v.name = style.str("icon")?.let { PaneLooks.cleanIconName(it) }?.takeIf { it.isNotEmpty() }
                ?: PaneLooks.chosenIcon(opts.str("icon") ?: (if (entity != null) "auto" else ""), entity?.let { host.io.state(it) })
            v.paint.color = PaneLook.color(style["color"], tokens)
            v.size = (style.num("size") ?: 48.0).toFloat()
            v.fontPx = (style.num("size") ?: 32.0).toFloat()
            v.lineHeight = PaneLook.lineHeight(spec.str("type"), style)
            v.align = style.str("align")
            v.requestLayout(); v.invalidate()
        }
    }

    /** Image: an uploaded picture (signed link), an old asset file, or a web address; decoded at most at the widget's size. */
    class ImageNative(spec: Map<String, Any?>, ctx: Context, private val io: Io) : Native(spec, ImageView(ctx)) {
        private val iv = view as ImageView
        init {
            iv.scaleType = if (opts.str("fit") == "cover") ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
            val w = width; val h = (spec.num("h") ?: 0.0).toInt()
            thread(name = "pane-image", isDaemon = true) {
                // (the player has no web address for a picture: `url` is ignored, as it is there)
                val url = opts.str("media")?.let { io.mediaUrl(it) }
                    ?: opts.str("asset")?.let { io.absolute("/glass_panes/assets/$it") }
                val bmp = url?.let { PaneMedia.loadBitmap(it, w, h) }
                if (bmp != null) iv.post { iv.setImageBitmap(bmp) }
            }
        }
    }
}

/** The burn-in saver's path: a 6 px square, one lap every 40 minutes (player.css gp-pane-drift). Pure, for tests. */
internal object PaneDrift {
    const val LAP_MS = 2_400_000L
    fun at(ms: Long): Pair<Float, Float> {
        val t = (ms % LAP_MS) / LAP_MS.toFloat() * 4f
        val side = t.toInt(); val f = t - side
        return when (side) { 0 -> 6f * f to 0f; 1 -> 6f to 6f * f; 2 -> 6f * (1 - f) to 6f; else -> 0f to 6f * (1 - f) }
    }
}
