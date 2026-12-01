package com.nimrod.mirrorkiosk

import android.view.Choreographer

/**
 * How smoothly the app's own screen draws (panes with a lot of motion lagged in the Nov 29, 2026 stress test). For [WATCH_MS] after a pane
 * is shown it asks Android for every frame (Choreographer) and writes one line to the diary: frames a second, the share of slow
 * frames (a gap of 2 frames or more, so the main thread was busy laying out or drawing) and the worst stall. Then it stops, so it
 * costs nothing the rest of the time. A browser box (PaneIsland) draws in the browser engine's own process and is not counted here.
 */
object FrameWatch {
    const val WATCH_MS = 20_000L

    /** Frame gaps in, a summary out. Pure, for tests. */
    class Stats {
        var frames = 0; private set
        var slow = 0; private set
        var worstMs = 0L; private set
        private var firstNs = 0L
        private var lastNs = 0L

        fun add(frameNs: Long) {
            if (frames > 0) {
                val gapMs = (frameNs - lastNs) / 1_000_000L
                if (gapMs >= 33) slow++
                if (gapMs > worstMs) worstMs = gapMs
            } else firstNs = frameNs
            lastNs = frameNs
            frames++
        }

        val seconds: Double get() = if (frames > 1) (lastNs - firstNs) / 1e9 else 0.0
        val fps: Int get() = if (seconds > 0) Math.round((frames - 1) / seconds).toInt() else 0
        val slowPct: Int get() = if (frames > 1) Math.round(slow * 100.0 / (frames - 1)).toInt() else 0

        fun summary(): String = "$fps fps, $slowPct% slow frames, worst stall $worstMs ms"
    }

    private var label = ""
    private var stats = Stats()
    private var untilNs = 0L
    @Volatile var last: String = ""; private set

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            stats.add(frameTimeNanos)
            if (frameTimeNanos < untilNs) { Choreographer.getInstance().postFrameCallback(this); return }
            last = label + ": " + stats.summary()
            Kiosk.log("frames", last)
        }
    }

    /** Watch the next [WATCH_MS] of frames for [what] (a pane being shown). Main thread; a new call ends the one before. */
    fun watch(what: String) {
        val ch = Choreographer.getInstance()
        ch.removeFrameCallback(callback)
        label = what
        stats = Stats()
        untilNs = System.nanoTime() + WATCH_MS * 1_000_000L
        ch.postFrameCallback(callback)
    }
}
