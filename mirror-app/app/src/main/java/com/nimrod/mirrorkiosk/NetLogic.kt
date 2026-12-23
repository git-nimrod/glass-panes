package com.nimrod.mirrorkiosk

/**
 * The rules of the network watchdog (NetWatch.kt), with no Android in them so they are tested on their own in src/test. The same
 * rules as the Linux kiosk's (mirror-linux/system/net-watch.py), without its restart of the board: this app has no root.
 *
 * Until the mirror has been on the network once since the app started, only a Wi-Fi radio that is not running is touched ([atStart]):
 * a mirror whose Wi-Fi is on but has no network to join is left alone. After that, off the network for 2 minutes: ask Android to
 * connect the Wi-Fi again. Still off 5 minutes later, and every 5 minutes after that: switch Wi-Fi off and on.
 */
object NetLogic {
    const val FIRST_TRY_S = 120L
    const val TRY_EVERY_S = 300L

    const val START_OFF_S = 30L         // switched off in Android's settings: nothing else will switch it on
    const val START_FAILED_S = 180L     // wanted on but not running: a normal power-on takes up to about 2.5 minutes

    const val NOTHING = "nothing"
    const val CONNECT = "connect"
    const val RADIO = "radio"

    /**
     * What to do now. [downS]: how long the mirror has been off the network (0 = it is on). [tries]: how many times something was
     * tried since it dropped off. [sinceTryS]: how long ago the last try was.
     */
    fun decide(seenOnline: Boolean, downS: Long, tries: Int, sinceTryS: Long): String {
        if (!seenOnline || downS <= 0 || downS < FIRST_TRY_S) return NOTHING
        if (tries == 0) return CONNECT
        return if (sinceTryS >= TRY_EVERY_S) RADIO else NOTHING
    }

    /**
     * What to do while the mirror has not been on the network since the app started. [radioOn]: Android says Wi-Fi is on. [wantedOn]:
     * Android's own setting says it should be. [waitS]: how long the app has been waiting. [tries] and [sinceTryS] as in [decide].
     *
     * Switched off (also what a power cut leaves behind in the middle of [RADIO]): switch it on. Wanted but not running, because it
     * failed to start: Android ignores "on" while its setting already says on, so it has to go off and on.
     */
    fun atStart(radioOn: Boolean, wantedOn: Boolean, airplane: Boolean, waitS: Long, tries: Int, sinceTryS: Long): String {
        if (radioOn || airplane || waitS < (if (wantedOn) START_FAILED_S else START_OFF_S)) return NOTHING
        if (tries > 0 && sinceTryS < TRY_EVERY_S) return NOTHING
        return if (wantedOn) RADIO else CONNECT
    }

    /** /status `network_watch`, the same fields as the Linux kiosk (reboot_after_min is always 0 here). */
    fun json(online: Boolean, seenOnline: Boolean, downS: Long, tries: Int, drops: Int, lastStep: String): String =
        "{\"online\":" + online + ",\"seen_online\":" + seenOnline + ",\"down_s\":" + downS + ",\"tries\":" + tries +
            ",\"drops\":" + drops + ",\"last_step\":\"" + lastStep + "\",\"reconnect\":true,\"reboot_after_min\":0}"
}
