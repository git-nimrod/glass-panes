package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Bitmap
import android.view.SurfaceView
import android.view.View
import com.nimrod.mirrorkiosk.Kiosk
import org.mozilla.geckoview.GeckoView
import kotlin.concurrent.thread

/**
 * Tells every browser box when the screen goes dark and when it is back. Android 6 doesn't: the page may show over the lock screen, so
 * with the screen off its window still counts as visible and a box hears nothing (seen on a Gen 1, Dec 22 2026, public issue #66).
 * Main thread only.
 */
object BoxScreen {
    private val boxes = LinkedHashSet<(Boolean) -> Unit>()
    var lit = true; private set

    /** [box] is told how it is now, then at every change. */
    fun add(box: (Boolean) -> Unit) { boxes.add(box); box(lit) }
    fun remove(box: (Boolean) -> Unit) { boxes.remove(box) }

    fun set(on: Boolean) {
        if (on == lit) return
        lit = on
        for (b in boxes.toList()) if (b in boxes) b(on)
    }
}

/**
 * Makes sure a browser box really has a picture on the glass (public issue #66: a custom widget stayed black after the screen came back
 * on, until someone tapped it). The browser engine only draws when its page changes or is touched, and a still page (a word clock) may do
 * neither once Android has given the box a new surface. So after a box comes on screen this asks the engine for the box's picture,
 * which also makes it draw one, and looks at it: a box of a single colour has nothing on it. Then, one step at a time: give the box a
 * new surface, load its page again, start it over in a new browser session. It stops at the first picture.
 *
 * The box also gives its surface back while the screen is off ([screen]) and gets a new one when the screen is on again, so the engine
 * always starts on a surface it knows about.
 *
 * All calls on the main thread. [reopen] null: this box can't be started over from here (Vitro's own pages).
 */
class BoxWatch(private val ctx: Context, private val view: GeckoView, private val label: String,
               private val reload: () -> Unit, private val reopen: (() -> Unit)?, private val drew: () -> Unit) {

    enum class Step { LOOK, SURFACE, RELOAD, REOPEN }

    companion object {
        /** A box that has shown its page before: it is loaded, so a picture is due at once. Seconds after the step before. */
        private val BACK = listOf(3 to Step.LOOK, 4 to Step.SURFACE, 15 to Step.RELOAD, 60 to Step.REOPEN, 60 to Step.LOOK)
        /** A new page: Home Assistant's frontend can take most of a minute on this board, so nothing is thrown away before that. */
        private val NEW = listOf(8 to Step.LOOK, 12 to Step.LOOK, 40 to Step.SURFACE, 15 to Step.RELOAD, 60 to Step.REOPEN, 60 to Step.LOOK)

        /**
         * What to do when no picture has come, in order, as seconds after the step before and the step. [shownBefore]: this page has had
         * a picture. [plain]: every step was tried once and the box stayed empty (a card that hides itself is not broken), so only the
         * harmless ones. Pure (tested).
         */
        fun plan(shownBefore: Boolean, plain: Boolean, canReopen: Boolean): List<Pair<Int, Step>> =
            (if (shownBefore) BACK else NEW).filter { (_, s) ->
                when (s) { Step.LOOK, Step.SURFACE -> true; Step.RELOAD -> !plain; Step.REOPEN -> !plain && canReopen } }

        /** True when all of [px] is the colour [like] (give or take [slack] a channel). Pure (tested). */
        fun flat(px: IntArray, like: Int, slack: Int = 8): Boolean {
            val r = like shr 16 and 255; val g = like shr 8 and 255; val b = like and 255
            return px.none { p -> Math.abs((p shr 16 and 255) - r) > slack || Math.abs((p shr 8 and 255) - g) > slack || Math.abs((p and 255) - b) > slack }
        }

        /** Every 4th line of the picture, whole, so thin letters are not missed. */
        private fun empty(b: Bitmap): Boolean {
            val line = IntArray(b.width)
            val first = b.getPixel(0, 0)
            for (y in 0 until b.height step 4) {
                b.getPixels(line, 0, b.width, 0, y, b.width, 1)
                if (!flat(line, first)) return false
            }
            return true
        }

        const val DARK_MS = 30_000L
    }

    private var steps: List<Pair<Int, Step>> = emptyList()
    private var at = 0
    private var run = 0                    // an answer for an older run is dropped
    private var sinceMs = 0L
    private var shownBefore = false
    private var plain = false
    private val next = Runnable { step() }

    /** The box came on screen (the screen lit up, or a page was opened on a lit screen). [newPage]: its page starts loading now. */
    fun start(newPage: Boolean) {
        stop()
        if (newPage) shownBefore = false
        steps = plan(shownBefore, plain, reopen != null)
        sinceMs = Kiosk.mono()
        queue()
    }

    /** The box left the screen or was closed. */
    fun stop() {
        Kiosk.main.removeCallbacks(next)
        run++
        at = 0
        show()
    }

    private var hid = false                // hidden by SURFACE, so it is ours to show again
    private var dark = false               // the screen is off: hidden until it is back
    /** The engine's drawing surface inside the box. Hiding the box around it is not enough: before Android 7 a SurfaceView only looks at
     *  its own visibility and keeps its surface (seen on a Gen 1, Dec 22 2026). */
    private val surface: View get() = (0 until view.childCount).map { view.getChildAt(it) }.firstOrNull { it is SurfaceView } ?: view
    private fun hide() { hid = true; surface.visibility = View.INVISIBLE }
    private fun show() { if (hid && !dark) { hid = false; surface.visibility = View.VISIBLE } }

    /** The screen went off or came back on ([BoxScreen]): hidden, Android takes the surface away; shown again, the engine gets a new one. */
    fun screen(on: Boolean) {
        if (on == !dark) return
        if (!on) stop()
        dark = !on
        if (on) show() else hide()
    }

    private fun queue() {
        if (at < steps.size) { Kiosk.main.postDelayed(next, steps[at].first * 1000L); return }
        if (!plain) Kiosk.log("native", "island for $label: still empty after every try, left as it is")
        plain = true
    }

    private fun step() {
        // the light is off (nobody there): the page may hide itself on purpose, and nobody would see it
        // (or the widget itself is hidden by its rules, and has no surface to draw on)
        if (Kiosk.shownBrightness(ctx) == 0 || (view.parent as? View)?.isShown != true) { Kiosk.main.postDelayed(next, DARK_MS); return }
        val mine = run
        var answered = false
        val answer = { good: Boolean ->
            if (mine == run && !answered) { answered = true; if (good) finish() else act(steps[at].second) }
        }
        Kiosk.main.postDelayed({ answer(false) }, 3_000)          // an engine that gives no answer has no picture either
        try {
            view.capturePixels().accept({ b ->
                if (b == null) answer(false) else thread(name = "box-look", isDaemon = true) {
                    val good = try { !empty(b) } catch (e: Exception) { false }
                    b.recycle()
                    Kiosk.main.post { answer(good) }
                }
            }, { answer(false) })
        } catch (e: OutOfMemoryError) { stop() } catch (e: Exception) { answer(false) }
    }

    private fun finish() {
        val tries = at
        stop()
        view.session?.compositorController?.firstPaintCallback?.run()     // drawn, so the cover over it (coverUntilFirstPaint) goes too
        if (tries > 0 || !shownBefore) Kiosk.log("native", "island for $label: on the glass " + (Kiosk.mono() - sinceMs) / 1000 + " s after it came on screen" + (if (tries > 0) ", at look " + (tries + 1) else ""))
        shownBefore = true
        plain = false
        drew()
    }

    private fun act(s: Step) {
        at++
        if (s != Step.LOOK) Kiosk.log("native", "island for $label: nothing drawn " + (Kiosk.mono() - sinceMs) / 1000 + " s after it came on screen, " +
            when (s) { Step.SURFACE -> "giving it a new surface"; Step.RELOAD -> "loading its page again"; else -> "starting it over" })
        when (s) {
            Step.LOOK -> { }
            Step.SURFACE -> {                                     // hidden, Android takes the surface away; shown again, the engine gets a new one
                hide()
                Kiosk.main.postDelayed({ show() }, 150)
            }
            Step.RELOAD -> try { reload() } catch (e: Exception) { }
            Step.REOPEN -> reopen?.invoke()
        }
        queue()
    }
}
