package com.nimrod.mirrorkiosk

/**
 * The rules of the network watchdog (NetWatch.kt), with no Android in them so they are tested on their own in src/test. The same
 * rules as the Linux kiosk's (mirror-linux/system/net-watch.py), without its restart of the board: this app has no root.
 *
 * Nothing happens until the mirror has been on the network once since the app started, so a mirror with no Wi-Fi set up is left
 * alone. Off the network for 2 minutes: ask Android to connect the Wi-Fi again. Still off 5 minutes later, and every 5 minutes
 * after that: switch Wi-Fi off and on.
 */
object NetLogic {
    const val FIRST_TRY_S = 120L
    const val TRY_EVERY_S = 300L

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

    /** /status `network_watch`, the same fields as the Linux kiosk (reboot_after_min is always 0 here). */
    fun json(online: Boolean, seenOnline: Boolean, downS: Long, tries: Int, drops: Int, lastStep: String): String =
        "{\"online\":" + online + ",\"seen_online\":" + seenOnline + ",\"down_s\":" + downS + ",\"tries\":" + tries +
            ",\"drops\":" + drops + ",\"last_step\":\"" + lastStep + "\",\"reconnect\":true,\"reboot_after_min\":0}"
}
