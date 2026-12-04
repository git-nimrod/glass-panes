package com.nimrod.mirrorkiosk

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Swipe between panes, all the time, with a whole arm or just a hand (SwipeLogic.Swipes) (setting "swipes", off by default; GET /gesture/swipes?on=1). Presence hands over every
 * camera frame; each becomes a 32 x 24 brightness grid in memory (MotionFeatures), is compared with the one before, and only the
 * motion numbers go to [SwipeLogic]. No picture is kept, sent or shown.
 *
 * Swipes share the camera with presence and nothing else: not its "someone there", not its sensitivity. A sweep counts when the
 * picture was still before it and it stops afterwards (someone walking keeps going: SwipeLogic.Detector), when it is made inside
 * the gesture zone (the middle band of the picture, near the mirror: SwipeLogic.Tuning), and not while a video plays.
 * A sweep to the person's left shows the next pane, to their right the one before, as on a phone: from the list in "swipe_panes"
 * (GET /gesture/swipes?panes=a,b,c) or, with none, Home Assistant's own order of all panes. The mirror switches itself and tells
 * Glass Panes, so the display's pane selector (select.glass_panes_<display>) follows ([switchPane]).
 *
 * Up and down (setting "swipe_updown": off, event, panes or both; off by default): a swipe up shows the next pane of a second list
 * ("swipe_panes_updown"), a swipe down the one before ("panes"), or is only told to Home Assistant for automations ("event"), or
 * both. Every counted swipe, sideways ones too, is told to Home Assistant as a gesture ([reportGesture]); an integration without
 * that address simply never hears of them.
 *
 * The pose check (setting "swipe_pose", switched on by a gesture setup that measured the person; PoseCheck.kt): a sweep the motion
 * rules would count is only taken when someone is standing at the mirror, close enough and in the middle.
 */
object Gestures {
    @Volatile var swipes = 0; private set
    @Volatile var last = ""; private set
    @Volatile var lastMs = 0L; private set
    /** The last swipe as the person made it: "left", "right", "up" or "down" ("" = none yet). The pane change it causes slides that way. */
    @Volatile var lastDir = ""; private set
    /** Always 0 now, kept so "too_early" stays in the JSON Home Assistant reads: swipes used to wait until presence had seen
     *  someone for 1.5 s, which never stopped one (walking is what presence sees). Walkers are SwipeLogic's job since Dec 2. */
    @Volatile var early = 0; private set
    private var prev: IntArray? = null
    private var detector = listen(SwipeLogic.Swipes())
    private var maskKey = ""; private var mask: BooleanArray? = null

    // ---- the black box (research report, Dec 2): what the detector was given, look by look, and what became of every stroke.
    // Numbers only, in memory only, and only while swipes are on: the same numbers SwipeLogic gets, never a picture or a grid.
    /** The columns of a look row ([looksJson]): exactly what SwipeLogic.Swipes.update is given, plus the light it was taken in. */
    val LOOK_COLUMNS = listOf("t_ms", "changed", "pos", "lo", "hi", "tall", "up", "up_lo", "up_hi", "wide", "threshold", "brightness", "noise")
    private const val LOOKS_KEPT = 9000          // ten minutes at 15 looks a second, about half a megabyte
    private const val STROKES_KEPT = 300
    /** Rows a call: Home Assistant ignores an answer much over 60 kB, and a busy row is about 45 characters. */
    private const val LOOKS_PAGE = 400
    private val looks = arrayOfNulls<IntArray>(LOOKS_KEPT)
    private var looksSeen = 0L                   // looks recorded since the app started; row n sits at n % LOOKS_KEPT
    private val strokes = java.util.ArrayDeque<String>()
    /** The camera's own noise in this light, tenths of a brightness step, eased over the looks in which nothing moved. */
    @Volatile var noise = 0; private set

    private fun keep(now: Long, changed: Int, pos: Int, lo: Int, hi: Int, tall: Boolean, up: Int, upLo: Int, upHi: Int, wide: Boolean, thr: Int, n: Int) {
        looks[(looksSeen % LOOKS_KEPT).toInt()] = intArrayOf((now and 0x7fffffff).toInt(), changed, pos, lo, hi, if (tall) 1 else 0, up, upLo, upHi,
            if (wide) 1 else 0, thr, Presence.brightness, n)
        looksSeen++
    }

    private fun keepStroke(json: String) { synchronized(strokes) { strokes.addLast(json); while (strokes.size > STROKES_KEPT) strokes.removeFirst() } }

    private fun listen(s: SwipeLogic.Swipes): SwipeLogic.Swipes = s.also {
        it.record { r ->
            keepStroke("{\"t_ms\":${r.ms and 0x7fffffff},\"detector\":\"${r.detector}\",\"result\":\"${r.result}\",\"dir\":${r.dir},\"travel\":${r.travel}," +
                "\"ms\":${r.durMs},\"looks\":${r.looks},\"peak\":${r.peak},\"start\":${r.start}}")
        }
    }

    /** GET /gesture/looks?from=N: up to [LOOKS_PAGE] look rows from row N on (0 = the oldest kept), and where to ask next. */
    @Synchronized fun looksJson(from: Long): String {
        val oldest = maxOf(0L, looksSeen - LOOKS_KEPT)
        val start = from.coerceIn(oldest, looksSeen)
        val end = minOf(looksSeen, start + LOOKS_PAGE)
        val rows = (start until end).joinToString(",") { n -> looks[(n % LOOKS_KEPT).toInt()]?.joinToString(",", "[", "]") ?: "[]" }
        return "{\"columns\":[" + LOOK_COLUMNS.joinToString(",") { "\"$it\"" } + "],\"oldest\":$oldest,\"from\":$start,\"next\":$end,\"total\":$looksSeen,\"rows\":[$rows]}"
    }

    /** GET /gesture/strokes: the last strokes that went half way or more, each with what became of it. */
    fun strokesJson(): String = synchronized(strokes) { "{\"strokes\":[" + strokes.joinToString(",") + "]}" }

    /** What a swipe up or down does. */
    val UP_DOWN = setOf("off", "event", "panes", "both")
    /** How a pane change looks in the native renderer ("pane_transition"). */
    val TRANSITIONS = setOf("none", "fade", "slide")

    fun upDown(ctx: Context): String = (Kiosk.prefs(ctx).getString("swipe_updown", "off") ?: "off").takeIf { it in UP_DOWN } ?: "off"
    fun transition(ctx: Context): String = (Kiosk.prefs(ctx).getString("pane_transition", "slide") ?: "slide").takeIf { it in TRANSITIONS } ?: "slide"

    /** The direction of a swipe made in the last few seconds ("left", "right", "up", "down"), or null: the pane change now being
     *  drawn is that swipe's, so it slides the way the hand went. */
    fun recentDir(): String? = lastDir.takeIf { it.isNotEmpty() && lastMs != 0L && Kiosk.mono() - lastMs < 4000 }

    /** The owner's tuning, from the settings (GET /gesture/tune). */
    fun tuning(ctx: Context): SwipeLogic.Tuning {
        val p = Kiosk.prefs(ctx)
        fun fitted(k: String): Int? = if (p.contains(k)) p.getInt(k, 0).takeIf { it > 0 } else null
        // hand flicks are gone (owner, Dec 2): the saved "swipe_hands" is no longer read. The pose check only vouches for someone in a
        // lit room, so in a dim one the edge and body rules stay as they are without it
        val lit = Presence.brightness !in 0 until PoseCheck.DIM
        return SwipeLogic.Tuning(p.getBoolean("swipe_arms", true), false,
            (p.getString("swipe_sensitivity", "normal") ?: "normal").takeIf { it in SwipeLogic.SENSITIVITY } ?: "normal",
            fitted("swipe_arm_travel"), fitted("swipe_arm_ms")?.coerceAtMost(GestureSetup.ARM_MS_MAX), null, null,
            band = p.getInt("swipe_band", 80).coerceIn(50, 100), closeOnly = p.getBoolean("swipe_close", true),
            upDown = upDown(ctx) != "off", upTravel = fitted("swipe_up_travel"), upMs = fitted("swipe_up_ms")?.coerceAtMost(GestureSetup.UP_MS_MAX),
            standing = PoseCheck.trained(ctx).takeIf { it > 0 && PoseCheck.enabled(ctx) && lit },
            bandLo = p.getInt("swipe_band_lo", -1).takeIf { it >= 0 }, bandHi = p.getInt("swipe_band_hi", -1).takeIf { it >= 0 })
    }

    /** Start the detectors over with the saved tuning (gesture setup saved new numbers, or forgot them). */
    fun reset(ctx: Context) { synchronized(this) { detector = listen(SwipeLogic.Swipes(tuning = tuning(ctx))); prev = null } }

    /** What /gesture/tune may change, already checked: null = leave as it is. */
    class Change(
        val arms: Boolean? = null, val hands: Boolean? = null, val sensitivity: String? = null, val rot: Int? = null, val mirror: Boolean? = null,
        val band: Int? = null, val close: Boolean? = null, val upDown: String? = null, val upDownPanes: List<String>? = null,
        val transition: String? = null, val arrows: Boolean? = null, val pose: Boolean? = null,
    )

    /**
     * Change the tuning and start the detectors over with it. Returns why not, or null. Both kinds of swipe off is refused: that
     * is "Swipe between panes" off.
     */
    fun tune(ctx: Context, c: Change): String? {
        val now = tuning(ctx)
        if (!(c.arms ?: now.arms)) return "arm swipes are the only kind now; switch Swipe between panes off instead"
        val ed = Kiosk.prefs(ctx).edit()
        c.arms?.let { ed.putBoolean("swipe_arms", it) }
        c.hands?.let { ed.putBoolean("swipe_hands", it) }
        c.sensitivity?.let { ed.putString("swipe_sensitivity", it) }
        c.rot?.let { ed.putInt("gesture_rot", it) }
        c.mirror?.let { ed.putBoolean("gesture_mirror", it) }
        c.band?.let { ed.putInt("swipe_band", it).remove("swipe_band_lo").remove("swipe_band_hi").remove("pose_lo").remove("pose_hi") }   // a width chosen by hand replaces marked sides
        c.close?.let { ed.putBoolean("swipe_close", it) }
        c.upDown?.let { ed.putString("swipe_updown", it) }
        c.upDownPanes?.let { ed.putString("swipe_panes_updown", it.joinToString(",")) }
        c.transition?.let { ed.putString("pane_transition", it) }
        c.arrows?.let { ed.putBoolean("swipe_arrows", it) }
        c.pose?.let { ed.putBoolean("swipe_pose", it) }
        ed.commit()
        if (c.pose == false) PoseCheck.close()          // the memory of its model is freed at once
        synchronized(this) { detector = listen(SwipeLogic.Swipes(tuning = tuning(ctx))); prev = null }
        Kiosk.log("settings", "swipe tuning: " + tuning(ctx) + ", camera turned " + Kiosk.prefs(ctx).getInt("gesture_rot", 270) +
            ", up/down " + upDown(ctx) + ", pane change " + transition(ctx) + ", pose check " + PoseCheck.enabled(ctx))
        return null
    }

    fun enabled(ctx: Context) = Kiosk.prefs(ctx).getBoolean("swipes", false)

    /** The change a square must make to count for swipes in a normally lit room. Swipes' own number ("swipe_thr"), not presence's
     *  "How close" slider: turning presence up to notice someone across the room must not make swipes take them for an arm. */
    fun threshold(ctx: Context): Int = Kiosk.prefs(ctx).getInt("swipe_thr", 10).coerceIn(3, 40)

    /** One camera frame (the Y plane). [thr] is the change a square must make in this picture ([threshold], lowered in a dark
     *  room). Called on presence's thread, which owns the camera; "someone there" plays no part (SwipeLogic decides alone). */
    @Synchronized fun onFrame(ctx: Context, y: ByteArray, w: Int, h: Int, now: Long, thr: Int, videoPlaying: Boolean) {
        if (GestureSetupScreen.onFrame(y, w, h, now, thr)) { prev = null; return }     // a setup is running: it has the camera's looks
        if (!enabled(ctx) || videoPlaying) { prev = null; return }
        if (detector.tuning != tuning(ctx)) detector = listen(SwipeLogic.Swipes(tuning = tuning(ctx)))     // the tuning saved before a start
        val grid = MotionFeatures.grid(y, w, h)
        val before = prev; prev = grid
        if (before == null) return
        val p = Kiosk.prefs(ctx)
        val rot = p.getInt("gesture_rot", 270)
        // the margins the owner left out of the camera's view (PresenceZone) do not count for swipes either
        val key = Presence.zone(ctx).toString() + "|" + rot
        if (key != maskKey) { maskKey = key; mask = Presence.maskFor(ctx, MotionFeatures.GW, MotionFeatures.GH) }
        // never below the camera's own noise in this light: four standard deviations (about five mean deviations) is not movement
        val floor = (noise * 5 + 5) / 10
        val use = maxOf(thr, floor)
        val look = MotionFeatures.compare(before, grid, use, mask = mask)
        if (look.changed == 0) noise = if (noise == 0) look.noise else (noise * 15 + look.noise) / 16
        val pos = SwipeLogic.sideways(look.cx, look.cy, rot)
        val up = SwipeLogic.vertical(look.cx, look.cy, rot)
        val (lo, hi, tall) = SwipeLogic.spread(look.minX, look.maxX, look.minY, look.maxY, rot) ?: Triple(pos, pos, false)
        val (upLo, upHi, wide) = SwipeLogic.spreadUp(look.minX, look.maxX, look.minY, look.maxY, rot) ?: Triple(up, up, false)
        keep(now, look.changed, pos, lo, hi, tall, up, upLo, upHi, wide, use, look.noise)
        val d = detector.update(now, look.changed, pos, lo, hi, tall, up, upLo, upHi, wide)
        val pose = PoseCheck.enabled(ctx)
        if (pose) {
            if (d == 0 && detector.waiting) PoseCheck.begin(ctx, y, w, h, rot, now)
            else PoseCheck.watch(ctx, y, w, h, rot, detector.tuning.band, Presence.brightness, look.changed, now)     // who is standing there
        }
        if (d == 0) return
        // the motion rules say swipe: is someone standing still at the mirror, close and in the middle, and was it their arm that moved?
        if (pose) {
            val ok = PoseCheck.allows(ctx, y, w, h, rot, detector.tuning.band, Presence.brightness, now)
            keepStroke("{\"t_ms\":${now and 0x7fffffff},\"detector\":\"pose\",\"result\":\"${PoseCheck.lastVerdict}\",\"dir\":$d,\"shoulders\":${PoseCheck.lastShoulders}}")
            if (!ok) return
        }
        val dir = direction(d, p.getBoolean("gesture_mirror", false))
        val next = dir == "left" || dir == "up"
        val upDown = dir == "up" || dir == "down"
        val mode = upDown(ctx)
        val steps = !upDown || mode == "panes" || mode == "both"
        swipes++; lastMs = now; lastDir = dir
        last = if (upDown) dir else if (next) "next" else "previous"
        Kiosk.log("gesture", "swipe $dir" + if (steps) (if (next) ": next pane" else ": the pane before") else "")
        if (p.getBoolean("swipe_arrows", true)) Kiosk.main.post { Kiosk.activity?.overlayRoot()?.let { SwipeHint.show(it, dir) } }
        if (steps) switchPane(ctx, next, if (upDown) upDownPanes(ctx) else panes(ctx), all = !upDown)
        reportGesture(ctx, "swipe_$dir")
    }

    /** A detector answer as the person made it: +1 / -1 along the picture are their right / left (the picture is the other way
     *  round unless it is [mirrored]); +2 / -2 are down / up. */
    fun direction(d: Int, mirrored: Boolean): String = when (d) {
        2 -> "down"; -2 -> "up"
        else -> if (SwipeLogic.personDir(d, mirrored) < 0) "left" else "right"
    }

    /** The panes a swipe steps through, from the saved list (empty = all of them, in Home Assistant's order). */
    fun panes(ctx: Context): List<String> =
        (Kiosk.prefs(ctx).getString("swipe_panes", "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }

    /** The panes a swipe up or down steps through (empty = none: it then changes no pane). */
    fun upDownPanes(ctx: Context): List<String> =
        (Kiosk.prefs(ctx).getString("swipe_panes_updown", "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }

    /** A pane list as /gesture/swipes takes it: ids of lowercase letters, digits and _, at most 30, or null if it is not one. */
    fun parsePanes(text: String): List<String>? {
        val ids = text.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (ids.size > 30 || ids.any { !Regex("^[a-z0-9_]{1,64}$").matches(it) }) return null
        return ids
    }

    /** The pane after (or before) [current] in [list], going round; the first (or last) one when [current] is not in it. */
    fun step(list: List<String>, current: String?, next: Boolean): String? {
        if (list.isEmpty()) return null
        val i = list.indexOf(current)
        if (i < 0) return if (next) list.first() else list.last()
        return list[(i + (if (next) 1 else -1) + list.size) % list.size]
    }

    /** [list] without the panes Home Assistant no longer has ([known]: the display select's options). A pane deleted after it was put
     *  in a swipe list stays in the mirror's saved list, and a swipe that lands on it is refused, which leaves the mirror stuck at that
     *  end of the list. Unknown [known] (Home Assistant not reached) keeps the list as it is. */
    fun existing(list: List<String>, known: List<String>?): List<String> =
        if (known.isNullOrEmpty()) list else list.filter { it in known }

    /** A pane the mirror switched to itself that Home Assistant has not heard about yet (it could not be reached). The native client
     *  keeps showing it, and it is reported again every 15 s until Home Assistant takes it or a newer swipe replaces it. */
    @Volatile var pending: String? = null; private set

    /** Home Assistant's address, this mirror's token and its display id, or null when the mirror is not set up. */
    private fun login(ctx: Context): Triple<String, String, String>? {
        val p = Kiosk.prefs(ctx)
        val url = p.getString("url", "") ?: ""; val token = p.getString("token", "") ?: ""
        val display = com.nimrod.mirrorkiosk.pane.NativePaneHost.displayOf(url)
        if (token.isEmpty() || display == null) return null
        return try { Triple(com.nimrod.mirrorkiosk.pane.NativePaneHost.originOf(url), token, display) } catch (e: Exception) { null }
    }

    /**
     * Two-way panes: Home Assistant sets the pane (the display's select), and so does the mirror. A swipe picks the next (or previous)
     * pane of [list] here ([all]: an empty list means every pane, in Home Assistant's order), shows it at once in the native renderer
     * (the web page follows the select as before), then tells Glass Panes (POST /api/glass_panes/displays/<id>/pane, which the
     * display's own login may do for its own display only), so the select, the builder and automations stay right. An integration
     * without that address (older than 1.0) gets the select service, as before.
     */
    fun switchPane(ctx: Context, next: Boolean, list: List<String> = panes(ctx), all: Boolean = true) {
        val (base, token, display) = login(ctx) ?: run { Kiosk.log("gesture", "swipe: no address, token or display to switch panes with"); return }
        val host = Kiosk.activity?.nativePane()
        thread(isDaemon = true, name = "gesture-swipe") {
            try {
                val sel = host?.selectState() ?: try { selectState(base, token, "select.glass_panes_$display") } catch (e: Exception) { null }
                val known = ((sel?.get("attributes") as? Map<*, *>)?.get("options") as? List<*>)?.filterIsInstance<String>()
                val kept = existing(list, known)
                if (kept.size < list.size) Kiosk.log("gesture", "swipe: skipping panes Home Assistant no longer has: " + (list - kept.toSet()).joinToString(", "))
                val steps = if (list.isEmpty()) (if (all) known ?: emptyList() else emptyList()) else kept
                val target = step(steps, Kiosk.shownPane.ifEmpty { sel?.get("state") as? String ?: "" }, next)
                    ?: run { Kiosk.log("gesture", "swipe: no panes chosen for this direction"); return@thread }
                host?.showLocal(target)
                pending = target
                report(base, token, display, target)
            } catch (e: Exception) { Kiosk.log("gesture", "swipe: switching panes failed: " + e.javaClass.simpleName) }
        }
    }

    /** Tell Home Assistant the pane [target]; when it can't be reached, try again every 15 s while [target] is still the newest swipe. */
    private fun report(base: String, token: String, display: String, target: String) {
        while (pending == target) {
            try {
                var code = post("$base/api/glass_panes/displays/$display/pane", "{\"pane\":\"$target\"}", token)
                if (code == 404 || code == 403) code = post("$base/api/services/select/select_option",            // older than 1.0, or a login made by hand
                    "{\"entity_id\":\"select.glass_panes_$display\",\"option\":\"$target\"}", token)
                Kiosk.log("gesture", "swipe: $target answered $code")
                if (pending == target) pending = null           // taken, or refused for good (a refusal is not retried)
            } catch (e: java.io.IOException) {
                Kiosk.log("gesture", "swipe: Home Assistant not reached (" + e.javaClass.simpleName + "), trying again in 15 s")
                Thread.sleep(15_000)
            }
        }
    }

    /** The integration answered 404 for a gesture: it is older than this app, so the rest of this run stays quiet. */
    @Volatile private var gesturesUnknown = false

    /**
     * Tell Home Assistant a gesture was made ("swipe_left", "swipe_right", "swipe_up", "swipe_down"), for its automations: POST
     * /api/glass_panes/displays/<id>/gesture, which the display's own login may do for its own display. Told once, never retried
     * (a gesture that arrives a minute late is worse than one that is lost); only the word goes, no numbers and no picture.
     */
    fun reportGesture(ctx: Context, gesture: String) {
        if (gesturesUnknown) return
        val (base, token, display) = login(ctx) ?: return
        thread(isDaemon = true, name = "gesture-report") {
            try {
                val code = post("$base/api/glass_panes/displays/$display/gesture", "{\"gesture\":\"$gesture\"}", token)
                if (code == 404) { gesturesUnknown = true; Kiosk.log("gesture", "Home Assistant's Glass Panes does not take gestures yet (needs a newer integration)") }
                else if (code !in 200..299) Kiosk.log("gesture", "$gesture answered $code")
            } catch (e: Exception) { Kiosk.log("gesture", "$gesture not told to Home Assistant (" + e.javaClass.simpleName + ")") }
        }
    }

    private fun post(url: String, body: String, token: String): Int {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 10000; c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Authorization", "Bearer $token"); c.setRequestProperty("Content-Type", "application/json")
        try {
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            return c.responseCode
        } finally { c.disconnect() }
    }

    private fun selectState(base: String, token: String, entity: String): Map<String, Any?>? {
        val c = URL("$base/api/states/$entity").openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 10000
        c.setRequestProperty("Authorization", "Bearer $token")
        return try {
            if (c.responseCode !in 200..299) null
            else @Suppress("UNCHECKED_CAST") (com.nimrod.mirrorkiosk.pane.Json.parse(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }) as? Map<String, Any?>)
        } finally { c.disconnect() }
    }

    private fun counts(m: Map<String, Int>) = m.entries.joinToString(",") { "\"${it.key}\":${it.value}" }
    private fun ids(list: List<String>) = list.joinToString(",") { "\"$it\"" }

    fun json(ctx: Context?): String {
        val p = ctx?.let { Kiosk.prefs(it) }
        val list = ctx?.let { panes(it) } ?: emptyList()
        return "{\"swipes_on\":${p?.getBoolean("swipes", false) ?: false},\"swipes\":$swipes,\"last\":\"$last\"," +
            "\"seconds_since_swipe\":${if (lastMs == 0L) -1 else (Kiosk.mono() - lastMs) / 1000}," +
            "\"panes\":[${ids(list)}]," +
            "\"hand_swipes\":${detector.hands},\"up_down_swipes\":${detector.upDowns},\"noise\":$noise,\"looks_recorded\":$looksSeen,\"body_peak\":${maxOf(detector.arm.bodyPeak, detector.vert.bodyPeak)}," +
            "\"near_misses\":{${counts(detector.arm.misses)},\"too_early\":$early," +
            "\"hand\":{${counts(detector.hand.misses)}},\"up_down\":{${counts(detector.vert.misses)}}}," +
            (ctx?.let { c -> tuning(c).let { t ->
                "\"tuning\":{\"arms\":${t.arms},\"hands\":${t.hands},\"sensitivity\":\"${t.sensitivity}\"," +
                    "\"rotation\":${Kiosk.prefs(c).getInt("gesture_rot", 270)},\"mirrored\":${Kiosk.prefs(c).getBoolean("gesture_mirror", false)}," +
                    "\"arm_travel\":${t.armTravel},\"arm_ms\":${t.armMs},\"hand_travel\":${t.handTravel},\"hand_ms\":${t.handMs},\"up_travel\":${t.upTravel},\"up_ms\":${t.upMs}," +
                    "\"band\":${t.band},\"close_only\":${t.closeOnly},\"up_down\":\"${upDown(c)}\",\"up_down_panes\":[${ids(upDownPanes(c))}]," +
                    "\"transition\":\"${transition(c)}\",\"arrows\":${Kiosk.prefs(c).getBoolean("swipe_arrows", true)}," +
                    "\"pose_check\":${PoseCheck.enabled(c)},\"pose_shoulders\":${PoseCheck.trained(c)}," +
                    "\"band_lo\":${t.bandLo},\"band_hi\":${t.bandHi},\"pose_far\":${Kiosk.prefs(c).getInt("pose_far_pm", 0)}}"
            } } ?: "\"tuning\":null") + ",\"pose\":" + PoseCheck.json(ctx) + ",\"setup\":" + GestureSetupScreen.json(ctx) + "}"
    }
}
