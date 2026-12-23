package com.nimrod.mirrorkiosk

import android.media.audiofx.Equalizer

/**
 * The Gen 1 speakers' own sound: Android's equalizer with one curve, chosen by ear for them together with their bass (SpeakerBass, which
 * calls this and leaves it off when the bass is off). It sits on Android's main output, so it is on everything the app plays there.
 *
 * Android turns the whole mix down by as much as the curve can add (about 5 dB here), so a boost can't make a loud song clip.
 * If Android has no equalizer, the sound carries on without it.
 */
object SpeakerEq {
    private val HZ = listOf(60, 230, 910, 3600, 14000)          // Android 6's five bands
    val DB = listOf(1, -4, -1, 3, 5)                            // less mud, clearer voices, more air

    private var eq: Equalizer? = null                           // kept: Android removes the effect when nobody holds it
    private var lastProblem: String? = null                     // so the same trouble is logged once

    /** The curve is made for exactly these bands; on others it would do something else, so it stays off. */
    fun fits(centersHz: List<Int>): Boolean = centersHz == HZ

    /** At every start and every half minute; does nothing when it is already right. */
    @Synchronized fun keep(on: Boolean) {
        val problem = try {
            when {
                !on -> { if (eq != null) { drop(); Kiosk.log("audio", "speaker equalizer off") }; null }
                eq?.enabled == true -> null
                else -> { start(); Kiosk.log("audio", "speaker equalizer on: " + DB.joinToString(" ")); null }
            }
        } catch (e: Exception) { drop(); e.javaClass.simpleName + ": " + (e.message ?: "") }
        if (problem != null && problem != lastProblem) Kiosk.log("audio", "no speaker equalizer ($problem)")
        lastProblem = problem
    }

    /** Always a new one: after a restart of Android's sound service the old one is dead. */
    private fun start() {
        drop()
        val e = Equalizer(0, 0).also { eq = it }                // session 0 = the whole mix
        val bands = (0 until e.numberOfBands).map { e.getCenterFreq(it.toShort()) / 1000 }
        check(fits(bands)) { "other bands: $bands" }
        DB.forEachIndexed { i, db -> e.setBandLevel(i.toShort(), (db * 100).toShort()) }
        e.enabled = true
        check(e.enabled) { "Android did not switch it on" }
    }

    private fun drop() {
        try { eq?.release() } catch (e: Exception) { }
        eq = null
    }
}
