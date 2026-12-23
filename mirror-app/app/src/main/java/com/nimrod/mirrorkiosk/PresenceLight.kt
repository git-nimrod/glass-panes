package com.nimrod.mirrorkiosk

/**
 * "Screen follows presence" (kiosk capability presence_screen, the same as the Linux kiosk): the app lights its own screen the
 * moment the camera sees someone and dims it to the away level after "presence_hold_s", with no trip through Home Assistant.
 *
 * Two levels are kept apart: the level ASKED for (Home Assistant's Brightness number, a pane's brightness, `/brightness/<n>`;
 * Kiosk.brightnessPct, -1 = Android in charge) and the level SHOWN right now (what this works out). Pure Kotlin, unit-tested.
 *
 * A camera that is off, missing, broken or not yet decided never darkens the screen: it falls back to the level asked for.
 * On the tested mirror Android will not go below about 4 % (10 of 255), so an away level of 0 is "as dark as the panel goes".
 */
object PresenceLight {

    /** True while the screen follows presence, the camera is working and it has decided that nobody is there. */
    fun dimmed(follows: Boolean, presenceOn: Boolean, cameraState: String, someone: Boolean?): Boolean =
        follows && presenceOn && cameraState == "running" && someone == false

    /** The level to show: the level asked for (-1 = Android's own), or the away level while dimmed (never brighter than asked). */
    fun shown(asked: Int, away: Int, dimmed: Boolean): Int {
        if (!dimmed) return asked
        val a = away.coerceIn(0, 100)
        return if (asked < 0) a else minOf(asked, a)
    }

    /** /status `brightness_now`: 0 while the screen is off, otherwise the level shown (-1 = Android's own level, not known here). */
    fun now(screenOn: Boolean, shown: Int): Int = if (!screenOn) 0 else shown

    /** Someone walked up to a DARK screen (shown at 0) with Fade in set: the light goes straight to the level asked for and the pane
     *  fades in from 0 to 100 % over the fade time instead (Discord, Dec 16, 2026: a backlight rising from 0 looked wrong). From a lit
     *  away level the pane is already showing, so the light still rises ([rise]). Same rule as the Linux kiosk (agent.py snaps_on). */
    fun snaps(rise: Boolean, ms: Int, from: Float, to: Float): Boolean = rise && ms > 0 && from == 0f && to > 0f

    /** /light (capability pane_fade): is the screen dark now, the fade time, and how many walk-ups lit it from dark. */
    fun lightJson(dark: Boolean, fadeMs: Int, lit: Int): String = "{\"ok\":true,\"dark\":$dark,\"fade_ms\":$fadeMs,\"lit\":$lit}"

    /** A waiting /light call: how long it may be held (?wait= seconds, at most 25) and how often it looks at the light. */
    fun waitMs(text: String?): Long {
        val s = text?.toDoubleOrNull() ?: return 0L
        return if (s.isNaN() || s <= 0) 0L else (minOf(s, 25.0) * 1000).toLong()
    }
    const val LIGHT_LOOK_MS = 250L

    /** How far apart the steps of a walk-up rise are (about 30 a second). */
    const val RISE_STEP_MS = 33L

    /** The light part-way through a rise from start to end over ms, when someone walks up and Home Assistant's Fade in is set.
     *  Even to the eye (Dec 11, 2026): eased in and out along perceived lightness (about the cube root of the light), then turned
     *  back into light, so half time is an eighth of the light. The old ease-out reached half the light in a fifth of the time and
     *  looked like the screen snapping on. Same curve as the Linux kiosk (agent.py ramp_level). */
    fun rise(start: Float, end: Float, elapsedMs: Long, ms: Int): Float {
        if (ms <= 0 || elapsedMs >= ms) return end
        if (elapsedMs <= 0) return start
        val t = elapsedMs.toFloat() / ms
        val e = t * t * (3f - 2f * t)
        val a = Math.cbrt((start.coerceAtLeast(0f) / 100f).toDouble()).toFloat()
        val b = Math.cbrt((end.coerceAtLeast(0f) / 100f).toDouble()).toFloat()
        val l = a + (b - a) * e
        return 100f * l * l * l
    }
}
