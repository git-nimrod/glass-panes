package com.nimrod.mirrorkiosk

import android.content.Context
import android.media.AudioManager
import android.os.Build

/**
 * The bass on a Gen 1 (2AO) mirror's speakers.
 *
 * Android 6 plays through its "speaker" output, whose tuning was made for a phone: a filter in the sound chip cuts nearly everything
 * under 300 Hz. Its "wired headphones" output uses the same two channels and the same amplifier without that filter. So this tells
 * Android that headphones are plugged in, and Android moves all sound over by itself (music, video, voice answers, sounds).
 *
 * It is a state inside Android's sound service, gone after a restart of the mirror, so [keep] sets it at every start and checks it now
 * and then. If Android refuses, nothing changes and the sound stays on the speaker output, as before.
 *
 * The calls are Android's own hidden ones (android.media.AudioSystem), reached by name. On Android 6 they need only the ordinary
 * MODIFY_AUDIO_SETTINGS permission.
 */
object SpeakerBass {
    private const val OUT_SPEAKER = 0x2               // AudioSystem.DEVICE_OUT_SPEAKER
    private const val OUT_WIRED_HEADPHONE = 0x8       // AudioSystem.DEVICE_OUT_WIRED_HEADPHONE
    private const val SPEAKER_FIRST_STEP = 11         // Android 6's own volume step for the speaker, before anybody changes it
    private const val START_STEP = 15                 // where the headphones start: as loud as the speaker output was (chosen by ear)
    private const val TOP_STEP = 15

    private val audioSystem: Class<*> by lazy { Class.forName("android.media.AudioSystem") }
    private val int = Int::class.javaPrimitiveType
    private var lastProblem: String? = null           // so the same trouble is logged once, not every half minute

    /** Only the Gen 1 board on its Android 6: on any other device "headphones" can be a real socket, and the speaker would go silent. */
    fun fits(sdk: Int, board: String?, mirror11: Boolean): Boolean =
        sdk == 23 && !mirror11 && board.equals("msm8916", ignoreCase = true)

    private val fitsHere: Boolean by lazy { fits(Build.VERSION.SDK_INT, Build.BOARD, Board.mirror11) }

    /**
     * Android keeps a volume step (0 to 15) for each output. The headphones start at [START_STEP]: their curve and the equalizer make
     * them quieter than the speaker at the same step. An owner who turned the speaker's step up or down gets the same change here.
     * [untouched] is the headphones' own first value: anything else means somebody set it, and it stays.
     */
    fun startStep(speaker: Int, headphones: Int, untouched: Int): Int =
        when {
            speaker < 0 || headphones != untouched -> headphones
            speaker == 0 -> 0                                                // switched to silent stays silent
            else -> (speaker + START_STEP - SPEAKER_FIRST_STEP).coerceIn(1, TOP_STEP)
        }

    /** At every start and every half minute (one quick question to Android when all is well). */
    @Synchronized fun keep(ctx: Context) {
        if (!fitsHere) return
        val prefs = Kiosk.prefs(ctx)
        set(ctx, prefs.getBoolean("speaker_bass", true))                     // off = --es speaker_bass 0
        SpeakerEq.keep(isOn() == true && prefs.getBoolean("speaker_eq", true))      // made for this output only; off = --es speaker_eq 0
    }

    /** Asks Android itself, so it stays right after a restart. null = this Android does not answer. */
    private fun isOn(): Boolean? = try {
        audioSystem.getMethod("getDeviceConnectionState", int, String::class.java).invoke(null, OUT_WIRED_HEADPHONE, "") == 1
    } catch (e: Exception) { null }

    private fun set(ctx: Context, on: Boolean) {
        if (isOn() == on) { lastProblem = null; return }
        val problem = try {
            if (on) matchVolume(ctx)                  // before the sound moves over, so it never jumps
            val status = audioSystem.getMethod("setDeviceConnectionState", int, int, String::class.java, String::class.java)
                .invoke(null, OUT_WIRED_HEADPHONE, if (on) 1 else 0, "", "") as Int
            when {
                status != 0 -> "Android refused ($status)"
                isOn() != on -> "Android said yes but nothing changed"
                else -> null
            }
        } catch (e: Exception) { "this Android does not have it (" + e.javaClass.simpleName + ")" }
        if (problem == null || problem != lastProblem)
            Kiosk.log("audio", "speaker bass " + (if (on) "on" else "off") + (if (problem == null) "" else ": $problem"))
        lastProblem = problem
    }

    /** A volume that can't be read or set is no reason to leave the bass out. */
    private fun matchVolume(ctx: Context) {
        try {
            val speaker = step(OUT_SPEAKER)
            val headphones = step(OUT_WIRED_HEADPHONE)
            val prefs = Kiosk.prefs(ctx)
            val untouched = prefs.getInt("speaker_bass_first_step", -1).takeIf { it >= 0 }
                ?: headphones.also { prefs.edit().putInt("speaker_bass_first_step", it).apply() }
            val start = startStep(speaker, headphones, untouched)
            if (start != headphones) audioSystem.getMethod("setStreamVolumeIndex", int, int, int)
                .invoke(null, AudioManager.STREAM_MUSIC, start, OUT_WIRED_HEADPHONE)
        } catch (e: Exception) { Kiosk.log("audio", "speaker bass: Android's volume step stays as it is (" + e.javaClass.simpleName + ")") }
    }

    private fun step(device: Int): Int =
        audioSystem.getMethod("getStreamVolumeIndex", int, int).invoke(null, AudioManager.STREAM_MUSIC, device) as Int
}
