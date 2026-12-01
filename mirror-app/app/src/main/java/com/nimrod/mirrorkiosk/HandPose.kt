package com.nimrod.mirrorkiosk

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Gesture research, TEST BUILDS ONLY: the camera check and the hand cursor, with MoveNet Lightning on the mirror.
 *
 * Camera frames go into the model in memory and are overwritten by the next one; only the 17 body points come out, and only
 * numbers (where the cursor is, how sure the model was) are kept for /probe. Nothing is stored, sent or shown of the picture.
 *
 * - GET /probe/orient       camera check (about 20 s, guided on screen): which way the camera is turned (it tries all four
 *                           and keeps the one where a standing person looks most upright) and whether its picture is mirrored
 *                           (from which side your raised right hand shows up). Saved as gesture_rot / gesture_mirror.
 * - GET /probe/cursor?s=90  the hand cursor for s seconds: a hand raised above the head, or an arm held straight out to the side,
 *                           pairs it, then a dot follows that hand. &orient=1 runs the camera check first. While it runs the
 *                           camera works at &w= px wide (default 640, 0 = leave it as it is) and the model zooms in on the person
 *                           (&crop=0 turns that off), and a small stick figure in the corner shows which body points the camera
 *                           finds (drawn from the numbers only; the picture itself is never shown).
 * - GET /probe/track?from=0 the cursor's numbers, look by look (columns in /probe's cursor summary).
 */
object HandPose {
    @Volatile var job = "idle"                   // idle | orient: <step> | cursor
    @Volatile private var orientResult = "null"
    @Volatile private var cursorSummary = "null"
    @Volatile private var looks = 0
    @Volatile private var busyMs = 0.0
    private val track = ArrayList<IntArray>()      // see TRACK_COLUMNS
    private const val MAX_TRACK = 3000
    private const val TRACK_COLUMNS = "[\"t_ms\",\"state\",\"sx\",\"sy\",\"wrist_score\",\"rot\",\"left_wrist_score\",\"right_wrist_score\"," +
        "\"left_wrist_up\",\"right_wrist_up\",\"shoulders_pct\",\"zoom_pct\",\"pair_kind\",\"picture_w\",\"dot\",\"swipe\"]"
    @Volatile private var pictureW = 0
    private const val THREADS = 1             // 2 measured no faster on the mirror (156 ms a look either way)

    private val main = Handler(Looper.getMainLooper())

    // ---- frames from Presence: copied only when the model is ready for the next one ----
    @Volatile private var want = false
    private val frameLock = Object()
    private var frame: ByteArray? = null
    private var fw = 0; private var fh = 0
    @Volatile private var fresh = false

    fun onFrame(data: ByteArray, w: Int, h: Int) {
        if (!want || fresh) return
        synchronized(frameLock) {
            if (frame?.size != data.size) frame = ByteArray(data.size)
            System.arraycopy(data, 0, frame!!, 0, data.size)
            fw = w; fh = h; fresh = true
            frameLock.notifyAll()
        }
    }

    private fun nextFrame(timeoutMs: Long): Boolean {
        synchronized(frameLock) {
            if (!fresh) frameLock.wait(timeoutMs)
            return fresh
        }
    }

    // ---- the model ----
    private var interp: Interpreter? = null
    private val input = ByteBuffer.allocateDirect(PoseLogic.SIZE * PoseLogic.SIZE * 3).order(ByteOrder.nativeOrder())
    private val rgb = ByteArray(PoseLogic.SIZE * PoseLogic.SIZE * 3)
    private val out = Array(1) { Array(1) { Array(17) { FloatArray(3) } } }
    private val raw = FloatArray(51)

    private fun open(ctx: Context) {
        if (interp != null) return
        val bytes = ctx.assets.open("probe/movenet_lightning_int8.tflite").use { it.readBytes() }
        val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
        // 1 thread + XNNPACK: 2 threads were tried for more looks a second and were no faster on the mirror
        interp = Interpreter(model, Interpreter.Options().setNumThreads(THREADS).setUseXNNPACK(true))
    }

    private fun close() { try { interp?.close() } catch (e: Throwable) { }; interp = null }

    /** One look: the newest frame through the model, turned by [rot], reading only [crop] of it (null = all). Null if no frame came in time. */
    private fun look(rot: Int, crop: PoseLogic.Crop? = null): PoseLogic.Pose? {
        if (!nextFrame(500)) return null
        val t0 = System.nanoTime()
        val w: Int; val h: Int
        synchronized(frameLock) {
            w = fw; h = fh
            PoseLogic.sample(frame!!, w, h, rot, rgb, crop)
            fresh = false
        }
        pictureW = w
        input.rewind(); input.put(rgb); input.rewind()
        interp!!.run(input, out)
        for (k in 0 until 17) for (c in 0 until 3) raw[k * 3 + c] = out[0][0][k][c]
        busyMs += (System.nanoTime() - t0) / 1e6; looks++
        return PoseLogic.pose(raw, w, h, rot, crop)
    }

    // ================= the session =================

    fun start(ctx: Context, orient: Boolean, cursorSeconds: Int, width: Int = 640, crop: Boolean = true): String? {
        if (job != "idle" || GestureProbe.busy()) return "busy (${if (job != "idle") job else GestureProbe.job})"
        if (Presence.state != "running") return "presence must be on and running (it is ${Presence.state})"
        val app = ctx.applicationContext
        job = if (orient) "orient: starting" else "cursor"
        looks = 0; busyMs = 0.0
        thread(isDaemon = true, name = "probe-pose") {
            var bigger = false
            try {
                open(app)
                want = true
                if (width > 0 && width != Kiosk.prefs(app).getInt("preview_w", 320)) {
                    // a bigger picture for the session: restart the camera at that width and wait for its first frame
                    bigger = true
                    main.post { Overlay.show(app); Overlay.hint("Starting the camera at ${width} px\u2026") }
                    Presence.useWidth(app, width)
                    val until = Kiosk.mono() + 10000
                    while (Kiosk.mono() < until && !(Presence.state == "running" && nextFrame(300))) Thread.sleep(200)
                }
                if (orient) runOrient(app)
                if (cursorSeconds > 0) runCursor(app, cursorSeconds, crop)
            } catch (e: Throwable) {
                Kiosk.log("probe", "pose failed: " + e.javaClass.simpleName + " " + (e.message ?: ""))
                if (orient && orientResult == "null") orientResult = "{\"error\":\"" + AudioLogic.jsonEscape(e.javaClass.simpleName) + "\"}"
            } finally {
                want = false; close(); job = "idle"
                if (bigger) Presence.useWidth(app, 0)          // the camera goes back to its own size
                main.post { Overlay.remove() }
            }
        }
        return null
    }

    // ---- camera check ----
    private fun runOrient(ctx: Context) {
        val rots = intArrayOf(0, 90, 180, 270)
        val sums = DoubleArray(4); val counts = IntArray(4)
        main.post { Overlay.show(ctx); Overlay.hint("Camera check: stand facing the mirror, arms down") }
        job = "orient: upright"
        var end = Kiosk.mono() + 7000; var i = 0
        val skipUntil = Kiosk.mono() + 1500
        while (Kiosk.mono() < end) {
            val r = i % 4
            val p = look(rots[r]) ?: continue
            if (Kiosk.mono() > skipUntil) { sums[r] += PoseLogic.uprightScore(p).toDouble(); counts[r]++ }
            i++
        }
        val means = DoubleArray(4) { if (counts[it] > 0) sums[it] / counts[it] else -9.0 }
        val best = means.indices.maxByOrNull { means[it] }!!
        val rot = rots[best]
        val second = means.filterIndexed { k, _ -> k != best }.maxOrNull() ?: -9.0

        // which side the raised right hand shows up on; then the left hand, to check
        fun sides(prompt: String, step: String): IntArray {
            main.post { Overlay.hint(prompt) }
            job = "orient: $step"
            val c = IntArray(3)                      // picture left, none, picture right
            val stop = Kiosk.mono() + 6500; val from = Kiosk.mono() + 1500
            while (Kiosk.mono() < stop) {
                val p = look(rot) ?: continue
                if (Kiosk.mono() > from) c[PoseLogic.raisedSide(p) + 1]++
            }
            return c
        }
        val right = sides("Raise your RIGHT hand above your head", "right_hand")
        val left = sides("Lower it, and raise your LEFT hand", "left_hand")
        // a normal (not mirrored) camera shows your right hand on the picture's left
        val rightSaysMirrored = right[2] > right[0]
        val leftSaysMirrored = left[0] > left[2]
        val seenRight = right[0] + right[2]; val seenLeft = left[0] + left[2]
        val mirrored = if (seenRight >= seenLeft) rightSaysMirrored else leftSaysMirrored
        val agree = seenRight > 0 && seenLeft > 0 && rightSaysMirrored == leftSaysMirrored
        Kiosk.prefs(ctx).edit().putInt("gesture_rot", rot).putBoolean("gesture_mirror", mirrored).apply()
        orientResult = "{\"rotation\":$rot,\"mirrored\":$mirrored,\"hands_agree\":$agree," +
            "\"upright_scores\":{\"0\":${r2(means[0])},\"90\":${r2(means[1])},\"180\":${r2(means[2])},\"270\":${r2(means[3])}}," +
            "\"margin\":${r2(means[best] - second)},\"looks_per_rotation\":[${counts.joinToString(",")}]," +
            "\"right_hand\":{\"picture_left\":${right[0]},\"not_seen\":${right[1]},\"picture_right\":${right[2]}}," +
            "\"left_hand\":{\"picture_left\":${left[0]},\"not_seen\":${left[1]},\"picture_right\":${left[2]}}}"
        Kiosk.log("probe", "orient: $orientResult")
        main.post { Overlay.hint("Camera check done") }
        Thread.sleep(1500)
    }

    // ---- the cursor ----
    private fun runCursor(ctx: Context, seconds: Int, zoom: Boolean = true) {
        val prefs = Kiosk.prefs(ctx)
        val rot = prefs.getInt("gesture_rot", 0)
        val tracker = PoseLogic.Tracker(prefs.getBoolean("gesture_mirror", false))
        synchronized(track) { track.clear() }
        job = "cursor"
        val askText = "Raise one hand above your head,\nor hold one arm straight out to the side"
        main.post { Overlay.show(ctx); Overlay.hint(askText); Overlay.dot(0.5, 0.5, 0f, 0.0) }
        val t0 = Kiosk.mono(); val stop = t0 + seconds * 1000L
        var pairedMs = 0L; var lastMs = t0
        var crop: PoseLogic.Crop? = null
        val smooth = FigureSmoother()
        val swipe = PoseLogic.Swipe(tracker.mirrored)
        var swipeNote = ""; var swipeNoteUntil = 0L
        while (Kiosk.mono() < stop) {
            val used = crop
            val p = look(rot, used)
            val sw = swipe.update(p, Kiosk.mono())
            if (sw != 0) {
                // a sweep to the person's left = the next pane (as on a phone), to their right = the one before
                val next = sw < 0
                tracker.hold(Kiosk.mono() + 800)
                switchPane(ctx, next)
                swipeNote = if (next) "Swiped: next pane \u25B6" else "\u25C0 Swiped: pane before"; swipeNoteUntil = Kiosk.mono() + 1500
            }
            if (zoom && p != null) crop = PoseLogic.nextCrop(p, crop)
            val now = Kiosk.mono()
            if (tracker.state == PoseLogic.Tracker.State.PAIRED) pairedMs += now - lastMs
            lastMs = now
            val changed = tracker.update(p, now)
            val st = tracker.state
            val wScore = if (p != null && tracker.wrist >= 0) p.score[tracker.wrist] else 0f
            val full = p?.let { PoseLogic.fullCrop(it.uw, it.uh) }
            val zoomPct = if (used == null || full == null) 100 else Math.round(used.side * 100 / full.side)
            val kindNow = if (p == null) 0 else PoseLogic.pairingWrist(p).second
            fun up(wr: Int) = PoseLogic.wristUp(p, wr)?.let { Math.round(it * 100) } ?: -999
            synchronized(track) {
                if (track.size < MAX_TRACK) track.add(intArrayOf((now - t0).toInt(), st.ordinal, (tracker.sx * 1000).toInt(),
                    (tracker.sy * 1000).toInt(), (wScore * 100).toInt(), rot,
                    Math.round((p?.score?.get(PoseLogic.L_WRIST) ?: 0f) * 100), Math.round((p?.score?.get(PoseLogic.R_WRIST) ?: 0f) * 100),
                    up(PoseLogic.L_WRIST), up(PoseLogic.R_WRIST), Math.round(PoseLogic.shoulderShare(p) * 100), zoomPct, kindNow, pictureW,
                    if (st == PoseLogic.Tracker.State.PAIRED) tracker.used else -1, sw))
            }
            val seenText = PoseLogic.seen(p) + "\n" + (if (PoseLogic.shoulderShare(p) > 0) "Your shoulders: ${Math.round(PoseLogic.shoulderShare(p) * 100)}% of the picture   " else "") +
                "Zoom: ${if (zoomPct >= 100) "whole picture" else "${zoomPct}%"}   Camera: ${pictureW} px"
            val figure = p?.let { smooth.next(it)?.let { (u, v) -> Figure(u, v, it.score.copyOf(), it.uw, it.uh, tracker.mirrored, used, tracker.wrist) } }
            val sx = tracker.sx; val sy = tracker.sy; val prog = tracker.progress
            val sure = now - tracker.lastSeen < 600                      // dimmed while it holds on without a sure reading
            val note = if (now < swipeNoteUntil) swipeNote else null
            main.post {
                Overlay.seen(seenText, figure)
                when (st) {
                    PoseLogic.Tracker.State.WAITING -> { Overlay.dot(sx, sy, 0f, 0.0); if (changed) Overlay.hint(if (tracker.losses > 0) "Lost your hand. " + askText.replace("\n", " ") else askText) }
                    PoseLogic.Tracker.State.PAIRING -> { Overlay.dot(sx, sy, 0.35f + 0.5f * prog.toFloat(), prog); if (changed) Overlay.hint("Hold it…") }
                    PoseLogic.Tracker.State.PAIRED -> { Overlay.dot(sx, sy, if (sure) 1f else 0.4f, 1.0); if (changed) { Overlay.hint("Paired! Move your hand"); Overlay.pulse() } }
                }
            }
            if (note != null) main.post { Overlay.hint(note) }
            else if (sw == 0 && swipeNoteUntil > 0 && now >= swipeNoteUntil) { swipeNoteUntil = 0; main.post { Overlay.hint(if (st == PoseLogic.Tracker.State.PAIRED) "Paired! Move your hand" else askText) } }
            if (changed) Kiosk.log("probe", "cursor ${st.name.lowercase()} wrist ${tracker.wrist}")
        }
        val secs = (Kiosk.mono() - t0) / 1000.0
        cursorSummary = "{\"seconds\":${r2(secs)},\"rotation\":$rot,\"mirrored\":${tracker.mirrored},\"pairs\":${tracker.pairs}," +
            "\"losses\":${tracker.losses},\"swipes\":${swipe.swipes},\"seconds_paired\":${r2(pairedMs / 1000.0)},\"looks\":$looks," +
            "\"looks_per_s\":${r2(looks / secs)},\"ms_per_look\":${r2(if (looks > 0) busyMs / looks else 0.0)}," +
            "\"picture_w\":$pictureW,\"zoom\":$zoom,\"threads\":$THREADS,\"columns\":$TRACK_COLUMNS}"
        Kiosk.log("probe", "cursor: $cursorSummary")
        main.post { Overlay.hint("Cursor test done, thank you") }
        Thread.sleep(2500)
    }

    /** Ask Home Assistant to show the display's next (or previous) pane: select.select_next / select_previous on its pane
     *  selector, with the mirror's own address and token. Off the main thread; the answer only goes to the log. */
    private fun switchPane(ctx: Context, next: Boolean) = Gestures.switchPane(ctx, next)

    fun json(): String {
        val n = synchronized(track) { track.size }
        return "{\"job\":\"$job\",\"orient\":$orientResult,\"cursor\":$cursorSummary,\"track_rows\":$n}"
    }

    fun trackJson(from: Int): String {
        val page = synchronized(track) { track.drop(from.coerceAtLeast(0)).take(300).map { it.joinToString(",", "[", "]") } }
        val total = synchronized(track) { track.size }
        return "{\"ok\":true,\"from\":$from,\"total\":$total,\"rows\":[" + page.joinToString(",") + "]}"
    }

    private fun r2(v: Double): String = if (v.isNaN() || v.isInfinite()) "-1" else String.format(java.util.Locale.US, "%.2f", v)

    // ================= what shows on the screen =================

    /** The stick figure's points eased half way to each new look (a point found again after being lost jumps straight there), so
     *  the figure stops flickering. Display only: pairing and the dot use the model's own readings. */
    private class FigureSmoother {
        private var u: FloatArray? = null; private var v: FloatArray? = null; private var ok = BooleanArray(17)
        fun next(p: PoseLogic.Pose): Pair<FloatArray, FloatArray>? {
            val pu = u; val pv = v
            val nu = p.u.copyOf(); val nv = p.v.copyOf()
            if (pu != null && pv != null) for (k in 0 until 17) {
                val sure = p.score[k] >= 0.3f
                if (sure && ok[k]) { nu[k] = pu[k] + (p.u[k] - pu[k]) * 0.5f; nv[k] = pv[k] + (p.v[k] - pv[k]) * 0.5f }
                else if (!sure && ok[k]) { nu[k] = pu[k]; nv[k] = pv[k] }
            }
            for (k in 0 until 17) ok[k] = p.score[k] >= 0.3f       // a point unsure for one look holds still, then shows as found
            u = nu; v = nv
            return nu to nv
        }
    }

    /** One look's body points for the stick figure (numbers only), with the square the model read and the paired wrist. */
    private class Figure(val u: FloatArray, val v: FloatArray, val score: FloatArray, val uw: Int, val uh: Int,
                         val mirrored: Boolean, val crop: PoseLogic.Crop?, val wrist: Int)

    /** The stick figure: the 17 points and the bones between them, drawn as a mirror shows you (your right hand on your right).
     *  Green = found, grey = not sure; the wrists are big rings (filled when found); the dashed box is where the model looked. */
    private class FigureView(ctx: Context) : View(ctx) {
        var fig: Figure? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bones = intArrayOf(5, 6, 5, 7, 7, 9, 6, 8, 8, 10, 5, 11, 6, 12, 11, 12, 11, 13, 13, 15, 12, 14, 14, 16, 0, 5, 0, 6)
        override fun onDraw(c: Canvas) {
            p.style = Paint.Style.FILL; p.color = Color.argb(150, 0, 0, 0)
            c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 18f, 18f, p)
            val f = fig ?: return
            val pad = 10f
            val k = minOf((width - 2 * pad) / f.uw, (height - 2 * pad) / f.uh)
            val ox = (width - f.uw * k) / 2; val oy = (height - f.uh * k) / 2
            fun x(u: Float) = ox + (if (f.mirrored) u else f.uw - u) * k
            fun y(v: Float) = oy + v * k
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f; p.color = Color.argb(90, 255, 255, 255)
            c.drawRect(ox, oy, ox + f.uw * k, oy + f.uh * k, p)                      // the camera's picture
            f.crop?.let { cr ->
                p.color = Color.argb(160, 120, 190, 255); p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(10f, 8f), 0f)
                val a = x(cr.left); val b = x(cr.left + cr.side)
                c.drawRect(minOf(a, b), y(cr.top), maxOf(a, b), y(cr.top + cr.side), p)
                p.pathEffect = null
            }
            p.strokeWidth = 5f; p.strokeCap = Paint.Cap.ROUND
            var i = 0
            while (i < bones.size) {
                val a = bones[i]; val b = bones[i + 1]; i += 2
                val ok = f.score[a] >= 0.3f && f.score[b] >= 0.3f
                p.color = if (ok) Color.argb(230, 90, 220, 120) else Color.argb(70, 200, 200, 200)
                c.drawLine(x(f.u[a]), y(f.v[a]), x(f.u[b]), y(f.v[b]), p)
            }
            for (j in 0 until 17) {
                val ok = f.score[j] >= 0.3f
                val wrist = j == PoseLogic.L_WRIST || j == PoseLogic.R_WRIST
                val r = if (wrist) 14f else 6f
                p.style = if (ok) Paint.Style.FILL else Paint.Style.STROKE; p.strokeWidth = 3f
                p.color = when {
                    wrist && j == f.wrist -> Color.WHITE
                    wrist -> if (ok) Color.argb(255, 90, 220, 120) else Color.argb(220, 240, 90, 80)
                    else -> if (ok) Color.argb(230, 90, 220, 120) else Color.argb(70, 200, 200, 200)
                }
                c.drawCircle(x(f.u[j]), y(f.v[j]), r, p)
            }
        }
    }

    /** A dot and a line of words over whatever pane shows (added to the app's own frame, so a screen capture sees it too). */
    private object Overlay {
        private var layer: FrameLayout? = null
        private var dot: View? = null
        private var ring: View? = null
        private var label: TextView? = null
        private var seenLine: TextView? = null
        private var figure: FigureView? = null
        private var anim: ValueAnimator? = null
        private var curX = 0.5; private var curY = 0.5

        fun show(ctx: Context) {
            if (layer != null) { layer?.bringToFront(); return }
            val root = Kiosk.activity?.overlayRoot() ?: return
            val dp = ctx.resources.displayMetrics.density
            val l = FrameLayout(ctx).apply { isClickable = false; isFocusable = false }
            val r = View(ctx).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT); setStroke((4 * dp).toInt(), Color.argb(200, 255, 255, 255)) }
                alpha = 0f
            }
            val d = View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    gradientType = GradientDrawable.RADIAL_GRADIENT; gradientRadius = 30 * dp
                    colors = intArrayOf(Color.WHITE, Color.argb(230, 255, 255, 255), Color.argb(0, 255, 255, 255))
                }
                alpha = 0f
            }
            val t = TextView(ctx).apply {
                setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f); gravity = Gravity.CENTER
                setBackgroundColor(Color.argb(170, 0, 0, 0)); setPadding((28 * dp).toInt(), (16 * dp).toInt(), (28 * dp).toInt(), (16 * dp).toInt())
            }
            l.addView(r, FrameLayout.LayoutParams((84 * dp).toInt(), (84 * dp).toInt()))
            l.addView(d, FrameLayout.LayoutParams((60 * dp).toInt(), (60 * dp).toInt()))
            l.addView(t, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (90 * dp).toInt() })
            // what the camera finds: a line of words and a stick figure, bottom of the screen
            val sl = TextView(ctx).apply {
                setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f); gravity = Gravity.CENTER
                setBackgroundColor(Color.argb(150, 0, 0, 0)); setPadding((20 * dp).toInt(), (10 * dp).toInt(), (20 * dp).toInt(), (10 * dp).toInt())
            }
            val fv = FigureView(ctx)
            val metrics = ctx.resources.displayMetrics
            val fw = (metrics.widthPixels * 0.34f).toInt(); val fh = (fw * 4 / 3f).toInt()
            l.addView(fv, FrameLayout.LayoutParams(fw, fh, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (130 * dp).toInt() })
            l.addView(sl, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (40 * dp).toInt() })
            sl.visibility = View.GONE; fv.visibility = View.GONE
            root.addView(l, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            layer = l; dot = d; ring = r; label = t; seenLine = sl; figure = fv
            curX = 0.5; curY = 0.5
        }

        fun hint(text: String) { label?.text = text; layer?.bringToFront() }

        /** The line of what the camera finds and the stick figure (null figure = nobody found: an empty box). */
        fun seen(text: String, fig: Figure?) {
            seenLine?.apply { this.text = text; visibility = View.VISIBLE }
            figure?.apply { this.fig = fig; visibility = View.VISIBLE; invalidate() }
        }

        /** Glide the dot to (sx, sy) over one look's time, so it moves smoothly between the model's answers. */
        fun dot(sx: Double, sy: Double, alpha: Float, progress: Double) {
            val l = layer ?: return; val d = dot ?: return; val r = ring ?: return
            if (l.width == 0) return
            val fromX = curX; val fromY = curY
            curX = sx; curY = sy
            anim?.cancel()
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 130; interpolator = LinearInterpolator()
                addUpdateListener {
                    val f = it.animatedValue as Float
                    val x = (fromX + (sx - fromX) * f) * l.width; val y = (fromY + (sy - fromY) * f) * l.height
                    d.translationX = (x - d.width / 2).toFloat(); d.translationY = (y - d.height / 2).toFloat()
                    r.translationX = (x - r.width / 2).toFloat(); r.translationY = (y - r.height / 2).toFloat()
                }
                start()
            }
            d.alpha = alpha
            r.alpha = if (progress in 0.01..0.99) 0.9f else 0f
            r.scaleX = (1.6 - 0.6 * progress).toFloat(); r.scaleY = r.scaleX
        }

        fun pulse() {
            val r = ring ?: return
            r.alpha = 0.9f; r.scaleX = 1f; r.scaleY = 1f
            r.animate().alpha(0f).scaleX(2.2f).scaleY(2.2f).setDuration(500).start()
        }

        fun remove() {
            anim?.cancel()
            layer?.let { (it.parent as? FrameLayout)?.removeView(it) }
            layer = null; dot = null; ring = null; label = null; seenLine = null; figure = null
        }
    }
}
