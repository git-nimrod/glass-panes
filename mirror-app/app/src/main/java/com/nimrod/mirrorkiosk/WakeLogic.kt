package com.nimrod.mirrorkiosk

/**
 * The wake-word rules that need no Android: which models the app carries, how audio features become the model's int8 input, and
 * when the model's answers count as "the wake word was said". Mirrors pymicro-wakeword 2.5.0 (`microwakeword.py`), which is what
 * Home Assistant's own microWakeWord add-on uses. Tested in WakeLogicTest; the model itself runs in WakeWord.kt (TensorFlow Lite).
 */
object WakeLogic {
    /**
     * A wake-word model: bundled (assets/wakeword/<id>.tflite, values from its JSON file next to it), or the one custom model that
     * Home Assistant sent (CustomWake: files/wakeword/custom.tflite, values from the request).
     */
    class Model(val id: String, val phrase: String, val languages: List<String>, val cutoff: Float, val window: Int, val custom: Boolean = false)

    val BUNDLED = listOf(
        Model("okay_nabu", "Okay Nabu", listOf("en", "nl", "fr", "de", "it", "es", "sv"), 0.85f, 5),
        Model("hey_jarvis", "Hey Jarvis", listOf("en"), 0.97f, 5),
        Model("hey_mycroft", "Hey Mycroft", listOf("en"), 0.95f, 5),
    )
    const val DEFAULT_MODEL = "okay_nabu"

    /** The custom model Home Assistant sent, if any (CustomWake keeps it). One at a time, always under the id "custom". */
    @Volatile var custom: Model? = null
    const val CUSTOM_ID = "custom"

    /** Every model the mirror can listen for now: the bundled ones, then the custom one. Home Assistant's wake word select lists these. */
    val MODELS: List<Model> get() = BUNDLED + listOfNotNull(custom)

    /** The biggest custom model accepted. microWakeWord models are 20 to 200 KB; this leaves room and still keeps the mirror safe. */
    const val CUSTOM_MAX_BYTES = 1024 * 1024

    /**
     * What is wrong with a custom model's request (POST /wakeword/custom), or null when it may be read: the phrase as people say it
     * (letters, digits, spaces, ' and -, up to 40 characters; Home Assistant shows it in the wake word select), the cutoff from its
     * JSON (probability_cutoff), the window (sliding_window_size), a language code, and the file's size.
     */
    fun customProblem(phrase: String?, cutoff: Float?, window: Int?, language: String?, length: Long): String? {
        val p = phrase?.trim() ?: ""
        if (p.isEmpty() || p.length > 40 || !p.all { it.isLetterOrDigit() || it == ' ' || it == '\'' || it == '-' }) return "phrase: 1 to 40 letters, digits, spaces, ' or -"
        if (cutoff == null || cutoff.isNaN() || cutoff < 0.5f || cutoff >= 1f) return "cutoff: from 0.5 to below 1 (the model's probability_cutoff)"
        if (window == null || window !in 1..20) return "window: 1 to 20 (the model's sliding_window_size)"
        if (language != null && !Regex("[a-z]{2,3}").matches(language)) return "language: a code like en"
        if (length <= 0) return "send the model file as the body, with its Content-Length"
        if (length > CUSTOM_MAX_BYTES) return "the model is too big (" + length / 1024 + " KB; at most " + CUSTOM_MAX_BYTES / 1024 + " KB)"
        return null
    }

    /** The custom model from what CustomWake saved; null if that is incomplete or no longer valid. */
    fun customModel(phrase: String?, cutoff: Float, window: Int, language: String?): Model? =
        if (customProblem(phrase, cutoff, window, language, 1) != null) null
        else Model(CUSTOM_ID, phrase!!.trim(), listOf(language ?: "en"), cutoff, window, custom = true)

    fun model(id: String?): Model = MODELS.firstOrNull { it.id == id } ?: MODELS.first { it.id == DEFAULT_MODEL }

    /** After a wake, ignore the model for this long, so one "Okay Nabu" never starts two turns. */
    const val COOLDOWN_MS = 2000L

    /** Feature value (0..65535 from MicroFrontend) -> the model's int8 input: round(value * 0.0390625 / scale + zeroPoint), clamped. */
    fun quantize(value: Int, scale: Float, zeroPoint: Int): Byte {
        val q = Math.rint(value * MicroFrontend.FEATURE_SCALE.toDouble() / scale.toDouble() + zeroPoint).toInt()
        return q.coerceIn(-128, 127).toByte()
    }

    /** The model's uint8 output -> a probability 0..1. */
    fun dequantize(raw: Int, scale: Float, zeroPoint: Int): Float = ((raw and 0xFF) - zeroPoint) * scale

    /**
     * Collects the model's answers: `add` takes one probability and says whether the wake word was just heard (the average of the
     * last `window` answers is above the cutoff, and the cooldown since the last wake is over). Not thread-safe: one listener thread.
     */
    class Detector(private val cutoff: Float, private val window: Int) {
        private val recent = ArrayDeque<Float>()
        private var lastWakeMs = Long.MIN_VALUE / 2
        var lastAverage = 0f; private set
        var peak = 0f; private set

        fun add(probability: Float, nowMs: Long): Boolean {
            recent.addLast(probability)
            while (recent.size > window) recent.removeFirst()
            if (recent.size < window) { lastAverage = 0f; return false }
            lastAverage = recent.sum() / window
            if (lastAverage > peak) peak = lastAverage
            if (lastAverage <= cutoff || nowMs - lastWakeMs < COOLDOWN_MS) return false
            lastWakeMs = nowMs
            recent.clear()
            return true
        }

        fun reset() { recent.clear(); lastAverage = 0f }
        fun resetPeak() { peak = 0f }
    }
}
