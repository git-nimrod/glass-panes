package com.nimrod.mirrorkiosk.camera

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer

/**
 * A live camera in a box: the picture (Android's ExoPlayer playing Home Assistant's HLS stream into a TextureView, so it scales and
 * clips with the native pane like any other view, and the phone chip's own decoder does the work), the rounded look's name and red
 * Live dot, and, when [Look.whenOff] is "card", the small card for a camera that is off or unreachable. Nothing is drawn until the
 * first frame, and nothing is kept: no still, no last frame. Sound is never played (the audio track is not even decoded). Main
 * thread only.
 *
 * Both renderers use it: the native pane puts one in the widget's box (PaneCamera), and in web mode CameraLayer puts one over the
 * page where the page asked (/camera/start). [onState] gets "starting", "live", "off", "offline", "web" (the camera offers only
 * WebRTC, so the page must play it), "error <why>" or "stopped".
 */
class CameraView(ctx: Context, private val look: Look, private val onState: (String) -> Unit) : FrameLayout(ctx) {

    /** radius and text sizes in this view's own pixels; whenOff "card" shows the card (the native pane), anything else leaves it to the page. */
    data class Look(val radius: Float, val fit: String, val label: String?, val whenOff: String, val textPx: Float)

    private val main = Handler(Looper.getMainLooper())
    private val texture = TextureView(ctx)
    private val nameTag: TextView?
    private val dot: TextView?
    private val card = LinearLayout(ctx)
    private val cardName = TextView(ctx)
    private val cardState = TextView(ctx)
    private var player: ExoPlayer? = null
    private var session: CameraSession? = null
    private var want: Triple<String, String, String>? = null      // HA address, login, camera
    private var fails = 0
    private var videoW = 0
    private var videoH = 0
    var state = "stopped"; private set
    val entity: String? get() = want?.third

    init {
        texture.alpha = 0f
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        clipChildren = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, look.radius) }
        }
        clipToOutline = true
        if (look.label != null) {
            nameTag = TextView(ctx).apply {
                text = look.label; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_PX, look.textPx)
                setShadowLayer(look.textPx / 8f, 0f, look.textPx / 24f, Color.BLACK); visibility = View.GONE
            }
            addView(nameTag, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.BOTTOM).apply {
                leftMargin = (look.textPx * 0.6f).toInt(); bottomMargin = (look.textPx * 0.4f).toInt()
            })
            dot = TextView(ctx).apply {
                val s = android.text.SpannableString("● Live")
                s.setSpan(android.text.style.ForegroundColorSpan(0xFFE24B4A.toInt()), 0, 1, 0)
                text = s; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_PX, look.textPx * 0.8f)
                setShadowLayer(look.textPx / 8f, 0f, look.textPx / 24f, Color.BLACK); visibility = View.GONE
            }
            addView(dot, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.TOP).apply {
                rightMargin = (look.textPx * 0.6f).toInt(); topMargin = (look.textPx * 0.5f).toInt()
            })
        } else { nameTag = null; dot = null }
        card.orientation = LinearLayout.VERTICAL
        card.gravity = Gravity.CENTER
        // an outline, not a filled box (camera.js): behind a mirror's glass any fill glows as a grey slab
        card.background = GradientDrawable().apply { setColor(0); setStroke(2, 0x2EFFFFFF); cornerRadius = look.radius }
        cardName.setTextColor(Color.WHITE); cardName.setTextSize(TypedValue.COMPLEX_UNIT_PX, look.textPx * 1.15f); cardName.typeface = Typeface.DEFAULT_BOLD
        cardState.setTextSize(TypedValue.COMPLEX_UNIT_PX, look.textPx * 0.9f)
        cardName.gravity = Gravity.CENTER; cardState.gravity = Gravity.CENTER
        card.addView(cardName); card.addView(cardState)
        card.visibility = View.GONE
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** Show [entity] live, signing in to [haBase] with [token]. The camera already playing (or trying) is left alone. */
    fun play(haBase: String, token: String, entity: String) {
        if (want == Triple(haBase, token, entity)) return
        want = Triple(haBase, token, entity)
        fails = 0
        main.removeCallbacks(retry)
        open()
    }

    /** Stop and let go of everything (the stream, the decoder). */
    fun stop() {
        want = null
        main.removeCallbacks(retry)
        close()
        showCard(null)
        set("stopped")
    }

    /** The name a card shows (the camera's friendly name, once known). */
    var cardTitle: String = look.label?.takeIf { it.isNotBlank() } ?: "Camera"; private set

    /** The camera's name, once Home Assistant says it (the rounded look's tag and the card). */
    fun setName(name: String) {
        cardTitle = name
        nameTag?.text = name
        if (card.visibility == View.VISIBLE) cardName.text = name
    }

    /** Stop and say why without trying (Home Assistant reports the camera unavailable, or nothing is chosen). */
    fun showProblem(problem: String) {
        want = null
        main.removeCallbacks(retry)
        close()
        showCard(problem)
        set(problem)
    }

    private val retry = Runnable { if (want != null) open() }
    private val noPicture = Runnable { failed("offline", "no picture after " + CameraLogic.FIRST_FRAME_MS / 1000 + " s") }

    private fun open() {
        close()
        val w = want ?: return
        set("starting")
        var mine: CameraSession? = null
        mine = CameraSession(w.first, w.second, w.third) { s -> main.post { if (session === mine) onSession(s) } }
        session = mine
        mine.start()
    }

    private fun onSession(s: String) {
        session = null
        if (s.startsWith("url ")) { playUrl(s.removePrefix("url ")); return }
        val rest = s.removePrefix("failed ")
        failed(rest.substringBefore(' '), rest.substringAfter(' ', ""))
    }

    private fun playUrl(url: String) {
        val p = ExoPlayer.Builder(context).build()
        player = p
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
        p.volume = 0f
        p.setVideoTextureView(texture)
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (player !== p) return
                main.removeCallbacks(noPicture)
                fails = 0
                texture.alpha = 1f
                nameTag?.visibility = View.VISIBLE; dot?.visibility = View.VISIBLE
                showCard(null)
                set("live")
            }
            override fun onVideoSizeChanged(size: VideoSize) {
                if (player !== p) return
                videoW = Math.round(size.width * size.pixelWidthHeightRatio); videoH = size.height
                fit()
            }
            override fun onPlayerError(error: PlaybackException) { if (player === p) failed("offline", "the stream stopped: " + error.errorCodeName) }
            override fun onPlaybackStateChanged(st: Int) { if (player === p && st == Player.STATE_ENDED) failed("offline", "the stream ended") }
        })
        p.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
        p.playWhenReady = true
        p.prepare()
        main.postDelayed(noPicture, CameraLogic.FIRST_FRAME_MS)
    }

    private fun failed(problem: String, why: String) {
        close()
        showCard(problem)
        set(if (problem == "off" || problem == "offline" || problem == "web") problem else "error $why")
        // "web": nothing to try again here, the page (or the web player) plays this camera
        if (want != null && problem != "web") main.postDelayed(retry, CameraLogic.retryMs(problem, fails++))
    }

    private fun close() {
        main.removeCallbacks(noPicture)
        session?.stop(); session = null
        player?.let { p -> try { p.release() } catch (e: Throwable) { } }
        player = null
        texture.alpha = 0f
        nameTag?.visibility = View.GONE; dot?.visibility = View.GONE
    }

    private fun set(s: String) { if (s != state) { state = s; onState(s) } }

    private fun showCard(problem: String?) {
        if (problem == null || problem == "web" || look.whenOff != "card") { card.visibility = View.GONE; return }
        cardName.text = cardTitle
        cardState.text = when (problem) { "off" -> "Camera off"; "offline" -> "Offline"; "none" -> "Choose a camera"; else -> "Not available" }
        cardState.setTextColor(if (problem == "off" || problem == "none") 0xFF9AA3B2.toInt() else 0xFFF09595.toInt())
        card.visibility = View.VISIBLE
    }

    /** cover: the picture fills the box (cut to its shape, centred); contain: the whole picture, centred, at its own shape. */
    private fun fit() {
        if (width <= 0 || height <= 0) return
        val (w, h) = if (look.fit == "contain") CameraLogic.containSize(width, height, videoW, videoH) else CameraLogic.coverSize(width, height, videoW, videoH)
        val lp = texture.layoutParams as LayoutParams
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; lp.gravity = Gravity.CENTER; texture.layoutParams = lp }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); post { fit() } }

    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
}
