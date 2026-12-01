package com.nimrod.mirrorkiosk

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Runs [GestureSetup] on the mirror (GET /gesture/setup?start=1): the mirror's own screen shows each step, counts the sweeps it sees
 * and, at the end, saves what it fitted and says how it went. Home Assistant only starts it, stops it, or forgets what it learned,
 * and reads the "setup" block of /gesture. Numbers only: camera frames become MotionFeatures looks here and nothing else.
 *
 * While a setup runs, normal swipes are paused, so a sweep never changes the pane. When it is done, swipes are switched on with the
 * fitted numbers and the result stays up for [RESULT_MS] with "swipe now to try it".
 */
object GestureSetupScreen {
    private const val RESULT_MS = 12_000L
    private val lock = Any()
    @Volatile private var session: GestureSetup.Session? = null
    /** idle | running | done | failed | stopped */
    @Volatile var state = "idle"; private set
    private var prev: IntArray? = null
    private var app: Context? = null
    private var view: SetupView? = null

    fun running() = state == "running"

    /** Start a setup. Returns why not, or null. */
    fun start(ctx: Context): String? {
        if (running()) return "a gesture setup is already running"
        if (Presence.state != "running") return "presence must be on and running (it is ${Presence.state})"
        app = ctx.applicationContext
        synchronized(lock) { session = GestureSetup.Session(Kiosk.mono()); prev = null }
        state = "running"
        Kiosk.log("gesture", "setup started")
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
        Kiosk.prefs(ctx).edit().remove("gesture_samples").remove("gesture_setup_sessions").remove("gesture_setup_last")
            .remove("swipe_arm_travel").remove("swipe_arm_ms").remove("swipe_hand_travel").remove("swipe_hand_ms").commit()
        Gestures.reset(ctx)
        state = "idle"
        Kiosk.log("gesture", "setup forgotten: built-in swipe numbers again")
        return null
    }

    /** A camera frame from Presence (through Gestures.onFrame). True while a setup uses it, so normal swipes leave it alone. */
    fun onFrame(y: ByteArray, w: Int, h: Int, now: Long, thr: Int): Boolean {
        if (!running()) return false
        synchronized(lock) {
            val s = session ?: return false
            val grid = MotionFeatures.grid(y, w, h)
            val before = prev; prev = grid
            if (before != null) {
                val l = MotionFeatures.compare(before, grid, thr)
                s.look(now, GestureSetup.Axes.of(l.changed, l.cx, l.cy, l.minX, l.maxX, l.minY, l.maxY))
            }
        }
        return true
    }

    private fun loop() {
        if (!running()) return
        val done = synchronized(lock) { val s = session ?: return; s.tick(Kiosk.mono()); s.done }
        if (done) { finish(stopped = false); return }
        view?.update()
        Kiosk.main.postDelayed({ loop() }, 200)
    }

    private fun finish(stopped: Boolean) {
        val ctx = app ?: return
        val s = synchronized(lock) { session } ?: return
        if (stopped) {
            state = "stopped"
            Kiosk.log("gesture", "setup stopped, nothing saved")
            Kiosk.main.post { hide() }
            return
        }
        val p = Kiosk.prefs(ctx)
        val pool = GestureSetup.decode(p.getString("gesture_samples", ""))
        val f = synchronized(lock) { GestureSetup.fit(s, p.getInt("gesture_rot", 270), p.getBoolean("gesture_mirror", false), pool) }
        val sessions = p.getInt("gesture_setup_sessions", 0) + if (f.ok) 1 else 0
        val result = resultJson(f, s, sessions)
        val ed = p.edit().putString("gesture_setup_last", result)
        if (f.ok) {
            fun put(k: String, v: Int?) { if (v != null) ed.putInt(k, v) else ed.remove(k) }
            ed.putInt("gesture_rot", f.rot).putBoolean("gesture_mirror", f.mirrored).putString("gesture_samples", GestureSetup.encode(f.pool))
                .putInt("gesture_setup_sessions", sessions).putString("swipe_sensitivity", "normal").putBoolean("swipes", true)
            put("swipe_arm_travel", f.armTravel); put("swipe_arm_ms", f.armMs); put("swipe_hand_travel", f.handTravel); put("swipe_hand_ms", f.handMs)
            if (f.arms > 0) ed.putBoolean("swipe_arms", true)
            if (f.handTravel != null) ed.putBoolean("swipe_hands", true)
        }
        ed.commit()
        Gestures.reset(ctx)
        state = if (f.ok) "done" else "failed"
        Kiosk.log("gesture", "setup " + state + ": " + result)
        Kiosk.main.post {
            view?.result(f)
            Kiosk.main.postDelayed({ if (!running()) hide() }, RESULT_MS)
        }
    }

    private fun resultJson(f: GestureSetup.Fit, s: GestureSetup.Session, sessions: Int): String =
        "{\"ok\":${f.ok},\"problem\":" + (f.problem?.let { "\"" + AudioLogic.jsonEscape(it) + "\"" } ?: "null") +
            ",\"caught_arm\":${f.caughtArm},\"arms\":${f.arms},\"caught_hand\":${f.caughtHand},\"hands\":${f.hands}," +
            "\"rotation\":${f.rot},\"mirrored\":${f.mirrored},\"arm_travel\":${f.armTravel},\"arm_ms\":${f.armMs}," +
            "\"hand_travel\":${f.handTravel},\"hand_ms\":${f.handMs},\"still_max\":${s.stillMax}," +
            "\"skipped\":[" + s.skipped.joinToString(",") { "\"$it\"" } + "],\"samples\":${f.pool.size},\"sessions\":$sessions," +
            "\"at\":${System.currentTimeMillis() / 1000}}"

    /** The "setup" block of /gesture: what runs now and how the last setup went. Numbers only. */
    fun json(ctx: Context?): String {
        val p = ctx?.let { Kiosk.prefs(it) }
        val pool = GestureSetup.decode(p?.getString("gesture_samples", ""))
        val now = Kiosk.mono()
        val live = synchronized(lock) {
            val s = session
            if (!running() || s == null) "" else
                ",\"step\":\"${s.step.id}\",\"step_index\":${s.stepIndex + 1},\"steps\":${GestureSetup.STEPS.size}," +
                    "\"count\":${s.count},\"target\":${s.target},\"seconds_left\":${s.secondsLeft(now)}"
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

    /** Black, so the glass stays a mirror around the words; big type, read from a couple of metres away. */
    private class SetupView(private val ctx: Context) {
        val root = FrameLayout(ctx).apply { setBackgroundColor(Color.argb(235, 0, 0, 0)); isClickable = true }
        private val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(64, 0, 64, 0) }
        private fun text(sp: Float, color: Int) = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color); gravity = Gravity.CENTER
        }
        private val head = text(20f, Color.rgb(150, 150, 150))
        private val arrow = text(110f, Color.WHITE)
        private val title = text(44f, Color.WHITE)
        private val detail = text(24f, Color.rgb(170, 170, 170))
        private val dots = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        private val feedback = text(28f, Color.rgb(93, 202, 165))
        private val clock = text(20f, Color.rgb(150, 150, 150))
        private val dot = 30

        init {
            listOf(head, arrow, title, detail, dots, feedback, clock).forEach {
                col.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 24 })
            }
            root.addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }

        private fun circle(on: Boolean) = View(root.context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (on) setColor(Color.rgb(93, 202, 165)) else { setColor(Color.TRANSPARENT); setStroke(3, Color.rgb(136, 135, 128)) }
            }
        }

        fun update() {
            val now = Kiosk.mono()
            val s = synchronized(lock) { session } ?: return
            val st = s.step; val count = synchronized(lock) { s.count }
            head.text = "Gesture setup · step ${s.stepIndex + 1} of ${GestureSetup.STEPS.size}"
            arrow.text = when { st.kind == null -> ""; st.dir < 0 -> "◀"; else -> "▶" }
            arrow.visibility = if (st.kind == null) View.GONE else View.VISIBLE
            title.text = st.title
            detail.text = st.detail
            dots.removeAllViews()
            if (st.target > 0) for (i in 0 until st.target) dots.addView(circle(i < count), LinearLayout.LayoutParams(dot, dot).apply { setMargins(8, 0, 8, 0) })
            feedback.text = if (st.kind != null && now - s.gotItMs < 900) "Got it  $count of ${st.target}" else ""
            val left = s.secondsLeft(now)
            clock.text = when {
                st.kind == null -> "$left"
                st.optional -> "$left s left · stand still to skip"
                else -> "$left s left"
            }
            if (st.kind == null) clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 64f) else clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        }

        fun result(f: GestureSetup.Fit) {
            head.text = "Gesture setup"
            arrow.visibility = View.GONE
            dots.removeAllViews()
            clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            if (f.ok) {
                title.text = "All set"
                detail.text = "Caught ${f.caughtArm} of ${f.arms} arm swipes" +
                    (if (f.hands > 0) " and ${f.caughtHand} of ${f.hands} hand flicks" else "") + ". Saved on this mirror."
                feedback.text = "Swipe now to try it"
                clock.text = "Only movement numbers were kept, never a picture"
            } else {
                title.text = "Not quite"
                detail.text = (f.problem ?: "Not enough swipes were seen") + ". Nothing changed."
                feedback.text = ""
                clock.text = "Start it again from Home Assistant when you're ready"
            }
        }
    }
}
