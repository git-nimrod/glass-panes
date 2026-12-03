package com.nimrod.mirrorkiosk

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Gesture setup on the mirror, one sweep at a time (owner, Dec 2: the timed setup counted the arm coming back and other movement
 * as sweeps). GET /gesture/setup?start=1 opens it; the person then picks a gesture (Home Assistant's setup screen, step=<id>, or a
 * hand raised to their head for the next one), stands still, makes ONE sweep, sees what was caught, and keeps it (keep=1, or a hand
 * raised to their head) or does it again (redo=1). finish=1 fits what was kept ([GestureSetup.fitManual]) and saves it.
 *
 * While it runs:
 * - the camera works at its quickest frame rate (Presence.useFast), so a sweep is seen in more looks;
 * - the body-outline model takes all four cores (PoseCheck.useAllCores): about twice as many looks a second for the figure;
 * - the body-outline model follows the person (PoseCheck.follow, about six looks a second) and the screen draws them as a stick
 *   figure, from the 17 body points only: the picture itself is never shown, kept or sent;
 * - while the person stands still between sweeps, their shoulder width and head line are measured for the pose check and for
 *   "only notice something tall";
 * - normal swipes are paused, so a sweep never changes the pane.
 * Numbers only, as everywhere: camera frames become MotionFeatures looks and body points here and nothing else.
 *
 * Where to stand, and where it should work (owner, Dec 2): a setup opens on "spot", which tells the person how to stand in the
 * camera's view (step back, step closer, to your left or right) until it is a good place to teach from. They can also MARK areas
 * by standing at their edges (place=<id>, then mark=1 or a hand raised to the head): the two sides and the back of where swipes
 * should work, and the two sides of where presence should notice them. A mark is saved at once (it is their choice, not a fit).
 */
object GestureSetupScreen {
    private const val RESULT_MS = 12_000L
    /** A setup nobody touches for this long ends by itself, nothing saved. */
    private const val IDLE_MS = 10 * 60_000L
    private val lock = Any()
    @Volatile private var session: GestureSetup.Manual? = null
    /** idle | running | done | failed | stopped */
    @Volatile var state = "idle"; private set
    private var prev: IntArray? = null
    private var app: Context? = null
    private var view: SetupView? = null
    private var touchedMs = 0L

    // what the body-outline model saw while the person stood still: for the pose check and the head line
    private val shoulders = ArrayList<Int>()
    private val heads = ArrayList<Int>()
    private var poseRot = 270
    private var poseSeenMs = 0L
    @Volatile private var pose: PoseLogic.Pose? = null
    // a hand raised to the head means "keep it" (or "next"): only after it was seen down, and for two looks in a row
    private var handDown = false
    private var handUpLooks = 0
    private var handPhase: GestureSetup.Manual.Phase? = null
    @Volatile private var finishAsked = false
    @Volatile private var markAsked = false
    /** Fewer found looks than this and the person was not measured (the pose check stays as it was). */
    const val POSE_MIN_LOOKS = 3

    /** A place step: [id], what the mirror says, and what to do. */
    class Spot(val id: String, val title: String, val detail: String)

    val SPOTS = listOf(
        Spot("spot", "Stand where you usually stand", "The figure shows how the mirror sees you. Follow the hints until it says this is a good spot"),
        Spot("swipe_left", "Swipe area: your left edge", "Step to your left as far as swipes should still work"),
        Spot("swipe_right", "Swipe area: your right edge", "Step to your right as far as swipes should still work"),
        Spot("swipe_far", "Swipe area: the back", "Step back as far as swipes should still work"),
        Spot("presence_left", "Presence: your left edge", "Step to your left as far as the mirror should still notice you"),
        Spot("presence_right", "Presence: your right edge", "Step to your right as far as the mirror should still notice you"),
    )
    /** The step being placed now (a [SPOTS] id), or null: teaching sweeps. */
    @Volatile private var placing: String? = null
    private val recent = ArrayList<PoseLogic.Shoulders>()        // the last few looks that found the person, newest last
    private val marks = linkedMapOf<String, PoseLogic.Shoulders>()

    /** Where the person is now: the middle one of the last few looks (by where their shoulders' middle is). */
    private fun here(): PoseLogic.Shoulders? = synchronized(lock) { recent.sortedBy { it.centrePm }.getOrNull((recent.size - 1) / 2) }

    /** Start (or change) a place step. */
    fun place(id: String): String? {
        if (!running()) return "no gesture setup is running"
        if (SPOTS.none { it.id == id }) return "place must be one of " + SPOTS.joinToString(", ") { it.id }
        touchedMs = Kiosk.mono()
        synchronized(lock) { placing = id; handDown = false; handUpLooks = 0 }
        return null
    }

    /** Leave the place step without marking it. */
    fun skip(): String? {
        if (!running()) return "no gesture setup is running"
        if (placing == null) return "there is no place to skip"
        touchedMs = Kiosk.mono()
        advance()
        return null
    }

    /** After a place step: the next of its group (left, right, back), or back to teaching sweeps. */
    private fun advance() {
        placing = when (placing) { "swipe_left" -> "swipe_right"; "swipe_right" -> "swipe_far"; "presence_left" -> "presence_right"; else -> null }
        synchronized(lock) { handDown = false; handUpLooks = 0 }
    }

    /** Mark the place the person stands at for the step being placed, and save what it means. */
    fun mark(): String? {
        val ctx = app ?: return "no gesture setup is running"
        if (!running()) return "no gesture setup is running"
        val id = placing ?: return "there is no place to mark"
        val at = here() ?: return "the mirror cannot see your shoulders; step back a little and try again"
        touchedMs = Kiosk.mono()
        marks[id] = at
        val ed = Kiosk.prefs(ctx).edit()
        when (id) {
            "swipe_right" -> marks["swipe_left"]?.let { other ->
                val (begin, stand) = PoseLogic.swipeArea(other, at)
                ed.putInt("swipe_band_lo", begin.first).putInt("swipe_band_hi", begin.last).putInt("pose_lo", stand.first).putInt("pose_hi", stand.last)
            }
            "swipe_far" -> ed.putInt("pose_far_pm", PoseLogic.farShoulders(at))
            "presence_right" -> marks["presence_left"]?.let { other ->
                val (l, r) = PoseLogic.presenceMargins(other, at)
                ed.putInt("zone_left", l).putInt("zone_right", r)
            }
        }
        ed.commit()
        Gestures.reset(ctx)
        Kiosk.log("gesture", "setup: marked $id at ${at.centrePm} across, shoulders ${at.widthPm} wide")
        advance()
        return null
    }

    fun running() = state == "running"

    /** Start a setup. Returns why not, or null. */
    fun start(ctx: Context): String? {
        if (running()) return "a gesture setup is already running"
        if (Presence.cameras == 0) return "the mirror has no camera"
        app = ctx.applicationContext
        synchronized(lock) {
            session = GestureSetup.Manual(); prev = null; shoulders.clear(); heads.clear()
            handDown = false; handUpLooks = 0; handPhase = null; pose = null
            recent.clear(); marks.clear()
        }
        placing = "spot"                        // first: a good place to stand
        finishAsked = false
        poseRot = Kiosk.prefs(ctx).getInt("gesture_rot", 270)
        touchedMs = Kiosk.mono()
        state = "running"
        PoseCheck.useAllCores(ctx, true)        // the screen is ours: twice the looks for the stick figure
        PoseCheck.warm(ctx)
        PoseCheck.followAfresh()
        Presence.useFast(ctx, true)             // the quickest frame rate while it runs
        Presence.sync(ctx)                      // and the camera on, even with presence and swipes both off
        Kiosk.log("gesture", "setup started (one sweep at a time)")
        Kiosk.main.post { show(); loop() }
        return null
    }

    /** Stop a running setup: nothing is saved. */
    fun stop(): String? {
        if (!running()) return "no gesture setup is running"
        synchronized(lock) { session?.stop() }
        finish(stopped = true)
        return null
    }

    /** Forget every sample and fitted number; the camera turn and mirroring stay as they are. */
    fun forget(ctx: Context): String? {
        if (running()) return "a gesture setup is running; stop it first"
        Kiosk.prefs(ctx).edit().remove("gesture_samples").remove("gesture_samples2").remove("gesture_setup_sessions").remove("gesture_setup_last")
            .remove("swipe_arm_travel").remove("swipe_arm_ms").remove("swipe_hand_travel").remove("swipe_hand_ms")
            .remove("swipe_up_travel").remove("swipe_up_ms")
            .remove("pose_shoulders_pm").remove("pose_head_pm").putBoolean("swipe_pose", false)
            .remove("swipe_band_lo").remove("swipe_band_hi").remove("pose_lo").remove("pose_hi").remove("pose_far_pm").commit()
        PoseCheck.close()
        Gestures.reset(ctx)
        state = "idle"
        Kiosk.log("gesture", "setup forgotten: built-in swipe numbers again")
        return null
    }

    private fun with(what: (GestureSetup.Manual, Long) -> Boolean, refused: String): String? {
        if (!running()) return "no gesture setup is running"
        val now = Kiosk.mono()
        touchedMs = now
        val ok = synchronized(lock) { session?.let { what(it, now) } ?: false }
        return if (ok) null else refused
    }

    /** Teach this gesture next (a [GestureSetup.GESTURES] id). */
    fun pick(id: String): String? = with({ s, now -> s.pick(id, now) }, "step must be one of " + GestureSetup.GESTURES.joinToString(", ") { it.id })
        .also { if (it == null) placing = null }

    /** Keep the sweep that was just caught. */
    fun keep(): String? = with({ s, now -> s.keep(now) }, "no sweep is waiting to be kept")

    /** Throw the sweep away and make it again. */
    fun redo(): String? = with({ s, now -> s.redo(now) }, "there is no sweep to do again")

    /** Fit what was kept and save it. */
    fun finishNow(): String? {
        if (!running()) return "no gesture setup is running"
        synchronized(lock) { session?.stop() }
        finish(stopped = false)
        return null
    }

    /** A camera frame from Presence (through Gestures.onFrame). True while a setup uses it, so normal swipes leave it alone. */
    fun onFrame(y: ByteArray, w: Int, h: Int, now: Long, thr: Int): Boolean {
        if (!running()) return false
        val ctx = app
        // the body-outline model follows the person on its own thread; a dim picture is not worth its while
        if (ctx != null && Presence.brightness !in 0 until PoseCheck.DIM) PoseCheck.follow(ctx, y, w, h, poseRot)
        val seen = PoseCheck.lastPose.takeIf { now - PoseCheck.lastPoseMs < 1200 }
        val fresh = PoseCheck.lastPoseMs != poseSeenMs
        poseSeenMs = PoseCheck.lastPoseMs
        pose = seen
        synchronized(lock) {
            val s = session ?: return false
            val grid = MotionFeatures.grid(y, w, h)
            val before = prev; prev = grid
            if (before != null) {
                val l = MotionFeatures.compare(before, grid, thr)
                s.look(now, GestureSetup.Axes.of(l.changed, l.cx, l.cy, l.minX, l.maxX, l.minY, l.maxY))
            }
            if (s.phase != handPhase) { handPhase = s.phase; handDown = false; handUpLooks = 0 }
            if (fresh) {
                val found = PoseLogic.shoulders(seen)
                if (found != null) { recent.add(found); if (recent.size > 5) recent.removeAt(0) } else if (recent.isNotEmpty()) recent.removeAt(0)
            }
            if (fresh && seen != null) {
                // standing still between sweeps: measure the person (shoulders for the pose check, the head line for "something tall")
                if (s.phase == GestureSetup.Manual.Phase.SETTLE && shoulders.size < 60) PoseLogic.shoulders(seen)?.let {
                    shoulders.add(it.widthPm); if (it.headPm >= 0) heads.add(it.headPm)
                }
                val up = PoseLogic.handOnHead(seen)
                if (!up) { handDown = true; handUpLooks = 0 }
                else if (handDown && ++handUpLooks >= 2) {
                    handDown = false; handUpLooks = 0
                    touchedMs = now
                    if (placing != null) markAsked = true                       // standing at an edge: "mark it here"
                    else when (s.phase) {
                        GestureSetup.Manual.Phase.CAUGHT -> s.keep(now)
                        GestureSetup.Manual.Phase.PICK -> {
                            val next = GestureSetup.GESTURES.firstOrNull { s.count(it.id) < GestureSetup.TARGET }
                            if (next != null && s.gesture == null && s.kept.isEmpty()) s.pick(next.id, now)      // "start with the first"
                            else if (s.gesture == null && s.kept.isNotEmpty()) finishAsked = true                    // "that's all": save it
                        }
                        else -> { }
                    }
                }
            }
        }
        return true
    }

    private fun loop() {
        if (!running()) return
        if (finishAsked) { finishAsked = false; finishNow(); return }
        if (markAsked) { markAsked = false; mark() }
        if (Kiosk.mono() - touchedMs > IDLE_MS) { Kiosk.log("gesture", "setup left alone for 10 minutes"); stop(); return }
        view?.update()
        Kiosk.main.postDelayed({ loop() }, 150)
    }

    private fun finish(stopped: Boolean) {
        val ctx = app ?: return
        val s = synchronized(lock) { session } ?: return
        Presence.useFast(ctx, false)
        PoseCheck.useAllCores(ctx, false)       // back to one core for everyday swipes
        if (stopped) {
            state = "stopped"
            Kiosk.log("gesture", "setup stopped, nothing saved")
            Presence.sync(ctx)
            Kiosk.main.post { hide() }
            return
        }
        val p = Kiosk.prefs(ctx)
        val pool = GestureSetup.decode(p.getString("gesture_samples2", ""))
        val f = synchronized(lock) { GestureSetup.fitManual(s.kept, p.getInt("gesture_rot", 270), p.getBoolean("gesture_mirror", false), pool) }
        val sessions = p.getInt("gesture_setup_sessions", 0) + if (f.ok) 1 else 0
        // the person was measured when enough looks found their shoulders, and the camera turn those looks used is the one kept
        val found = synchronized(lock) { ArrayList(shoulders) }
        val wide = PoseLogic.median(found).takeIf { f.ok && found.size >= POSE_MIN_LOOKS && f.rot == poseRot }
        val head = synchronized(lock) { ArrayList(heads) }.let { PoseLogic.median(it).takeIf { _ -> wide != null && it.size >= POSE_MIN_LOOKS } }
        val result = resultJson(f, s, sessions, wide, found.size, head)
        val ed = p.edit().putString("gesture_setup_last", result)
        if (f.ok) {
            fun put(k: String, v: Int?) { if (v != null) ed.putInt(k, v) else ed.remove(k) }
            ed.putInt("gesture_rot", f.rot).putBoolean("gesture_mirror", f.mirrored).putString("gesture_samples2", GestureSetup.encode(f.pool))
                .remove("gesture_samples")          // the timed setup's pool held the arm coming back as sweeps: not learned from again
                .putInt("gesture_setup_sessions", sessions).putString("swipe_sensitivity", "normal").putBoolean("swipes", true)
            put("swipe_arm_travel", f.armTravel); put("swipe_arm_ms", f.armMs); put("swipe_hand_travel", f.handTravel); put("swipe_hand_ms", f.handMs)
            put("swipe_up_travel", f.upTravel); put("swipe_up_ms", f.upMs)
            ed.putBoolean("swipe_arms", true)
            if (f.handTravel != null) ed.putBoolean("swipe_hands", true)
            if (wide != null) ed.putInt("pose_shoulders_pm", wide).putBoolean("swipe_pose", true)
            if (head != null) ed.putInt("pose_head_pm", head)
        }
        ed.commit()
        Gestures.reset(ctx)
        state = if (f.ok) "done" else "failed"
        Presence.sync(ctx)
        Kiosk.log("gesture", "setup " + state + ": " + result)
        Kiosk.main.post {
            view?.result(f, wide != null)
            Kiosk.main.postDelayed({ if (!running()) hide() }, RESULT_MS)
        }
    }

    private fun counts(m: Map<String, Int>) = "{" + m.entries.joinToString(",") { "\"${it.key}\":${it.value}" } + "}"

    private fun resultJson(f: GestureSetup.ManualFit, s: GestureSetup.Manual, sessions: Int, wide: Int?, poseLooks: Int, head: Int?): String =
        "{\"ok\":${f.ok},\"problem\":" + (f.problem?.let { "\"" + AudioLogic.jsonEscape(it) + "\"" } ?: "null") +
            ",\"kept\":${counts(f.keptCount)},\"used\":${counts(f.used)},\"redone\":${s.redone},\"missed\":${s.missed}," +
            // the old names, so an older Home Assistant still shows a result
            "\"caught_arm\":${(f.used["arm_left"] ?: 0) + (f.used["arm_right"] ?: 0)},\"arms\":${(f.keptCount["arm_left"] ?: 0) + (f.keptCount["arm_right"] ?: 0)}," +
            "\"caught_hand\":${(f.used["hand_left"] ?: 0) + (f.used["hand_right"] ?: 0)},\"hands\":${(f.keptCount["hand_left"] ?: 0) + (f.keptCount["hand_right"] ?: 0)}," +
            "\"rotation\":${f.rot},\"mirrored\":${f.mirrored},\"arm_travel\":${f.armTravel},\"arm_ms\":${f.armMs}," +
            "\"hand_travel\":${f.handTravel},\"hand_ms\":${f.handMs},\"up_travel\":${f.upTravel},\"up_ms\":${f.upMs}," +
            "\"shoulders\":$wide,\"pose_looks\":$poseLooks,\"head_line\":$head," +
            "\"skipped\":[],\"samples\":${f.pool.size},\"sessions\":$sessions,\"at\":${System.currentTimeMillis() / 1000}}"

    /** The stroke of [c] that is the gesture [g], going by how the camera is turned now (the longer one when that axis has none). */
    private fun shown(c: GestureSetup.Capture, g: GestureSetup.Gesture?): GestureSetup.Stroke? {
        val side = GestureSetup.axisOf(poseRot)
        val axis = if (g?.kind == "up") (if (side == 'y') 'x' else 'y') else side
        return c.on(axis) ?: c.best
    }

    /** The "setup" block of /gesture: what runs now and how the last setup went. Numbers only. */
    fun json(ctx: Context?): String {
        val p = ctx?.let { Kiosk.prefs(it) }
        val pool = GestureSetup.decode(p?.getString("gesture_samples2", ""))
        val live = synchronized(lock) {
            val s = session
            if (!running() || s == null) "" else {
                val c = s.caught?.let { shown(it, s.gesture) }
                ",\"manual\":true,\"step\":" + (s.gesture?.let { "\"${it.id}\"" } ?: "null") + ",\"phase\":\"${s.phase.name.lowercase()}\"," +
                    "\"counts\":${counts(GestureSetup.GESTURES.associate { it.id to s.count(it.id) })},\"target\":${GestureSetup.TARGET}," +
                    "\"count\":${s.gesture?.let { s.count(it.id) } ?: 0}," +
                    "\"caught\":" + (c?.let { "{\"travel\":${it.travel},\"ms\":${it.ms}}" } ?: "null") + "," +
                    "\"redone\":${s.redone},\"missed\":${s.missed},\"person_seen\":${pose?.let { PoseLogic.shoulders(it) } != null}," +
                    "\"place\":" + (placing?.let { "\"$it\"" } ?: "null") + ",\"place_hint\":\"${PoseLogic.place(recent.lastOrNull()).name.lowercase()}\"," +
                    "\"marked\":[" + marks.keys.joinToString(",") { "\"$it\"" } + "]"
            }
        }
        return "{\"state\":\"$state\"$live,\"sessions\":${p?.getInt("gesture_setup_sessions", 0) ?: 0},\"samples\":${pool.size}," +
            "\"fitted\":${p?.contains("swipe_arm_travel") ?: false},\"last\":${p?.getString("gesture_setup_last", null) ?: "null"}}"
    }

    // ---------------------------------------------------------------- the screen

    private fun show() {
        val root = Kiosk.activity?.overlayRoot() ?: return
        hide()
        val v = SetupView(root.context)
        root.addView(v.root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        view = v
        v.update()
    }

    private fun hide() {
        view?.let { (it.root.parent as? FrameLayout)?.removeView(it.root) }
        view = null
    }

    /**
     * The person as a stick figure, from the body points only, turned so it moves like their reflection.
     *
     * Steadied (owner, Dec 2: "flashing pretty heavily... standing perfectly still and I was bouncing around"). The model gives a
     * fresh set of points about six times a second, each a little off from the last, and drops a point whenever it is unsure. So:
     * - the figure is drawn every screen frame and each point EASES towards where the model last put it, instead of jumping;
     * - a point that moved less than [STILL] of the picture's width has not moved (the model's own jitter), so someone standing
     *   still is drawn standing still;
     * - a point the model lost stays where it was and fades out over about half a second; it comes back at 0.3 sure and is only
     *   given up under 0.15, so a point on the edge of sure does not blink.
     * After a sweep is caught, [arrow] shows which way and how far it went, over the figure.
     */
    private class Figure(ctx: Context) : View(ctx) {
        var pose: PoseLogic.Pose? = null
        var mirrored = false
        /** The sweep just caught: its direction on the screen (dx, dy of -1, 0 or 1) and how far (0..1 of the box), or null. */
        var arrow: Triple<Int, Int, Float>? = null
        private val sx = FloatArray(17); private val sy = FloatArray(17)       // where each point is drawn, 0..1 of the picture
        private val seen = FloatArray(17)                                        // how visible each point is, 0..1
        private val held = BooleanArray(17)                                      // the model had it last time
        private var any = false
        private val bone = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 7f; strokeCap = Paint.Cap.ROUND }
        private val joint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val hand = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 140, 60) }
        private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 255, 255, 255); style = Paint.Style.STROKE; strokeWidth = 2f }
        private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(150, 150, 150); textSize = 26f; textAlign = Paint.Align.CENTER }
        private val went = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(93, 202, 165); style = Paint.Style.STROKE; strokeWidth = 12f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

        /** Move every drawn point one screen frame towards where the model last saw it. */
        private fun step() {
            val p = pose
            for (i in 0 until 17) {
                val sure = p != null && p.uw > 0 && p.uh > 0 && p.score[i] >= (if (held[i]) LOSE else FIND)
                held[i] = sure
                if (sure) {
                    val tx = p!!.u[i] / p.uw; val ty = p.v[i] / p.uh
                    if (seen[i] <= 0f) { sx[i] = tx; sy[i] = ty }                       // new: it appears where it is
                    else if (abs(tx - sx[i]) > STILL || abs(ty - sy[i]) > STILL) { sx[i] += (tx - sx[i]) * EASE; sy[i] += (ty - sy[i]) * EASE }
                    seen[i] = minOf(1f, seen[i] + 0.12f)
                } else seen[i] = maxOf(0f, seen[i] - 0.035f)
            }
            any = seen[PoseLogic.L_SHOULDER] > 0f && seen[PoseLogic.R_SHOULDER] > 0f
        }

        override fun onDraw(c: Canvas) {
            step()
            c.drawRoundRect(1f, 1f, width - 1f, height - 1f, 24f, 24f, frame)
            val p = pose
            if (!any || p == null || p.uw <= 0 || p.uh <= 0) c.drawText("Can't see you yet", width / 2f, height / 2f, words)
            else {
                val k = minOf(width.toFloat() / p.uw, height.toFloat() / p.uh)
                val ox = (width - p.uw * k) / 2; val oy = (height - p.uh * k) / 2
                // a camera that is not mirrored shows your right on its left: flipped, the figure moves like your reflection
                fun x(i: Int) = ox + (if (mirrored) sx[i] else 1f - sx[i]) * p.uw * k
                fun y(i: Int) = oy + sy[i] * p.uh * k
                fun alpha(v: Float) = (255 * minOf(1f, v * 1.5f)).toInt()
                for ((a, b) in PoseLogic.BONES) {
                    val v = minOf(seen[a], seen[b]); if (v <= 0f) continue
                    bone.alpha = alpha(v); c.drawLine(x(a), y(a), x(b), y(b), bone)
                }
                for (i in 5..16) {
                    if (seen[i] <= 0f) continue
                    val wrist = i == PoseLogic.L_WRIST || i == PoseLogic.R_WRIST
                    val paint = if (wrist) hand else joint
                    paint.alpha = alpha(seen[i]); c.drawCircle(x(i), y(i), if (wrist) 14f else 7f, paint)
                }
                if (seen[PoseLogic.NOSE] > 0f) {
                    bone.alpha = alpha(seen[PoseLogic.NOSE])
                    c.drawCircle(x(PoseLogic.NOSE), y(PoseLogic.NOSE), maxOf(18f, abs(x(PoseLogic.L_SHOULDER) - x(PoseLogic.R_SHOULDER)) * 0.32f), bone)
                }
                bone.alpha = 255
            }
            arrow?.let { (dx, dy, far) ->
                // across the chest for a sideways sweep, down the middle for one up or down: from where it began to where it got to
                val len = (if (dx != 0) width else height) * far.coerceIn(0.15f, 0.9f)
                val cx = width / 2f; val cy = height * 0.42f
                val x0 = cx - dx * len / 2; val y0 = cy - dy * len / 2; val x1 = cx + dx * len / 2; val y1 = cy + dy * len / 2
                c.drawLine(x0, y0, x1, y1, went)
                val h = 30f
                c.drawLine(x1, y1, x1 - dx * h - dy * h * 0.7f, y1 - dy * h - dx * h * 0.7f, went)
                c.drawLine(x1, y1, x1 - dx * h + dy * h * 0.7f, y1 - dy * h + dx * h * 0.7f, went)
            }
            postInvalidateOnAnimation()                    // every screen frame while it is on the screen: that is what makes it fluid
        }

        private companion object {
            const val FIND = 0.3f; const val LOSE = 0.15f
            const val STILL = 0.012f                       // of the picture: under this a point has not moved
            const val EASE = 0.22f                         // of the way there each screen frame
        }
    }

    private data class Snapshot(val g: GestureSetup.Gesture?, val phase: GestureSetup.Manual.Phase, val count: Int, val caught: GestureSetup.Stroke?, val any: Boolean)

    /** Black, so the glass stays a mirror around the words; big type, read from a couple of metres away. */
    private class SetupView(private val ctx: Context) {
        val root = FrameLayout(ctx).apply { setBackgroundColor(Color.argb(235, 0, 0, 0)); isClickable = true }
        private val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(64, 0, 64, 0) }
        private fun text(sp: Float, color: Int) = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color); gravity = Gravity.CENTER
        }
        private val green = Color.rgb(93, 202, 165)
        private val head = text(20f, Color.rgb(150, 150, 150))
        private val title = text(44f, Color.WHITE)
        private val detail = text(24f, Color.rgb(170, 170, 170))
        private val dots = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        private val figure = Figure(ctx)
        private val now = text(40f, green)
        private val how = text(22f, Color.rgb(170, 170, 170))
        private val dot = 30
        private var dotsFor = ""

        init {
            listOf(head, title, detail, dots).forEach {
                col.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 24 })
            }
            col.addView(figure, LinearLayout.LayoutParams(420, 560).apply { topMargin = 36 })
            listOf(now, how).forEach {
                col.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 28 })
            }
            root.addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }

        private fun circle(on: Boolean) = View(root.context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (on) setColor(green) else { setColor(Color.TRANSPARENT); setStroke(3, Color.rgb(136, 135, 128)) }
            }
        }

        fun update() {
            figure.pose = pose
            figure.mirrored = Kiosk.prefs(ctx).getBoolean("gesture_mirror", false)
            val snap = synchronized(lock) {
                val s = session ?: return
                Snapshot(s.gesture, s.phase, s.gesture?.let { s.count(it.id) } ?: 0, s.caught?.let { shown(it, s.gesture) }, s.kept.isNotEmpty())
            }
            // the sweep just caught, as an arrow over the figure: which way it went on the screen, and how far
            figure.arrow = snap.caught?.takeIf { snap.phase == GestureSetup.Manual.Phase.CAUGHT }?.let { st ->
                if (snap.g?.kind == "up") Triple(0, GestureSetup.verticalDir(st.dir, poseRot), st.travel / 1000f)
                else Triple(GestureSetup.sidewaysDir(st.dir, poseRot).let { d -> if (figure.mirrored) d else -d }, 0, st.travel / 1000f)
            }
            val spot = placing?.let { id -> SPOTS.firstOrNull { it.id == id } }
            if (spot != null) {
                head.text = "Gesture setup · where it should work"
                title.text = spot.title
                detail.text = spot.detail
                if (dotsFor != "place") { dotsFor = "place"; dots.removeAllViews() }
                val hint = PoseLogic.place(here())
                // "your left" is the picture's right unless the camera's picture is already mirrored
                val mirroredNow = figure.mirrored
                now.setTextColor(if (hint == PoseLogic.Place.GOOD) green else Color.WHITE)
                now.text = when (hint) {
                    PoseLogic.Place.NOT_SEEN -> "Can't see your shoulders"
                    PoseLogic.Place.STEP_BACK -> "Step back a little"
                    PoseLogic.Place.STEP_CLOSER -> "Step closer"
                    PoseLogic.Place.TOWARDS_PICTURE_LEFT -> if (mirroredNow) "Move to your left" else "Move to your right"
                    PoseLogic.Place.TOWARDS_PICTURE_RIGHT -> if (mirroredNow) "Move to your right" else "Move to your left"
                    PoseLogic.Place.GOOD -> if (spot.id == "spot") "This is a good spot" else "Got you"
                }
                // an edge is wherever the person chooses to stand, so only "can't see you" matters there
                if (spot.id != "spot" && hint != PoseLogic.Place.NOT_SEEN) { now.setTextColor(green); now.text = "Got you" }
                how.text = if (spot.id == "spot") "Raise your hand to your head when you're ready, or press Next in Home Assistant"
                    else "Raise your hand to your head to mark it here, or press Mark in Home Assistant"
                return
            }
            val g = snap.g; val count = snap.count
            head.text = "Gesture setup · one sweep at a time"
            title.text = g?.title ?: if (snap.any) "That's every gesture" else "Gesture setup"
            detail.text = g?.detail ?: if (snap.any) "Press Finish in Home Assistant, or raise your hand to your head, to save it"
                else "Stand where you usually stand. Pick a gesture in Home Assistant, or raise your hand to your head to start"
            val key = (g?.id ?: "") + count
            if (key != dotsFor) {
                dotsFor = key
                dots.removeAllViews()
                if (g != null) for (i in 0 until GestureSetup.TARGET) dots.addView(circle(i < count), LinearLayout.LayoutParams(dot, dot).apply { setMargins(8, 0, 8, 0) })
            }
            when (snap.phase) {
                GestureSetup.Manual.Phase.PICK -> { now.text = ""; how.text = "" }
                GestureSetup.Manual.Phase.SETTLE -> {
                    now.setTextColor(Color.rgb(200, 200, 200)); now.text = "Stand still…"
                    how.text = "Arms down. Sweep ${count + 1} of ${GestureSetup.TARGET} comes next"
                }
                GestureSetup.Manual.Phase.GO -> {
                    now.setTextColor(green); now.text = "Go: one sweep"
                    how.text = "Then let your arm come back and stand still"
                }
                GestureSetup.Manual.Phase.CAUGHT -> {
                    now.setTextColor(Color.WHITE)
                    now.text = snap.caught?.let { "Caught: ${it.travel / 10} % of the view in ${String.format(java.util.Locale.US, "%.1f", it.ms / 1000.0)} s" } ?: "Caught"
                    how.text = "The arrow shows what the mirror saw. Raise your hand to your head to keep it, or press Keep or Redo in Home Assistant"
                }
            }
        }

        fun result(f: GestureSetup.ManualFit, measured: Boolean) {
            head.text = "Gesture setup"
            dots.removeAllViews()
            figure.visibility = View.GONE
            now.setTextColor(green)
            if (f.ok) {
                title.text = "All set"
                val names = mapOf("arm_left" to "left", "arm_right" to "right", "up" to "up", "down" to "down", "hand_left" to "hand left", "hand_right" to "hand right")
                val parts = GestureSetup.GESTURES.filter { (f.keptCount[it.id] ?: 0) > 0 }.joinToString(", ") { (names[it.id] ?: it.id) + " " + (f.used[it.id] ?: 0) }
                detail.text = "Learned from: $parts. Saved on this mirror." +
                    (if (measured) "\nSwipes now count only with someone standing about where you are."
                    else "\nCould not measure where you stand (too dim, or your shoulders were out of view), so that check is unchanged.")
                now.text = "Swipe now to try it"
                how.text = "Only movement numbers were kept, never a picture"
            } else {
                title.text = "Not quite"
                detail.text = (f.problem ?: "Not enough swipes were kept") + ". Nothing changed."
                now.text = ""
                how.text = "Start it again from Home Assistant when you're ready"
            }
        }
    }
}
