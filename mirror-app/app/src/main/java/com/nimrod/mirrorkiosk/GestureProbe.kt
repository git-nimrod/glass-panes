package com.nimrod.mirrorkiosk

import android.content.Context
import android.graphics.Color
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView
import android.widget.Toast
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Gesture research, TEST BUILDS ONLY (branch gesture-probe, never released). Measures what gesture control would have to work with,
 * and records numbers only: no picture is kept, sent or shown.
 *
 * - GET /probe              everything measured so far (camera facts, CPU, model speed, recording summary)
 * - GET /probe/cpu?s=30&label=idle    how busy the CPU is for s seconds (the whole mirror and this app)
 * - GET /probe/model?runs=20          how fast the MoveNet Lightning pose model runs here, on a made-up input (no camera)
 * - GET /probe/record?fps=15          a guided 70-second recording: the screen shows what to do (stand still, swipe, wave, raise a
 *                                     hand, walk past) and every look becomes the motion numbers of [MotionFeatures]
 * - GET /probe/rows?from=0            the recorded rows, 250 at a time
 *
 * One job at a time. Results are also written to the diary (kind "probe") in short lines.
 */
object GestureProbe {
    // ---- camera facts, filled in by Presence when it opens the camera ----
    @Volatile var cameraFacts = "{}"

    // ---- the job running now ----
    @Volatile var job = "idle"                 // idle | cpu | model | record: getting ready | record: <segment> | ...
    private val cpuResults = ArrayList<String>()
    @Volatile private var modelResult = "null"

    // ---- recording ----
    class Segment(val label: String, val prompt: String, val seconds: Int)
    val SCRIPT = listOf(
        Segment("ready", "Gesture test: stand where you usually stand", 6),
        Segment("still", "Stand still", 10),
        Segment("swipe_rl", "Swipe your arm from your right to your left, 3 times", 12),
        Segment("swipe_lr", "Now swipe from your left to your right, 3 times", 12),
        Segment("wave", "Wave at the mirror", 8),
        Segment("raise", "Raise one hand above your head and hold it", 8),
        Segment("walk_past", "Step away, then walk past the mirror once", 15),
    )
    private const val MAX_ROWS = 1500
    private val rows = ArrayList<IntArray>()
    @Volatile private var recording = false
    @Volatile private var segment = -1
    private var recStartMs = 0L
    private var lastRowMs = 0L
    private var prevGrid: IntArray? = null
    private var maxPerSec = 15
    @Volatile private var framesSeen = 0
    @Volatile private var recordSummary = "null"

    private val main = Handler(Looper.getMainLooper())

    fun busy(): Boolean = job != "idle" || HandPose.job != "idle"

    // ================= camera facts =================

    @Suppress("DEPRECATION")
    fun noteCamera(id: Int, count: Int, info: android.hardware.Camera.CameraInfo, p: android.hardware.Camera.Parameters, chosen: String, fps: String) {
        val sizes = p.supportedPreviewSizes.joinToString(",") { "\"${it.width}x${it.height}\"" }
        val ranges = (p.supportedPreviewFpsRange ?: emptyList()).joinToString(",") { "\"${it[0] / 1000.0}-${it[1] / 1000.0}\"" }
        val facing = if (info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT) "front" else "back"
        cameraFacts = "{\"id\":$id,\"cameras\":$count,\"facing\":\"$facing\",\"orientation\":${info.orientation}," +
            "\"preview\":\"$chosen\",\"fps\":\"$fps\",\"preview_sizes\":[$sizes],\"fps_ranges\":[$ranges]," +
            "\"preview_formats\":\"${p.supportedPreviewFormats?.joinToString("/") ?: ""}\"}"
    }

    // ================= CPU =================

    fun startCpu(ctx: Context, seconds: Int, label: String): String? {
        if (busy()) return "busy with $job"
        job = "cpu"
        thread(isDaemon = true, name = "probe-cpu") {
            try {
                val cores = Runtime.getRuntime().availableProcessors()
                var prev = readCpu(); var prevApp = readApp()
                val start = prev; val startApp = prevApp
                var maxBusy = 0.0
                repeat(seconds) {
                    Thread.sleep(1000)
                    val now = readCpu(); val app = readApp()
                    if (now != null && prev != null && now.second > prev.second) {
                        maxBusy = maxOf(maxBusy, 100.0 * (now.first - prev.first) / (now.second - prev.second))
                    }
                    prev = now; prevApp = app
                }
                val end = prev; val endApp = prevApp
                val r = if (start != null && end != null && end.second > start.second) {
                    val dTotal = (end.second - start.second).toDouble()
                    val busy = 100.0 * (end.first - start.first) / dTotal
                    val app = if (startApp != null && endApp != null) 100.0 * (endApp - startApp) / dTotal else -1.0
                    "{\"label\":\"$label\",\"seconds\":$seconds,\"cores\":$cores," +
                        "\"mirror_busy_pct\":${r1(busy)},\"mirror_busy_max_1s_pct\":${r1(maxBusy)}," +
                        "\"app_pct_of_all_cores\":${r1(app)},\"app_pct_of_one_core\":${r1(app * cores)}," +
                        "\"renderer\":\"${Kiosk.renderer(ctx)}\",\"presence\":\"${Presence.state}\",\"presence_slow\":${Presence.slow}," +
                        "\"loadavg\":\"${readText("/proc/loadavg").trim().split(' ').take(3).joinToString(" ")}\"," +
                        "\"cpu0_khz\":\"${readText("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq").trim()}\"}"
                } else "{\"label\":\"$label\",\"error\":\"/proc/stat could not be read\"}"
                synchronized(cpuResults) { cpuResults.add(r); while (cpuResults.size > 8) cpuResults.removeAt(0) }
                Kiosk.log("probe", "cpu $label: $r")
            } catch (e: Throwable) {
                Kiosk.log("probe", "cpu failed: " + e.javaClass.simpleName)
            } finally { job = "idle" }
        }
        return null
    }

    private fun readText(path: String): String = try { File(path).readText() } catch (e: Exception) { "" }
    private fun readCpu(): Pair<Long, Long>? = MotionFeatures.cpuTicks(readText("/proc/stat").lineSequence().firstOrNull() ?: "")
    private fun readApp(): Long? = MotionFeatures.processTicks(readText("/proc/self/stat"))

    // ================= model speed =================

    fun startModel(ctx: Context, runs: Int): String? {
        if (busy()) return "busy with $job"
        job = "model"
        thread(isDaemon = true, name = "probe-model") {
            val sb = StringBuilder("{")
            try {
                val bytes = ctx.assets.open("probe/movenet_lightning_int8.tflite").use { it.readBytes() }
                val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
                sb.append("\"model\":\"movenet singlepose lightning int8 v4\",\"model_bytes\":").append(bytes.size).append(",\"runs\":").append(runs)
                val configs = listOf(1 to false, 2 to false, 4 to false, 1 to true, 2 to true, 4 to true)
                sb.append(",\"configs\":[")
                configs.forEachIndexed { i, (threads, xnn) ->
                    if (i > 0) sb.append(',')
                    sb.append(timeModel(model, threads, xnn, runs))
                    Kiosk.log("probe", "model threads $threads xnnpack $xnn done")
                }
                sb.append("]}")
                modelResult = sb.toString()
            } catch (e: Throwable) {
                modelResult = "{\"error\":\"" + AudioLogic.jsonEscape(e.javaClass.simpleName + ": " + (e.message ?: "")) + "\"}"
            } finally {
                job = "idle"
                Kiosk.log("probe", "model: " + modelResult)
            }
        }
        return null
    }

    private fun timeModel(model: ByteBuffer, threads: Int, xnn: Boolean, runs: Int): String {
        var interp: Interpreter? = null
        return try {
            val heap0 = Debug.getNativeHeapAllocatedSize()
            val t0 = System.nanoTime()
            interp = Interpreter(model, Interpreter.Options().setNumThreads(threads).setUseXNNPACK(xnn))
            val loadMs = (System.nanoTime() - t0) / 1e6
            val inT = interp.getInputTensor(0); val outT = interp.getOutputTensor(0)
            val input = ByteBuffer.allocateDirect(inT.numBytes()).order(ByteOrder.nativeOrder())
            for (i in 0 until inT.numBytes()) input.put(i, ((i * 7) % 251).toByte())     // a made-up pattern, never a camera picture
            val output = ByteBuffer.allocateDirect(outT.numBytes()).order(ByteOrder.nativeOrder())
            repeat(2) { input.rewind(); output.rewind(); interp.run(input, output) }       // warm up
            val times = DoubleArray(runs)
            for (r in 0 until runs) {
                input.rewind(); output.rewind()
                val s = System.nanoTime(); interp.run(input, output); times[r] = (System.nanoTime() - s) / 1e6
            }
            val heapMb = (Debug.getNativeHeapAllocatedSize() - heap0) / 1048576.0
            times.sort()
            "{\"threads\":$threads,\"xnnpack\":$xnn,\"load_ms\":${r1(loadMs)},\"median_ms\":${r1(times[runs / 2])}," +
                "\"min_ms\":${r1(times[0])},\"max_ms\":${r1(times[runs - 1])},\"looks_per_s\":${r1(1000.0 / times[runs / 2])}," +
                "\"native_heap_mb\":${r1(heapMb)},\"input\":\"${inT.dataType()} ${inT.shape().joinToString("x")}\"," +
                "\"output\":\"${outT.dataType()} ${outT.shape().joinToString("x")}\"}"
        } catch (e: Throwable) {
            "{\"threads\":$threads,\"xnnpack\":$xnn,\"error\":\"" + AudioLogic.jsonEscape(e.javaClass.simpleName + ": " + (e.message ?: "")) + "\"}"
        } finally { try { interp?.close() } catch (e: Throwable) { } }
    }

    // ================= guided recording =================

    /** fps > 0: ask the camera for about that many frames a second while recording (put back afterwards). */
    fun startRecord(ctx: Context, fps: Int, perSec: Int): String? {
        if (busy()) return "busy with $job"
        if (Presence.state != "running") return "presence must be on and running (it is ${Presence.state})"
        job = "record: getting ready"
        val app = ctx.applicationContext
        val prefs = Kiosk.prefs(app)
        val oldFps = prefs.getInt("preview_fps", 0)
        val changeFps = fps > 0 && fps != oldFps
        if (changeFps) { prefs.edit().putInt("preview_fps", fps).apply(); Presence.restart(app) }
        maxPerSec = perSec
        synchronized(rows) { rows.clear() }
        recordSummary = "null"
        framesSeen = 0; prevGrid = null; segment = -1
        // give the camera time to reopen at the new rate, then run the script
        main.postDelayed({
            recStartMs = Kiosk.mono(); lastRowMs = 0L
            recording = true
            var at = 0L
            SCRIPT.forEachIndexed { i, seg ->
                main.postDelayed({ segment = i; job = "record: " + seg.label; show(app, seg.prompt, seg.seconds) }, at)
                at += seg.seconds * 1000L
            }
            main.postDelayed({
                recording = false; segment = -1
                val secs = (Kiosk.mono() - recStartMs) / 1000.0
                val n = synchronized(rows) { rows.size }
                recordSummary = "{\"rows\":$n,\"seconds\":${r1(secs)},\"frames_seen\":$framesSeen,\"frames_per_s\":${r1(framesSeen / secs)}," +
                    "\"looks_per_s\":${r1(n / secs)},\"camera_fps\":\"${Presence.fps}\",\"preview\":\"${Presence.previewSize}\"," +
                    "\"segments\":[" + SCRIPT.joinToString(",") { "{\"label\":\"${it.label}\",\"s\":${it.seconds}}" } + "]," +
                    "\"columns\":[\"t_ms\",\"segment\",\"changed\",\"cx\",\"cy\",\"min_x\",\"max_x\",\"min_y\",\"max_y\",\"shift\",\"upper\"]}"
                show(app, "Done, thank you", 3)
                if (changeFps) { prefs.edit().putInt("preview_fps", oldFps).apply(); Presence.restart(app) }
                Kiosk.log("probe", "record: $recordSummary")
                job = "idle"
            }, at)
        }, if (changeFps) 5000L else 1000L)
        return null
    }

    /** Called by Presence for every camera frame, before its own once-every-so-often check. Cheap when not recording. */
    fun onFrame(y: ByteArray, w: Int, h: Int, now: Long) {
        if (!recording) return
        framesSeen++
        if (lastRowMs != 0L && now - lastRowMs < 1000L / maxPerSec - 10) return
        lastRowMs = now
        val grid = MotionFeatures.grid(y, w, h)
        val prev = prevGrid
        prevGrid = grid
        if (prev == null) return
        val look = MotionFeatures.compare(prev, grid, 10)
        synchronized(rows) { if (rows.size < MAX_ROWS) rows.add(look.row((now - recStartMs).toInt(), segment)) }
    }

    /** A big, plain message on top of the pane, kept up for about [seconds] (a toast lasts 3.5 s, so it is shown again). */
    private fun show(ctx: Context, text: String, seconds: Int) {
        var left = seconds * 1000L
        while (left > 0) {
            val delay = seconds * 1000L - left
            main.postDelayed({
                try {
                    val v = TextView(ctx).apply {
                        this.text = text
                        setTextColor(Color.WHITE); setBackgroundColor(0xCC000000.toInt())
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f); setPadding(48, 32, 48, 32); gravity = Gravity.CENTER
                    }
                    @Suppress("DEPRECATION")
                    Toast(ctx).apply { view = v; duration = Toast.LENGTH_LONG; setGravity(Gravity.CENTER, 0, 0) }.show()
                } catch (e: Throwable) { }
            }, delay)
            left -= 3500L
        }
    }

    // ================= answers =================

    fun json(): String {
        val cpu = synchronized(cpuResults) { cpuResults.joinToString(",") }
        val n = synchronized(rows) { rows.size }
        return "{\"ok\":true,\"job\":\"$job\",\"camera\":$cameraFacts,\"cpu\":[$cpu],\"model\":$modelResult," +
            "\"record\":{\"recording\":$recording,\"rows\":$n,\"summary\":$recordSummary},\"pose\":" + HandPose.json() + "}"
    }

    fun rowsJson(from: Int): String {
        val page = synchronized(rows) { rows.drop(from.coerceAtLeast(0)).take(250).map { it.joinToString(",", "[", "]") } }
        val total = synchronized(rows) { rows.size }
        return "{\"ok\":true,\"from\":$from,\"total\":$total,\"rows\":[" + page.joinToString(",") + "]}"
    }

    private fun r1(v: Double): String = if (v.isNaN() || v.isInfinite()) "-1" else String.format(java.util.Locale.US, "%.1f", v)
}
