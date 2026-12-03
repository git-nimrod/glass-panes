package com.nimrod.mirrorkiosk

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.sin

/**
 * The on-screen sign that the microphone is in use (a rule: the mic is never open without a visible sign). Drawn by the app above the page, so
 * no pane can hide it, and it needs nothing from Home Assistant.
 *
 *   MIC_OPEN   a small soft orange dot in the top-right corner while the mic is open for the wake word (the audio stays on the mirror)
 *   LISTENING  a pill at the top centre, "Listening…", with moving sound bars, while what is said goes to Home Assistant
 *   THINKING   the same pill, "Thinking…", with three dots taking turns, after Home Assistant heard the end of speech
 *   OFF        nothing: the mic is closed
 *
 * The pill drops in from the top and lifts away again (Dec 2: it used to appear and vanish in one frame, with a blinking dot). The
 * bars are a drawing, not the microphone's level: nothing that was said moves them.
 * A native video plays on its own surface above everything, so while one plays the app also shows a short system note.
 */
class ListenSign(context: Context) : FrameLayout(context) {
    enum class State { OFF, MIC_OPEN, LISTENING, THINKING }

    private val dp = context.resources.displayMetrics.density
    private val cornerDot = View(context)
    private val pill = LinearLayout(context)
    private val bars = Bars(context)
    private val pillText = TextView(context)
    var state = State.OFF; private set

    init {
        isClickable = false
        isFocusable = false
        cornerDot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(150, 255, 140, 60)) }
        addView(cornerDot, LayoutParams((10 * dp).toInt(), (10 * dp).toInt(), Gravity.TOP or Gravity.END).apply {
            topMargin = (14 * dp).toInt(); rightMargin = (14 * dp).toInt()
        })
        pill.orientation = LinearLayout.HORIZONTAL
        pill.gravity = Gravity.CENTER_VERTICAL
        pill.background = GradientDrawable().apply {
            cornerRadius = 60 * dp; setColor(Color.argb(224, 16, 16, 20)); setStroke(Math.round(1.5f * dp), Color.argb(46, 255, 255, 255))
        }
        pill.setPadding((24 * dp).toInt(), (14 * dp).toInt(), (30 * dp).toInt(), (14 * dp).toInt())
        pill.addView(bars, LinearLayout.LayoutParams((46 * dp).toInt(), (30 * dp).toInt()).apply { rightMargin = (16 * dp).toInt() })
        pillText.setTextColor(Color.WHITE)
        pillText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        pillText.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        pillText.letterSpacing = 0.01f
        pill.addView(pillText)
        addView(pill, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = (36 * dp).toInt()
        })
        pill.visibility = View.GONE
        show(State.OFF)
    }

    /** Main thread only. */
    fun show(s: State) {
        val was = state
        state = s
        cornerDot.visibility = if (s == State.MIC_OPEN) View.VISIBLE else View.GONE
        val wanted = s == State.LISTENING || s == State.THINKING
        val shown = was == State.LISTENING || was == State.THINKING
        if (wanted) {
            val text = context.getString(if (s == State.THINKING) R.string.voice_thinking else R.string.voice_listening)
            bars.thinking = s == State.THINKING
            visibility = View.VISIBLE
            bringToFront()
            pill.animate().cancel()
            if (!shown || pill.visibility != View.VISIBLE) {          // drops in from the top
                pillText.text = text
                pill.visibility = View.VISIBLE
                pill.alpha = 0f; pill.translationY = -28 * dp; pill.scaleX = 0.94f; pill.scaleY = 0.94f
                pill.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(DecelerateInterpolator(1.8f)).start()
            } else {                                                   // already up: only the words change
                pill.alpha = 1f; pill.translationY = 0f; pill.scaleX = 1f; pill.scaleY = 1f
                if (pillText.text != text) {
                    pillText.animate().cancel()
                    pillText.animate().alpha(0f).setDuration(90).withEndAction {
                        pillText.text = text
                        pillText.animate().alpha(1f).setDuration(140).start()
                    }.start()
                }
            }
            bars.run(true)
        } else {
            pillText.animate().cancel(); pillText.alpha = 1f
            pill.animate().cancel()
            if (shown && pill.visibility == View.VISIBLE) {           // lifts away
                pill.animate().alpha(0f).translationY(-20 * dp).setDuration(180).withEndAction {
                    pill.visibility = View.GONE
                    bars.run(false)
                    if (state == State.OFF) visibility = View.GONE
                }.start()
                visibility = View.VISIBLE
            } else {
                pill.visibility = View.GONE
                bars.run(false)
                visibility = if (s == State.OFF) View.GONE else View.VISIBLE
            }
            if (s != State.OFF) bringToFront()
        }
    }

    /** Five rounded bars that rise and fall while listening; three dots that take turns while thinking. A drawing only. */
    private class Bars(context: Context) : View(context) {
        private val dp = context.resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box = RectF()
        private var t = 0f
        private var anim: ValueAnimator? = null
        var thinking = false
            set(v) { field = v; invalidate() }

        fun run(on: Boolean) {
            if (on == (anim != null)) return
            anim?.cancel(); anim = null
            if (on) anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 2400; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
                addUpdateListener { t = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun onDetachedFromWindow() { super.onDetachedFromWindow(); run(false) }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val turn = t * 2 * Math.PI
            if (thinking) {
                paint.color = Color.argb(235, 255, 255, 255)
                val r = 3.6f * dp; val gap = w / 4
                for (i in 0 until 3) {
                    // each dot lifts in its turn, three times a round
                    val lift = maxOf(0.0, sin(turn * 3 - i * 0.9)).toFloat()
                    paint.alpha = (110 + 145 * lift).toInt()
                    c.drawCircle(gap * (i + 1), h / 2 - lift * 5 * dp, r, paint)
                }
                return
            }
            paint.color = Color.rgb(255, 140, 60)
            val bar = 5 * dp; val gap = (w - 5 * bar) / 4
            for (i in 0 until 5) {
                // two waves of different speeds, a different phase each bar, so it never looks like a loop
                val a = abs(sin(turn * SPEED[i] + PHASE[i])).toFloat()
                val b = abs(sin(turn * 2 + PHASE[4 - i] * 1.7)).toFloat()
                val tall = h * (0.24f + 0.76f * (0.65f * a + 0.35f * b) * REACH[i])
                val x = i * (bar + gap)
                box.set(x, (h - tall) / 2, x + bar, (h + tall) / 2)
                c.drawRoundRect(box, bar / 2, bar / 2, paint)
            }
        }

        private companion object {
            val SPEED = intArrayOf(3, 4, 5, 4, 3)
            val PHASE = doubleArrayOf(0.0, 1.1, 2.3, 0.6, 1.8)
            val REACH = floatArrayOf(0.62f, 0.86f, 1f, 0.86f, 0.62f)
        }
    }
}
