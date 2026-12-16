package com.nimrod.mirrorkiosk

/**
 * Keeps telling the browser engine that memory is short while Android says it still is.
 *
 * Android sends onTrimMemory once each time the level rises, and the mirror can sit at "low" or "critical" for a long time. GeckoView
 * reacts to that one message and then hears nothing more, so whatever the page allocates afterwards is kept. Every two minutes this
 * reads Android's current level for the app (ActivityManager.getMyMemoryState) and, while it is RUNNING_LOW (10) or RUNNING_CRITICAL
 * (15), or any level Android uses for a backgrounded app, sends Gecko "memory-pressure: low-memory" again (the same signal GeckoView
 * itself sends for critical memory). Idea from the Glassworks project's legacy engine (that file is MPL-2.0; the idea is rewritten here, no code copied), measured there on an emulator only.
 * Pure decision here so it is unit-tested; the timer is in MainActivity.
 */
object MemoryWatch {
    const val EVERY_MS = 120_000L
    const val RUNNING_LOW = 10            // ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
    const val RUNNING_CRITICAL = 15       // ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
    const val UI_HIDDEN = 20              // ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN: the screen is not ours, nothing to protect

    /**
     * Owner's call (Dec 11, 2026): a widget the native code can't draw still goes in a browser box, except while memory stays
     * critical. Counted at each round: how many rounds in a row Android has said RUNNING_CRITICAL (or worse, while the kiosk is
     * the screen). The pane built next skips its boxes once this is [SKIP_AFTER] or more, so one short spike doesn't change a pane.
     */
    const val SKIP_AFTER = 2

    /**
     * Android 6 does not say "critical" from free memory: ActivityManagerService sets RUNNING_CRITICAL for the app in front when 3
     * or fewer cached and empty background processes are left (ProcessList.TRIM_CRITICAL_THRESHOLD, AOSP android-6.0.1). A kiosk
     * with few apps sits there with hundreds of MB free, and a map card showed "Paused to save memory" with ~450 MB available
     * (Discord, Dec 16, 2026). So a round only counts while available memory (ActivityManager.MemoryInfo.availMem) is also under
     * this floor. 200 MB leaves room for a box's page (~71 MB, Nov 30) and is not measured as the best number: tune it on a mirror.
     */
    const val FLOOR_MB = 200L

    /** [availableMb] < 0 = unknown: the trim level alone decides, as before the floor. */
    fun criticalRounds(before: Int, trimLevel: Int, availableMb: Long = -1): Int =
        if ((trimLevel == RUNNING_CRITICAL || trimLevel >= 40) && (availableMb < 0 || availableMb < FLOOR_MB)) before + 1 else 0

    fun skipBoxes(rounds: Int): Boolean = rounds >= SKIP_AFTER

    /** Should the engine be told again? Low and critical while the page shows, and every background level from 40 up. */
    fun shouldSignal(trimLevel: Int): Boolean =
        trimLevel == RUNNING_LOW || trimLevel == RUNNING_CRITICAL || trimLevel >= 40
}
