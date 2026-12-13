package com.nimrod.mirrorkiosk

import android.content.Context
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One custom wake word, sent by Home Assistant (capability custom_wake_word): a microWakeWord .tflite model, such as one trained for
 * "Hey Mirror", with its phrase, cutoff and window from the model's JSON. It joins the bundled models (WakeLogic.MODELS) under the id
 * "custom", so Home Assistant's wake word select shows its phrase next to Okay Nabu and the others. Sending another one replaces it.
 *
 *   POST /wakeword/custom?phrase=Hey%20Mirror&cutoff=0.97&window=5&language=en&sha256=<hex>  body = the .tflite file
 *   GET  /wakeword/custom/forget   -> remove it (a mirror listening for it goes back to Okay Nabu)
 *   GET  /wakeword                 -> {"ok":true,"custom":null | {"phrase":..,"cutoff":..,"window":..,"language":..,"kb":..}}
 *
 * The model is kept in the app's own files (files/wakeword/custom.tflite) and its values in the app's settings. It is checked before
 * it is kept: it must open in TensorFlow Lite, look like a streaming microWakeWord model and run once (WakeWord.check).
 */
object CustomWake {
    private val busy = AtomicBoolean(false)

    private fun file(ctx: Context) = File(File(ctx.filesDir, "wakeword"), "custom.tflite")

    /** At app start: bring the custom model back, if one was kept and is still complete. */
    fun init(ctx: Context) {
        val p = Kiosk.prefs(ctx)
        WakeLogic.custom = if (!file(ctx).isFile) null
            else WakeLogic.customModel(p.getString("wake_custom_phrase", null), p.getFloat("wake_custom_cutoff", 0f), p.getInt("wake_custom_window", 0), p.getString("wake_custom_language", null))
    }

    /** The custom model's file, for WakeWord. */
    fun bytes(ctx: Context): ByteArray = file(ctx).readBytes()

    /** POST /wakeword/custom: read, check and keep the model. Null when it was kept, otherwise why not (in words for Home Assistant). */
    fun receive(ctx: Context, input: InputStream, length: Long, params: Map<String, String>): String? {
        val phrase = params["phrase"]?.trim()
        val cutoff = params["cutoff"]?.toFloatOrNull()
        val window = params["window"]?.toIntOrNull()
        val language = params["language"]?.takeIf { it.isNotEmpty() }
        val sha256 = params["sha256"]?.lowercase()
        WakeLogic.customProblem(phrase, cutoff, window, language, length)?.let { return it }
        if (sha256 == null || !Regex("[0-9a-f]{64}").matches(sha256)) return "sha256: the model's SHA-256, 64 hex digits"
        if (!busy.compareAndSet(false, true)) return "another wake word is being received"
        try {
            val bytes = ByteArray(length.toInt())
            var got = 0
            while (got < bytes.size) {
                val n = input.read(bytes, got, bytes.size - got)
                if (n < 0) return "the upload stopped after $got of $length bytes"
                got += n
            }
            val hex = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            if (hex != sha256) return "the model did not arrive intact (its SHA-256 does not match); send it again"
            WakeWord.check(bytes)?.let { return it }
            val f = file(ctx)
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "custom.tflite.part")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) { tmp.delete(); return "the model could not be saved on the mirror" }
            Kiosk.prefs(ctx).edit()
                .putString("wake_custom_phrase", phrase).putFloat("wake_custom_cutoff", cutoff!!).putInt("wake_custom_window", window!!)
                .putString("wake_custom_language", language ?: "en").apply()
            WakeLogic.custom = WakeLogic.customModel(phrase, cutoff, window, language)
            Kiosk.log("voice", "custom wake word saved (" + bytes.size / 1024 + " KB)")
            EspServer.wakeWordsChanged()
            return null
        } catch (e: Exception) {
            return "the model could not be saved (" + e.javaClass.simpleName + ")"
        } finally {
            busy.set(false)
        }
    }

    /** GET /wakeword/custom/forget. */
    fun forget(ctx: Context) {
        val had = WakeLogic.custom != null || file(ctx).exists()
        WakeLogic.custom = null
        file(ctx).delete()
        Kiosk.prefs(ctx).edit().remove("wake_custom_phrase").remove("wake_custom_cutoff").remove("wake_custom_window").remove("wake_custom_language").apply()
        if (had) { Kiosk.log("voice", "custom wake word removed"); EspServer.wakeWordsChanged() }
    }

    /** GET /wakeword (no file contents, only what describes it). */
    fun json(ctx: Context): String {
        val m = WakeLogic.custom ?: return "{\"ok\":true,\"custom\":null}"
        return "{\"ok\":true,\"custom\":{\"phrase\":\"" + AudioLogic.jsonEscape(m.phrase) + "\",\"cutoff\":" + m.cutoff + ",\"window\":" + m.window +
            ",\"language\":\"" + m.languages.first() + "\",\"kb\":" + file(ctx).length() / 1024 + "}}"
    }
}
