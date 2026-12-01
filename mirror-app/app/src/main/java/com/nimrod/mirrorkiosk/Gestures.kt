package com.nimrod.mirrorkiosk

import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Swipe between panes, all the time, with a whole arm or just a hand (SwipeLogic.Swipes) (setting "swipes", off by default; GET /gesture/swipes?on=1). Presence hands over every
 * camera frame; each becomes a 32 x 24 brightness grid in memory (MotionFeatures), is compared with the one before, and only the
 * motion numbers go to [SwipeLogic]. No picture is kept, sent or shown.
 *
 * A swipe counts only once someone has been in front of the mirror for 1.5 s (walking in is not a swipe) and not while a video plays.
 * A sweep to the person's left shows the next pane, to their right the one before, as on a phone: from the list in "swipe_panes"
 * (GET /gesture/swipes?panes=a,b,c) or, with none, Home Assistant's own order of all panes. The mirror switches itself and tells
 * Glass Panes, so the display's pane selector (select.glass_panes_<display>) follows ([switchPane]).
 */
object Gestures {
    @Volatile var swipes = 0; private set
    @Volatile var last = ""; private set
    @Volatile var lastMs = 0L; private set
    /** Swipes seen before someone had been there 1.5 s (walking up), so not acted on. */
    @Volatile var early = 0; private set
    private var prev: IntArray? = null
    private var detector = SwipeLogic.Swipes()

    /** The owner's tuning, from the settings (GET /gesture/tune). */
    fun tuning(ctx: Context): SwipeLogic.Tuning {
        val p = Kiosk.prefs(ctx)
        fun fitted(k: String): Int? = if (p.contains(k)) p.getInt(k, 0).takeIf { it > 0 } else null
        return SwipeLogic.Tuning(p.getBoolean("swipe_arms", true), p.getBoolean("swipe_hands", true),
            (p.getString("swipe_sensitivity", "normal") ?: "normal").takeIf { it in SwipeLogic.SENSITIVITY } ?: "normal",
            fitted("swipe_arm_travel"), fitted("swipe_arm_ms"), fitted("swipe_hand_travel"), fitted("swipe_hand_ms"))
    }

    /** Start the detectors over with the saved tuning (gesture setup saved new numbers, or forgot them). */
    fun reset(ctx: Context) { synchronized(this) { detector = SwipeLogic.Swipes(tuning = tuning(ctx)); prev = null } }

    /**
     * Change the tuning (any of arms, hands, sensitivity, rot, mirror; already checked) and start the detectors over with it. Returns
     * why not, or null. Both kinds of swipe off is refused: that is "Swipe between panes" off.
     */
    fun tune(ctx: Context, arms: Boolean?, hands: Boolean?, sensitivity: String?, rot: Int?, mirror: Boolean?): String? {
        val now = tuning(ctx)
        if (!(arms ?: now.arms) && !(hands ?: now.hands)) return "keep arm or hand swipes on (switch Swipe between panes off instead)"
        val ed = Kiosk.prefs(ctx).edit()
        arms?.let { ed.putBoolean("swipe_arms", it) }
        hands?.let { ed.putBoolean("swipe_hands", it) }
        sensitivity?.let { ed.putString("swipe_sensitivity", it) }
        rot?.let { ed.putInt("gesture_rot", it) }
        mirror?.let { ed.putBoolean("gesture_mirror", it) }
        ed.commit()
        synchronized(this) { detector = SwipeLogic.Swipes(tuning = tuning(ctx)); prev = null }
        Kiosk.log("settings", "swipe tuning: " + tuning(ctx) + ", camera turned " + Kiosk.prefs(ctx).getInt("gesture_rot", 270))
        return null
    }

    fun enabled(ctx: Context) = Kiosk.prefs(ctx).getBoolean("swipes", false)

    /** One camera frame (the Y plane). [thr] is presence's change threshold for this picture; [someoneForMs] how long someone has
     *  been there (0 = nobody). Called on presence's thread. */
    @Synchronized fun onFrame(ctx: Context, y: ByteArray, w: Int, h: Int, now: Long, thr: Int, someoneForMs: Long, videoPlaying: Boolean) {
        if (GestureSetupScreen.onFrame(y, w, h, now, thr)) { prev = null; return }     // a setup is running: it has the camera's looks
        if (!enabled(ctx) || videoPlaying) { prev = null; return }
        if (detector.tuning != tuning(ctx)) detector = SwipeLogic.Swipes(tuning = tuning(ctx))     // the tuning saved before a start
        val grid = MotionFeatures.grid(y, w, h)
        val before = prev; prev = grid
        if (before == null) return
        val look = MotionFeatures.compare(before, grid, thr)
        val p = Kiosk.prefs(ctx)
        val rot = p.getInt("gesture_rot", 270)
        val pos = SwipeLogic.sideways(look.cx, look.cy, rot)
        val (lo, hi, tall) = SwipeLogic.spread(look.minX, look.maxX, look.minY, look.maxY, rot) ?: Triple(pos, pos, false)
        val d = detector.update(now, look.changed, pos, lo, hi, tall, SwipeLogic.vertical(look.cx, look.cy, rot))
        if (d == 0) return
        if (someoneForMs < 1500) { early++; return }
        val next = SwipeLogic.personDir(d, p.getBoolean("gesture_mirror", false)) < 0
        swipes++; lastMs = now; last = if (next) "next" else "previous"
        Kiosk.log("gesture", "swipe: $last pane")
        Kiosk.main.post { flash(ctx, next) }
        switchPane(ctx, next)
    }

    /** The panes a swipe steps through, from the saved list (empty = all of them, in Home Assistant's order). */
    fun panes(ctx: Context): List<String> =
        (Kiosk.prefs(ctx).getString("swipe_panes", "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }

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

    /** A pane the mirror switched to itself that Home Assistant has not heard about yet (it could not be reached). The native client
     *  keeps showing it, and it is reported again every 15 s until Home Assistant takes it or a newer swipe replaces it. */
    @Volatile var pending: String? = null; private set

    /**
     * Two-way panes: Home Assistant sets the pane (the display's select), and so does the mirror. A swipe picks the next (or previous)
     * pane here, shows it at once in the native renderer (the web page follows the select as before), then tells Glass Panes
     * (POST /api/glass_panes/displays/<id>/pane, which the display's own login may do for its own display only), so the select, the
     * builder and automations stay right. An integration without that address (older than 1.0) gets the select service, as before.
     */
    fun switchPane(ctx: Context, next: Boolean) {
        val p = Kiosk.prefs(ctx)
        val url = p.getString("url", "") ?: ""; val token = p.getString("token", "") ?: ""
        val display = com.nimrod.mirrorkiosk.pane.NativePaneHost.displayOf(url)
        if (token.isEmpty() || display == null) { Kiosk.log("gesture", "swipe: no address, token or display to switch panes with"); return }
        val host = Kiosk.activity?.nativePane()
        thread(isDaemon = true, name = "gesture-swipe") {
            try {
                val base = com.nimrod.mirrorkiosk.pane.NativePaneHost.originOf(url)
                val sel = host?.selectState() ?: try { selectState(base, token, "select.glass_panes_$display") } catch (e: Exception) { null }
                val list = panes(ctx).ifEmpty { ((sel?.get("attributes") as? Map<*, *>)?.get("options") as? List<*>)?.filterIsInstance<String>() ?: emptyList() }
                val target = step(list, Kiosk.shownPane.ifEmpty { sel?.get("state") as? String ?: "" }, next) ?: return@thread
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

    /** A big arrow for a moment, so the person sees the swipe was taken even before the new pane is drawn. */
    private fun flash(ctx: Context, next: Boolean) {
        val root = Kiosk.activity?.overlayRoot() ?: return
        val t = TextView(ctx).apply {
            text = if (next) "▶" else "◀"
            setTextColor(Color.argb(220, 255, 255, 255)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 96f)
            gravity = Gravity.CENTER; alpha = 0f
        }
        root.addView(t, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            (if (next) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL))
        t.animate().alpha(1f).setDuration(120).withEndAction {
            t.animate().alpha(0f).setStartDelay(500).setDuration(300).withEndAction { root.removeView(t) }.start()
        }.start()
    }

    fun json(ctx: Context?): String {
        val p = ctx?.let { Kiosk.prefs(it) }
        val list = ctx?.let { panes(it) } ?: emptyList()
        return "{\"swipes_on\":${p?.getBoolean("swipes", false) ?: false},\"swipes\":$swipes,\"last\":\"$last\"," +
            "\"seconds_since_swipe\":${if (lastMs == 0L) -1 else (Kiosk.mono() - lastMs) / 1000}," +
            "\"panes\":[${list.joinToString(",") { "\"$it\"" }}]," +
            "\"hand_swipes\":${detector.hands}," +
            "\"near_misses\":{${detector.arm.misses.entries.joinToString(",") { "\"${it.key}\":${it.value}" }},\"too_early\":$early," +
            "\"hand\":{${detector.hand.misses.entries.joinToString(",") { "\"${it.key}\":${it.value}" }}}}," +
            (ctx?.let { c -> tuning(c).let { t ->
                "\"tuning\":{\"arms\":${t.arms},\"hands\":${t.hands},\"sensitivity\":\"${t.sensitivity}\"," +
                    "\"rotation\":${Kiosk.prefs(c).getInt("gesture_rot", 270)},\"mirrored\":${Kiosk.prefs(c).getBoolean("gesture_mirror", false)}," +
                    "\"arm_travel\":${t.armTravel},\"arm_ms\":${t.armMs},\"hand_travel\":${t.handTravel},\"hand_ms\":${t.handMs}}"
            } } ?: "\"tuning\":null") + ",\"setup\":" + GestureSetupScreen.json(ctx) + "}"
    }
}
