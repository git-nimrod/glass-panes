package com.nimrod.mirrorkiosk

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager

/**
 * The network watchdog: gets the mirror back on Wi-Fi after it dropped off (a router restart or upgrade), so nobody has to pull the
 * plug. The rules are in NetLogic.kt. Called every 30 seconds by MainActivity's watchdog; it stores no network name and no password
 * and only uses what an ordinary app may do on Android 6 (reconnect, Wi-Fi off and on).
 */
object NetWatch {
    @Volatile private var seenOnline = false
    @Volatile private var downSinceMs = 0L
    @Volatile private var tries = 0
    @Volatile private var lastTryMs = 0L
    @Volatile private var drops = 0
    @Volatile private var lastStep = ""

    /** True when Android says some network (Wi-Fi or a USB network adapter) is connected. */
    @Suppress("DEPRECATION")          // activeNetworkInfo is the Android 6 way
    private fun online(ctx: Context): Boolean = try {
        val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.activeNetworkInfo?.isConnected == true
    } catch (e: Exception) { true }                     // cannot tell: never act on a guess

    /** One look. [nowMs] is Kiosk.mono(). True when the network has just come back after a drop. */
    @Suppress("DEPRECATION")          // setWifiEnabled is allowed for an ordinary app on Android 6
    fun check(ctx: Context, nowMs: Long): Boolean {
        if (online(ctx)) {
            val back = downSinceMs != 0L
            if (back) Kiosk.log("network_back", "after " + (nowMs - downSinceMs) / 1000 + " s")
            seenOnline = true; downSinceMs = 0L; tries = 0
            return back
        }
        if (!seenOnline) return false
        if (downSinceMs == 0L) { downSinceMs = nowMs; drops++; Kiosk.log("network_lost", "") }
        val step = NetLogic.decide(true, (nowMs - downSinceMs) / 1000, tries, (nowMs - lastTryMs) / 1000)
        if (step == NetLogic.NOTHING) return false
        tries++; lastTryMs = nowMs; lastStep = step
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (step == NetLogic.CONNECT) {
                if (!wm.isWifiEnabled) wm.isWifiEnabled = true
                wm.reconnect()
                Kiosk.log("network_retry", "asked for the Wi-Fi again")
            } else {
                wm.isWifiEnabled = false
                Kiosk.main.postDelayed({ try { wm.isWifiEnabled = true } catch (e: Exception) { Kiosk.log("network_retry", "could not switch Wi-Fi on (" + e.javaClass.simpleName + ")") } }, 5000)
                Kiosk.log("network_retry", "Wi-Fi off and on")
            }
        } catch (e: Exception) {
            Kiosk.log("network_retry", "Android refused (" + e.javaClass.simpleName + ")")
        }
        return false
    }

    fun json(nowMs: Long): String {
        val down = downSinceMs
        return NetLogic.json(seenOnline && down == 0L, seenOnline, if (down == 0L) 0L else (nowMs - down) / 1000, tries, drops, lastStep)
    }
}
