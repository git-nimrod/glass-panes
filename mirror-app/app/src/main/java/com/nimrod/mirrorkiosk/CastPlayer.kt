package com.nimrod.mirrorkiosk

import android.graphics.Bitmap
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlin.concurrent.thread

/**
 * What is cast to the mirror, full screen over the pane: a video or a song (Media3's ExoPlayer, the same player the camera widget
 * uses: progressive files, HLS, DASH and RTSP), or a picture. Fed by FCast senders (CastServer) and by Home Assistant's Screen media player
 * (GET /cast/play). It goes away by itself when the video ends or is stopped, and the pane shows again. Only one thing at a time:
 * a new one replaces the old. Everything here runs on the main thread; [json] may be read from any.
 */
object CastPlayer {
    @Volatile var state = "idle"              // idle | buffering | playing | paused | error
    @Volatile var kind = ""                   // video | audio | image
    @Volatile var title: String? = null
    @Volatile var source = ""                 // fcast | home_assistant
    @Volatile var error: String? = null
    @Volatile var volume = 1.0                // 0..1
    @Volatile var speed = 1.0
    @Volatile private var positionMs = 0L
    @Volatile private var durationMs = 0L
    private var player: ExoPlayer? = null
    private var layer: FrameLayout? = null
    private var generation = 0

    /** Called (main thread) whenever the state, position or volume changes: CastServer tells the senders. */
    var onChange: () -> Unit = {}

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            positionMs = p.currentPosition.coerceAtLeast(0); durationMs = p.duration.takeIf { it > 0 } ?: 0
            onChange()
            Kiosk.main.postDelayed(this, 1000)
        }
    }

    fun positionS(): Double = positionMs / 1000.0
    fun durationS(): Double = durationMs / 1000.0

    fun json(): String =
        "{\"state\":\"$state\",\"kind\":\"$kind\",\"title\":" + (title?.let { CastLogic.q(it) } ?: "null") +
            ",\"source\":\"$source\",\"position_s\":" + (positionMs / 1000) + ",\"duration_s\":" + (durationMs / 1000) +
            ",\"volume\":" + Math.round(volume * 100) + ",\"error\":" + (error?.let { CastLogic.q(it) } ?: "null") +
            ",\"fcast\":" + CastServer.enabled() + ",\"senders\":" + CastServer.senders() + "}"

    /** Show [play] full screen (from [from]: "fcast" or "home_assistant"). Main thread. */
    fun play(play: CastLogic.Play, from: String) {
        val activity = Kiosk.activity ?: return fail("the mirror's screen isn't ready")
        stopNow(tell = false)
        val gen = ++generation
        kind = play.kind; title = play.title; source = from; error = null; positionMs = 0; durationMs = 0
        play.volume?.let { volume = it }; play.speed?.let { speed = it }
        try { activity.stopVideo() } catch (e: Exception) { }                       // one video decoder at a time on this board
        val root = activity.overlayRoot()
        val frame = FrameLayout(activity).apply { setBackgroundColor(Color.BLACK); isClickable = false }
        layer = frame
        root.addView(frame, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        Kiosk.log("cast", "playing a " + play.kind + " from " + from)            // never the address
        if (play.kind == "image") {
            if (!play.url.lowercase().startsWith("http")) return fail("a picture needs an http or https address")
            state = "buffering"; onChange()
            val image = ImageView(activity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            frame.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            val w = root.width.coerceAtLeast(1080); val h = root.height.coerceAtLeast(1920)
            thread(name = "cast-image", isDaemon = true) {
                val bmp: Bitmap? = com.nimrod.mirrorkiosk.pane.PaneMedia.loadBitmap(play.url, w, h)
                Kiosk.main.post {
                    if (gen != generation) { bmp?.recycle(); return@post }
                    if (bmp == null) fail("the picture would not load") else { image.setImageBitmap(bmp); state = "playing"; onChange() }
                }
            }
            return
        }
        if (play.kind == "audio") frame.addView(TextView(activity).apply {
            text = play.title ?: "Playing"
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_PX, 64f); gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val texture = TextureView(activity)
        if (play.kind == "video") frame.addView(texture, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        val p = ExoPlayer.Builder(activity).build()
        player = p
        if (play.kind == "video") p.setVideoTextureView(texture)
        p.volume = volume.toFloat()
        p.playbackParameters = PlaybackParameters(speed.toFloat())
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) {
                if (gen != generation) return
                when (s) {
                    Player.STATE_BUFFERING -> state = "buffering"
                    Player.STATE_READY -> state = if (p.playWhenReady) "playing" else "paused"
                    Player.STATE_ENDED -> { Kiosk.log("cast", "ended"); stopNow(tell = true); return }
                    Player.STATE_IDLE -> {}
                }
                onChange()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (gen != generation || p.playbackState != Player.STATE_READY) return
                state = if (isPlaying) "playing" else "paused"; onChange()
            }
            override fun onPlayerError(e: PlaybackException) {
                if (gen == generation) fail(CastLogic.failReason(e.errorCodeName, play.url))
            }
        })
        // the format comes from the address (.mpd, .m3u8, rtsp://) unless the sender named it (DASH or HLS with another ending, or inline DASH)
        p.setMediaItem(MediaItem.Builder().setUri(play.url).apply { play.mime?.let { setMimeType(it) } }.build())
        if (play.startS > 0) p.seekTo((play.startS * 1000).toLong())
        p.playWhenReady = true
        p.prepare()
        state = "buffering"; onChange()
        Kiosk.main.removeCallbacks(tick); Kiosk.main.postDelayed(tick, 1000)
    }

    fun pause() { player?.playWhenReady = false; if (kind == "image" && state == "playing") { state = "paused"; onChange() } }
    fun resume() { player?.playWhenReady = true; if (kind == "image" && state == "paused") { state = "playing"; onChange() } }
    fun seek(s: Double) { player?.seekTo((s * 1000).toLong()); positionMs = (s * 1000).toLong(); onChange() }
    fun changeVolume(v: Double) { volume = v.coerceIn(0.0, 1.0); player?.volume = volume.toFloat(); onChange() }
    fun changeSpeed(s: Double) { speed = s; player?.playbackParameters = PlaybackParameters(s.toFloat()); onChange() }
    fun stop() = stopNow(tell = true)

    private fun stopNow(tell: Boolean) {
        generation++
        Kiosk.main.removeCallbacks(tick)
        player?.let { try { it.release() } catch (e: Exception) { } }
        player = null
        layer?.let { l -> (l.parent as? FrameLayout)?.removeView(l) }
        layer = null
        if (state != "error") state = "idle"
        positionMs = 0; durationMs = 0
        if (tell) onChange()
    }

    private fun fail(why: String) {
        Kiosk.log("cast", "failed: $why")
        stopNow(tell = false)
        state = "error"; error = why
        onChange()
        CastServer.error(why)
    }
}
