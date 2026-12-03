package com.nimrod.mirrorkiosk

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * The pose check for swipes (setting "swipe_pose", off until gesture setup has measured someone; GET /gesture/tune?pose=1): before a
 * swipe counts, is a person standing in front of the mirror, close enough and in the middle? The camera has no depth, so "close"
 * is how wide the shoulders are in the picture, compared with how wide they were when gesture setup measured the person standing
 * where they usually stand ("pose_shoulders_pm", thousandths of the picture's width; PoseLogic.standing). Someone walking through
 * the room is side-on (narrow shoulders), far away (small) or off to the side, and a swipe-like movement with no person behind it
 * is nobody at all.
 *
 * It is one look of the body-outline model (MoveNet Lightning, 17 body points, about 0.12 to 0.18 s on the tested mirror), run only
 * when a sweep has gone far enough to be a swipe, never all the time. It starts on its own thread while the detector waits for the
 * hand to stop ([begin]), so the answer is usually ready by then and the swipe is no slower. The frame goes into the model in
 * memory and is overwritten by the next; only shoulder numbers come out. No face is looked for, nothing is kept, sent or shown.
 *
 * In a dim room the model cannot be trusted (picture brightness under [DIM]), so the check steps aside and the motion rules decide
 * alone; the same when the model is not loaded yet.
 */
object PoseCheck {
    /** Below this picture brightness (0-255) the check steps aside. */
    const val DIM = 35

    private var interp: Interpreter? = null
    private val input = ByteBuffer.allocateDirect(PoseLogic.SIZE * PoseLogic.SIZE * 3).order(ByteOrder.nativeOrder())
    private val rgb = ByteArray(PoseLogic.SIZE * PoseLogic.SIZE * 3)
    private val out = Array(1) { Array(1) { Array(17) { FloatArray(3) } } }
    private val raw = FloatArray(51)
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "pose-check").apply { isDaemon = true } }
    @Volatile private var opening = false
    private var frame: ByteArray? = null

    private var pending: Future<PoseLogic.Shoulders?>? = null
    private var begunMs = 0L

    /** Armed by someone standing still (PoseLogic.Arming); every look that is judged against the swipe area feeds it. */
    val arming = PoseLogic.Arming()
    private var watchedMs = 0L
    private var movedMs = Long.MIN_VALUE / 2
    /** Memory ran short: the model is let go and not loaded again before this (Kiosk.mono). Swipes go on by the motion rules. */
    @Volatile private var restUntil = 0L

    /** The swipe area a person is judged against: the narrowest shoulders that count, and where their middle may be. */
    class Area(val need: Int, val lo: Int, val hi: Int)

    /** The area the person marked in gesture setup (its sides, its back edge), or else the middle band and 60 % of their shoulders. */
    fun area(ctx: Context, band: Int): Area {
        val p = Kiosk.prefs(ctx)
        val side = (100 - band.coerceIn(50, 100)) * 5
        return Area(p.getInt("pose_far_pm", 0).takeIf { it > 0 } ?: PoseLogic.minShoulders(trained(ctx)),
            p.getInt("pose_lo", -1).takeIf { it >= 0 } ?: side, p.getInt("pose_hi", -1).takeIf { it >= 0 } ?: (1000 - side))
    }

    /** Android says memory is low: let the model go for [ms] (it holds several MB); the motion rules carry on alone. */
    fun rest(ms: Long) {
        restUntil = Kiosk.mono() + ms
        if (interp != null) Kiosk.log("gesture", "pose check: memory is short, resting for ${ms / 1000} s")
        close()
        arming.reset()
    }

    /** What the checks made of the swipes since the app started. Numbers only. */
    val counts = linkedMapOf("passed" to 0, "no_person" to 0, "too_far" to 0, "off_centre" to 0, "not_armed" to 0, "torso_moved" to 0,
        "dim" to 0, "not_ready" to 0)
    /** The last verdict [allows] gave ("" = none yet): Gestures files it with the stroke it belongs to. */
    @Volatile var lastVerdict = ""; private set
    @Volatile var lastMs = -1; private set            // how long the last look took
    @Volatile var lastShoulders = -1; private set     // the shoulders' width in the last look (thousandths of the picture; -1 = not found)
    /** The body points of the last look (gesture setup draws a stick figure from them and watches for a hand on the head). */
    @Volatile var lastPose: PoseLogic.Pose? = null; private set
    @Volatile var lastPoseMs = 0L; private set

    fun enabled(ctx: Context) = Kiosk.prefs(ctx).getBoolean("swipe_pose", false)

    /** The shoulder width gesture setup measured (thousandths of the picture's width), 0 = never measured. */
    fun trained(ctx: Context) = Kiosk.prefs(ctx).getInt("pose_shoulders_pm", 0)

    /** Load the model on the worker thread, so the first swipe does not wait for it. Safe to call on every frame. */
    fun warm(ctx: Context) {
        if (interp != null || opening || Kiosk.mono() < restUntil) return
        opening = true
        val app = ctx.applicationContext
        worker.execute {
            try {
                val bytes = app.assets.open("probe/movenet_lightning_int8.tflite").use { it.readBytes() }
                val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
                // everyday: one core with XNNPACK (about 0.12 to 0.17 s a look; two cores measured no faster). Gesture setup: all four
                // cores without it (0.084 s a look measured on the tested mirror, Nov 26), so the stick figure gets about twice the looks
                val quick = allCores
                val made = Interpreter(model, Interpreter.Options().setNumThreads(if (quick) 4 else 1).setUseXNNPACK(!quick))
                synchronized(this) { if (quick == allCores) interp = made else made.close() }
                Kiosk.log("gesture", "pose check: model loaded" + if (quick) " on four cores (gesture setup)" else "")
            } catch (e: Throwable) {
                Kiosk.log("gesture", "pose check: the model did not load (" + e.javaClass.simpleName + "); swipes go on without it")
            } finally { opening = false }
        }
    }

    /** Let go of the model (the setting was switched off, or memory is short). */
    fun close() {
        synchronized(this) {
            pending = null
            try { interp?.close() } catch (e: Throwable) { }
            interp = null
        }
    }

    /** One look at a frame the worker owns: the shoulders, or null when the model is not loaded. Worker thread. */
    private fun look(nv21: ByteArray, w: Int, h: Int, rot: Int, crop: PoseLogic.Crop? = null): PoseLogic.Shoulders? {
        synchronized(this) {
            val i = interp ?: return null
            val t0 = System.nanoTime()
            PoseLogic.sample(nv21, w, h, rot, rgb, crop)
            input.rewind(); input.put(rgb); input.rewind()
            i.run(input, out)
            for (k in 0 until 17) for (c in 0 until 3) raw[k * 3 + c] = out[0][0][k][c]
            lastMs = ((System.nanoTime() - t0) / 1_000_000).toInt()
            val pose = PoseLogic.pose(raw, w, h, rot, crop)
            lastPose = pose; lastPoseMs = Kiosk.mono()
            val s = PoseLogic.shoulders(pose)
            lastShoulders = s?.widthPm ?: -1
            return s
        }
    }

    /** Copy [nv21] and look at it on the worker thread. Null when the model is not loaded or a look is still running. */
    /** Gesture setup looks only at a square round the person (PoseLogic.nextCrop): the model then sees them three or four times
     *  bigger than in the whole picture, which is what steadies the hands. Null = the whole picture. */
    private var followCrop: PoseLogic.Crop? = null

    private fun submit(nv21: ByteArray, w: Int, h: Int, rot: Int, area: Area? = null, zoom: Boolean = false): Future<PoseLogic.Shoulders?>? {
        synchronized(this) {
            if (interp == null) return null
            if (running?.isDone == false) return running
            if (frame?.size != nv21.size) frame = ByteArray(nv21.size)
            val copy = frame!!
            System.arraycopy(nv21, 0, copy, 0, nv21.size)
            val job = worker.submit<PoseLogic.Shoulders?> {
                val s = if (zoom) look(copy, w, h, rot, followCrop).also { followCrop = PoseLogic.nextCrop(lastPose, followCrop) } else look(copy, w, h, rot)
                // a look judged against the swipe area also says whether someone is standing still there
                if (area != null) synchronized(this) { arming.look(Kiosk.mono(), s, area.need, area.lo, area.hi) }
                s
            }
            running = job
            return job
        }
    }
    private var running: Future<PoseLogic.Shoulders?>? = null

    /**
     * Keep an eye on who is there, cheaply: a look a second while something has moved in the last few seconds, one every two
     * seconds while someone stands armed, none at all in an empty, still room. Call on every frame; [changed] is how many
     * squares moved in it. Each look feeds [arming].
     */
    fun watch(ctx: Context, nv21: ByteArray, w: Int, h: Int, rot: Int, band: Int, brightness: Int, changed: Int, now: Long) {
        if (changed >= 5) movedMs = now
        if (brightness in 0 until DIM) return
        val every = if (now - movedMs < 4000) 1000L else if (arming.armed(now)) 2000L else return
        if (now - watchedMs < every) return
        warm(ctx)
        if (submit(nv21, w, h, rot, area(ctx, band)) != null) watchedMs = now
    }

    /** A sweep has gone far enough and the detector now waits for it to end: start looking, so the answer is ready when it does. */
    fun begin(ctx: Context, nv21: ByteArray, w: Int, h: Int, rot: Int, now: Long) {
        warm(ctx)
        if (now - begunMs < 1500) return            // one look a sweep
        synchronized(this) { pending = submit(nv21, w, h, rot, area(ctx, Kiosk.prefs(ctx).getInt("swipe_band", 80))) ?: return; begunMs = now }
    }

    /**
     * The sweep ended and would count: does the pose check let it? Uses the look [begin] started (waiting up to 0.4 s for it), or
     * looks now. [band] is the gesture zone's width in per cent, [brightness] the picture's (0-255, -1 = unknown).
     */
    fun allows(ctx: Context, nv21: ByteArray, w: Int, h: Int, rot: Int, band: Int, brightness: Int, now: Long): Boolean {
        fun tally(why: String, ok: Boolean): Boolean { counts[why] = (counts[why] ?: 0) + 1; lastVerdict = why; return ok }
        val zone = area(ctx, band)
        if (brightness in 0 until DIM) return tally("dim", true)
        warm(ctx)
        val job = synchronized(this) { pending.takeIf { now - begunMs < 2500 } } ?: submit(nv21, w, h, rot, zone) ?: return tally("not_ready", true)
        synchronized(this) { pending = null }
        val seen = try { job.get(400, TimeUnit.MILLISECONDS) } catch (e: Exception) { return tally("not_ready", true) }
        return when (PoseLogic.standing(seen, zone.need, zone.lo, zone.hi)) {
            // someone is there, close and in the area: were they standing still there (armed), and is it their arm that moved?
            PoseLogic.Standing.OK -> synchronized(this) {
                if (!arming.armed(now)) tally("not_armed", false)
                else if (!arming.still(seen)) tally("torso_moved", false)
                else tally("passed", true)
            }
            PoseLogic.Standing.NO_PERSON -> tally("no_person", false)
            PoseLogic.Standing.TOO_FAR -> tally("too_far", false)
            PoseLogic.Standing.OFF_CENTRE -> tally("off_centre", false)
        }
    }

    /**
     * Gesture setup's "stand still" step: one look at the person, on the caller's thread (it waits up to 0.6 s). Their shoulders
     * and head line, or null when the shoulders were not found or the model is not ready.
     */
    fun measure(ctx: Context, nv21: ByteArray, w: Int, h: Int, rot: Int): PoseLogic.Shoulders? {
        warm(ctx)
        val job = submit(nv21, w, h, rot) ?: return null
        return try { job.get(600, TimeUnit.MILLISECONDS) } catch (e: Exception) { null }
    }

    /** Gesture setup: keep looking at the person, one look after another (about six a second), without holding the camera up.
     *  Call on every frame; read [lastPose]. */
    fun follow(ctx: Context, nv21: ByteArray, w: Int, h: Int, rot: Int) {
        warm(ctx)
        submit(nv21, w, h, rot, zoom = true)
    }

    /** Gesture setup has the screen to itself, so the model may take all four cores while it runs ([on]); afterwards it goes
     *  back to one, which leaves the panes their share. The model is loaded again either way. */
    @Volatile private var allCores = false
    fun useAllCores(ctx: Context, on: Boolean) {
        if (allCores == on) return
        allCores = on
        close()
        if (on || enabled(ctx)) warm(ctx)
    }

    /** A setup starts: look at the whole picture first. */
    fun followAfresh() { synchronized(this) { followCrop = null } }

    fun json(ctx: Context?): String =
        "{\"on\":${ctx?.let { enabled(it) } ?: false},\"shoulders_trained\":${ctx?.let { trained(it) } ?: 0}," +
            "\"shoulders_needed\":${PoseLogic.minShoulders(ctx?.let { trained(it) } ?: 0)},\"shoulders_last\":$lastShoulders,\"look_ms\":$lastMs," +
            "\"loaded\":${interp != null},\"armed\":${arming.armed(Kiosk.mono())}," + counts.entries.joinToString(",") { "\"${it.key}\":${it.value}" } + "}"
}
