package com.nimrod.mirrorkiosk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * The native video layer over the browser: a looping, silent video played with Android's own MediaPlayer (the browser engine
 * cannot start a video decoder on this device). The rules are in VideoLogic.kt.
 *
 * It draws into a TextureView, not a VideoView, because only a TextureView can hand back the picture it is showing. When a new
 * address arrives while a video is up, that picture goes up as a still, the old player is released, the new one opens on the
 * same surface, and the still comes down once the new video's first frame is on screen. Up to app 0.12.0 the old video was
 * stopped first, and the screen showed what was under it (black) for the 1-2 s the new one took to open.
 *
 * Only one MediaPlayer, so one hardware decoder, exists at a time. Everything here runs on the main thread.
 * [state] gets "starting" | "playing" | "stopped" | "error <what>/<extra>" (what /status shows as "video"); [note] writes the
 * diary (/log), never with a full address (signed links carry a token in their query).
 */
class VideoLayer(
    private val ctx: Context,
    private val root: FrameLayout,
    private val state: (String) -> Unit,
    private val note: (String) -> Unit,
) : TextureView.SurfaceTextureListener {

    private val main = Handler(Looper.getMainLooper())
    private val gate = VideoLogic.Gate()
    private var view: FitTextureView? = null
    private var surface: Surface? = null
    private var player: MediaPlayer? = null
    private var url: String? = null
    private var shown = "stopped"                 // the last state handed to [state]
    private var still: ImageView? = null          // the old video's last picture, up while the new one opens
    private var stillSinceMs = 0L

    // ---- the health check (VideoLogic.health): a video that opens with no picture size or far too few frames is opened again
    private var sizeKnown = false                 // the player has told us the picture's size
    private var framesAtPrepared = 0L             // framesShown when the current player opened
    private var reopens = 0                       // times the current start was opened again by the check

    // ---- the screen is dark (MainActivity.applyBrightness): the video waits on its frame, so nothing is decoded or drawn for nobody
    private var resting = false
    private var opened = false                    // the current player has opened, so it can be paused and started
    private var runningSince = 0L                 // when it last started to run (0 = waiting or none)
    private var wentOnAt = 0L                     // when it went on after a rest (0 = not since it opened)

    fun setResting(on: Boolean) {
        if (on == resting) return
        resting = on
        val p = player ?: return
        if (!opened) return                       // still opening: onPrepared looks at [resting]
        try { if (on) { p.pause(); runningSince = 0; stopReport() } else { wentOnAt = SystemClock.elapsedRealtime(); run(p) } }
        catch (e: IllegalStateException) { note("could not " + (if (on) "pause" else "go on") + ": player in a bad state") }
    }

    private fun run(p: MediaPlayer) {
        val g = gate.gen
        p.start()
        runningSince = SystemClock.elapsedRealtime()
        framesAtPrepared = framesShown
        startReport()
        main.postDelayed({ checkHealth(g) }, VideoLogic.HEALTH_CHECK_MS)
    }

    /** A video (or one opening) is on screen, covering what is under it, such as the listening sign. */
    val isUp: Boolean get() = view != null

    /** Frames that reached the screen since the layer was made (for measuring smoothness). */
    var framesShown = 0L
        private set

    // ---- smoothness report (diary, every 30 s while a video plays): frames per second on screen, stalls (a gap between frames
    // over 150 ms), how often and how long the main thread was held (the TextureView only gets a new frame on screen when the main
    // thread is free), and buffering (the player waiting for data from Home Assistant).
    private var lastFrameAt = 0L
    private var windowFrames = 0
    private var windowStart = 0L
    private var stalls = 0
    private var longestStall = 0L
    private var held = 0
    private var longestHeld = 0L
    private var buffering = 0
    private var tickExpected = 0L
    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            if (tickExpected > 0) { val late = now - tickExpected; if (late > 150) { held++; longestHeld = maxOf(longestHeld, late) } }
            tickExpected = now + 100
            main.postDelayed(this, 100)
        }
    }
    private val report = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val secs = (now - windowStart) / 1000.0
            if (secs > 0) note(String.format(java.util.Locale.ROOT, "smoothness: %.1f fps, %d stalls (longest %d ms), main thread held %dx (longest %d ms), buffering %dx",
                windowFrames / secs, stalls, longestStall, held, longestHeld, buffering))
            resetWindow(now)
            main.postDelayed(this, 30_000)
        }
    }
    private fun resetWindow(now: Long) { windowStart = now; windowFrames = 0; stalls = 0; longestStall = 0; held = 0; longestHeld = 0; buffering = 0 }
    private fun startReport() {
        stopReport(); resetWindow(SystemClock.uptimeMillis()); lastFrameAt = 0; tickExpected = 0
        main.post(tick); main.postDelayed(report, 30_000)
    }
    private fun stopReport() { main.removeCallbacks(tick); main.removeCallbacks(report) }

    /**
     * Degrees the layer turns the picture itself: a wide video (1920 x 1080, the shape this mirror's video chip decodes smoothly) on a
     * tall screen is turned 90 degrees to fill it, with no setting and no flag in the file. 0 = shown as stored.
     */
    private var turn = 0

    /** The frame on screen now, for the screen capture (null when no video is up). Main thread. */
    fun frame(): Pair<android.graphics.Bitmap, android.graphics.Rect>? {
        val v = view ?: return null
        if (!v.isAvailable) return null
        val b = try { v.getBitmap(v.width, v.height) } catch (e: Throwable) { null } ?: return null
        return b to android.graphics.Rect(v.left, v.top, v.right, v.bottom)
    }

    fun play(wanted: String) {
        when (VideoLogic.decide(view != null, url, shown, wanted)) {
            VideoLogic.Start.IGNORE -> return
            VideoLogic.Start.NEW_LAYER -> {
                url = wanted
                val v = FitTextureView(ctx)
                v.surfaceTextureListener = this
                root.addView(v, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
                view = v
                framesShown = 0
                set("starting")
                note("start " + AudioLogic.safeLabel(wanted))
                // the player opens once the layer has its surface (onSurfaceTextureAvailable)
            }
            VideoLogic.Start.SWAP -> {
                url = wanted
                reopens = 0                       // another video (or a failed one tried again): a new start
                val t0 = SystemClock.elapsedRealtime()
                val held = holdPicture()
                val t1 = SystemClock.elapsedRealtime()
                releasePlayer()
                val t2 = SystemClock.elapsedRealtime()
                set("starting")
                note("swap to " + AudioLogic.safeLabel(wanted) + ": " +
                    (if (held) "last frame held (grab " + (t1 - t0) + " ms)" else if (still != null) "still already up" else "nothing on screen to hold") +
                    ", old player released in " + (t2 - t1) + " ms")
                if (surface != null) open()
            }
        }
    }

    /** Takes the video away and shows what is under it. [finalState] is what /status says afterwards. */
    fun stop(finalState: String = "stopped") {
        stopReport()
        val v = view
        gate.newPlayer()                          // late callbacks from the old player change nothing
        releasePlayer()
        dropStill(null)
        view = null                               // before removeView, so onSurfaceTextureDestroyed knows it was us
        url = null
        reopens = 0                               // a new start of a video gets its own reopens
        if (v != null) {
            root.removeView(v)
            if (finalState == "stopped") note("stop")
        }
        surface?.release()
        surface = null
        set(finalState)
    }

    private fun set(s: String) {
        shown = s
        state(s)
    }

    private fun open() {
        val s = surface ?: return
        val target = url ?: return
        val g = gate.newPlayer()
        sizeKnown = false
        val mp = MediaPlayer()
        readRotation(target)
        player = mp
        try {
            mp.setSurface(s)
            mp.setDataSource(target)
            mp.setVolume(0f, 0f)
            mp.isLooping = true
            mp.setOnPreparedListener { p ->
                if (g != gate.gen) return@setOnPreparedListener
                p.isLooping = true
                p.setVolume(0f, 0f)
                gate.prepared(g)
                opened = true
                if (!resting) run(p)
                set("playing")
                sizeKnown = sizeKnown || (p.videoWidth > 0 && p.videoHeight > 0)   // the size may also have come in before this
                note("playing " + p.videoWidth + "x" + p.videoHeight + if (turn != 0) " turned $turn degrees to fill the tall screen" else if (rotation != 0) " turned $rotation degrees by its flag" else "")
                // a device that never reports its first frame must not keep the old picture up for long
                main.postDelayed({ if (gate.stillTimedOut(g)) dropStill("no first-frame report") }, VideoLogic.STILL_MAX_MS)
            }
            mp.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) { gate.renderingStarted(g); note("first frame on screen") }
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) { buffering++; note("buffering (waiting for data)") }
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) note("buffering over")
                false
            }
            // A video stored landscape with a 90 or 270 degree rotation flag (1920x1080 frames the decoder handles in hardware, shown
            // upright as 1080x1920): the player reports the stored size, so the box is fitted to the turned one.
            mp.setOnVideoSizeChangedListener { _, w, h ->
                if (g != gate.gen || w <= 0 || h <= 0) return@setOnVideoSizeChangedListener
                sizeKnown = true
                // a wide video on a tall screen (and no rotation flag of its own): turn it to fill the screen
                turn = if (rotation == 0 && w > h && root.height > root.width) 90 else 0
                view?.turn = turn
                if ((if (turn != 0) turn else rotation) % 180 == 90) view?.setVideoSize(h, w) else view?.setVideoSize(w, h)
            }
            mp.setOnErrorListener { _, what, extra ->
                if (g == gate.gen) {
                    val u = url
                    if (u != null && VideoLogic.reopenAfterRest(SystemClock.elapsedRealtime(), wentOnAt)) {
                        note("error $what/$extra after waiting in the dark: opening it again")
                        stop("starting"); play(u)
                    } else fail("$what/$extra")
                }
                true
            }
            mp.prepareAsync()
            // a video that never opens (a dead link, a server that never answers) must not hold the old picture forever
            main.postDelayed({
                if (gate.waiting(g)) fail(MediaPlayer.MEDIA_ERROR_TIMED_OUT.toString() + "/0")
            }, VideoLogic.PREPARE_TIMEOUT_MS)
        } catch (e: Exception) {
            fail("1/0 " + e.javaClass.simpleName)                  // 1 = MEDIA_ERROR_UNKNOWN
        }
    }

    /** The video's rotation flag (0, 90, 180, 270), read on a thread before the player has its size (MediaMetadataRetriever, API 10). */
    @Volatile private var rotation = 0
    private fun readRotation(target: String) {
        rotation = 0
        Thread({
            val r = android.media.MediaMetadataRetriever()
            try {
                r.setDataSource(target, HashMap())
                rotation = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            } catch (e: Exception) { } finally { try { r.release() } catch (e: Exception) { } }
        }, "video-rotation").start()
    }

    /**
     * [VideoLogic.HEALTH_CHECK_MS] after player [g] opened: if it still has no picture size or draws far too few frames (the green
     * box seen when coming back to a video pane quickly), take the layer down and open the same address afresh, which plays.
     */
    private fun checkHealth(g: Int) {
        if (g != gate.gen || view == null) return            // another player, a stop or a sleeping screen since then
        if (!VideoLogic.healthDue(SystemClock.elapsedRealtime(), runningSince)) return      // it waited meanwhile: a later check judges it
        val frames = framesShown - framesAtPrepared
        when (VideoLogic.health(sizeKnown, frames, reopens)) {
            VideoLogic.Health.OK -> reopens = 0
            VideoLogic.Health.REOPEN -> {
                val u = url ?: return
                val n = reopens + 1
                note("stuck (" + (if (!sizeKnown) "no picture size" else "$frames frames in ${VideoLogic.HEALTH_CHECK_MS / 1000} s") +
                    "): opening it again, try $n of ${VideoLogic.MAX_REOPENS}")
                stop("starting")                              // "starting", not "stopped": the page should not think it ended
                reopens = n                                   // stop() starts the count over; this reopen keeps it
                play(u)                                       // the same address on a fresh layer
            }
            VideoLogic.Health.GIVE_UP -> note("still stuck after ${VideoLogic.MAX_REOPENS} reopens: leaving it playing as it is")
        }
    }

    private fun fail(what: String) {
        note("error " + what)
        stop("error " + what)
    }

    private fun releasePlayer() {
        opened = false; runningSince = 0; wentOnAt = 0
        stopReport()
        val p = player ?: return
        player = null
        try { p.reset() } catch (e: Exception) { }
        try { p.release() } catch (e: Exception) { }
    }

    /** Puts the picture on screen up as a still above the video, if a frame of the current video is showing. True if it did. */
    private fun holdPicture(): Boolean {
        if (still != null) return false           // a swap is already under way: its still is still the right picture
        val v = view ?: return false
        if (!gate.onScreen || !v.isAvailable) return false
        val pic: Bitmap = try { v.bitmap } catch (e: Throwable) { null } ?: return false      // out of memory: this swap just isn't seamless
        val iv = ImageView(ctx)
        iv.scaleType = ImageView.ScaleType.FIT_XY
        iv.setImageBitmap(pic)
        root.addView(iv, FrameLayout.LayoutParams(v.width, v.height, Gravity.CENTER))      // added after the video, so above it
        still = iv
        stillSinceMs = SystemClock.elapsedRealtime()
        return true
    }

    private fun dropStill(why: String?) {
        val iv = still ?: return
        still = null
        root.removeView(iv)
        iv.setImageDrawable(null)                 // the picture is left to the garbage collector (recycling it mid-frame is unsafe)
        if (why != null) note("swapped: last frame held " + (SystemClock.elapsedRealtime() - stillSinceMs) + " ms (" + why + ")")
    }

    // ---------------------------------------------------------------- the layer's surface

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        if (view?.surfaceTexture !== st) return
        note("surface ready " + width + "x" + height)
        surface?.release()
        surface = Surface(st)
        if (player == null && url != null) {
            if (shown != "starting") set("starting")
            open()
        }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        // Our own stop() cleared `view` first. Otherwise the window went away (the screen slept): let go of the player and open
        // it again when the surface comes back, as VideoView did.
        if (view != null) {
            gate.newPlayer()
            releasePlayer()
            dropStill(null)
            surface?.release()
            surface = null
        }
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
        framesShown++
        windowFrames++
        val now = SystemClock.uptimeMillis()
        if (lastFrameAt > 0) { val gap = now - lastFrameAt; if (gap > 150) { stalls++; longestStall = maxOf(longestStall, gap) } }
        lastFrameAt = now
        // called while the frame is being drawn, so the still comes down in the next one, with the new video already under it
        if (gate.frameShown() && still != null) main.post { dropStill("first frame") }
    }

    /** A TextureView that keeps the video's shape (VideoView did the same), centred by its layout gravity. */
    private class FitTextureView(ctx: Context) : TextureView(ctx) {
        private var videoW = 0
        private var videoH = 0

        /** Degrees to turn the picture (the layer does it, for a video with no rotation flag). */
        var turn = 0
            set(v) { if (field != v) { field = v; applyTurn() } }

        fun setVideoSize(w: Int, h: Int) {
            if (w == videoW && h == videoH) return
            videoW = w; videoH = h
            requestLayout()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); applyTurn() }

        /** The stored (landscape) picture is first stretched to the box, so squeeze it to the box turned on its side, then turn it. */
        private fun applyTurn() {
            val w = width.toFloat(); val h = height.toFloat()
            if (turn == 0 || w == 0f || h == 0f) { setTransform(null); return }
            val m = android.graphics.Matrix()
            if (turn % 180 == 90) m.setScale(h / w, w / h, w / 2, h / 2)
            m.postRotate(turn.toFloat(), w / 2, h / 2)
            setTransform(m)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val box = VideoLogic.fit(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec), videoW, videoH)
            setMeasuredDimension(box[0], box[1])
        }
    }
}
