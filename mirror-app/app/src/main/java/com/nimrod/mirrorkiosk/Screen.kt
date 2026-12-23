package com.nimrod.mirrorkiosk

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import android.os.PowerManager
import android.view.WindowManager
import com.nimrod.mirrorkiosk.pane.BoxScreen
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Lets the app turn the screen off. Android only allows an ordinary app to do that as a "device administrator" with the force-lock
 * policy (nothing else: no wiping, no passwords). Turn it on once from a computer:
 *   adb shell dpm set-active-admin com.nimrod.mirrorkiosk/.ScreenAdmin
 * (On mirror-android-2 and later, Android's sleep turns the panel fully black, not just dim.)
 * To uninstall the app later, switch it off first in Settings > Security > Device administrators.
 */
class ScreenAdmin : DeviceAdminReceiver()

/** The screen on and off, for /screen/on and /screen/off (Home Assistant's Screen switch). */
object Screen {

    const val SETUP = "adb shell dpm set-active-admin com.nimrod.mirrorkiosk/.ScreenAdmin"

    private fun admin(ctx: Context) = ComponentName(ctx, ScreenAdmin::class.java)
    private fun dpm(ctx: Context) = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private fun power(ctx: Context) = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager

    /** Whether the screen can be switched off (the device-admin step above was done). */
    fun offReady(ctx: Context): Boolean = try { dpm(ctx).isAdminActive(admin(ctx)) } catch (e: Exception) { false }

    /**
     * Stop being a device administrator, so Android lets the app's updates be removed (going back to the built-in copy). Waits up to
     * [waitMs] for Android to finish (it removes an admin a moment later). The app turns it on again at its next start
     * (SystemSetup.ensureScreenAdmin). True when it is no longer active.
     */
    fun dropAdmin(ctx: Context, waitMs: Long = 3000): Boolean {
        if (!offReady(ctx)) return true
        return try {
            dpm(ctx).removeActiveAdmin(admin(ctx))
            val until = android.os.SystemClock.elapsedRealtime() + waitMs
            while (offReady(ctx) && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(100)
            Kiosk.log("screen_admin", if (offReady(ctx)) "asked to stop, Android has not yet" else "stopped, to go back to the built-in version")
            !offReady(ctx)
        } catch (e: Exception) {
            Kiosk.log("screen_admin", "could not stop it (" + e.javaClass.simpleName + ")")
            false
        }
    }

    /** True while the screen is on (Android's "interactive"). */
    fun isOn(ctx: Context): Boolean = power(ctx).isInteractive

    /**
     * The page's window asks Android to turn the screen on and keep it on (MainActivity.onCreate). Left on while the screen goes to
     * sleep, Android acts on them again the moment it lays the window out once more: the stock Swipe lock screen is landscape, so on a
     * portrait mirror going to sleep relaid the window and woke the screen 10-100 ms later (public #63, also seen on a RevP20 in #6).
     * So both come off just before the screen is switched off and go back on when it is on again, by whatever route.
     */
    private const val WAKE_FLAGS = WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON

    /** How many times Android said the screen went on or off. In /events, so even a wake that lasts a moment reaches Home Assistant. */
    @Volatile var changes = 0L; private set
    @Volatile private var offAskedMs = 0L
    @Volatile private var watching = false

    /** Puts the wake flags on or takes them off the page's window. [wait]: return only once it is done (at most a second). */
    private fun wakeFlags(on: Boolean, wait: Boolean) {
        val act = Kiosk.activity ?: return
        val apply = Runnable {
            try { if (on) act.window.addFlags(WAKE_FLAGS) else act.window.clearFlags(WAKE_FLAGS) } catch (e: Exception) { /* window gone */ }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) { apply.run(); return }
        val done = CountDownLatch(1)
        Kiosk.main.post { apply.run(); done.countDown() }
        if (wait) try { done.await(1, TimeUnit.SECONDS) } catch (e: InterruptedException) { /* go on */ }
    }

    /** Listen for Android's screen on/off (they can only be heard by a running app, not from the manifest). Called once at start. */
    fun watch(ctx: Context) {
        if (watching) return
        watching = true
        val onNow = isOn(ctx)
        Kiosk.main.post { BoxScreen.set(onNow) }
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
        ctx.applicationContext.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                changes++
                if (intent.action != Intent.ACTION_SCREEN_ON) { BoxScreen.set(false); return }
                val sinceOff = Kiosk.mono() - offAskedMs
                if (ScreenWake.cameBackEarly(offAskedMs, sinceOff)) {
                    // The lock screen's relayout lit the screen straight back up (#63): switch it off once more, without the
                    // wake flags. offAskedMs is cleared first, so a second bounce is left alone rather than looping.
                    offAskedMs = 0L
                    Kiosk.log("screen_woke", "back on " + sinceOff + " ms after it was switched off; switching it off again (if this repeats: Settings > Security > Screen lock > None)")
                    try { dpm(c).lockNow() } catch (e: SecurityException) { wakeFlags(on = true, wait = false); BoxScreen.set(true) }
                    return
                }
                wakeFlags(on = true, wait = false)
                BoxScreen.set(true)
            }
        }, filter)
    }

    /** Turns the screen off. Returns null when done, or a reason in plain words. */
    fun off(ctx: Context): String? {
        if (!offReady(ctx)) return "screen off is not set up on this mirror yet: run " + SETUP
        wakeFlags(on = false, wait = true)
        return try {
            offAskedMs = Kiosk.mono()
            dpm(ctx).lockNow()
            Kiosk.log("screen_off", "asked")
            null
        } catch (e: SecurityException) {
            offAskedMs = 0L
            wakeFlags(on = true, wait = false)
            "Android refused to switch the screen off: run " + SETUP
        }
    }

    /** Turns the screen on. The page's keep-screen-on flag, put back here, holds it on afterwards. */
    @Suppress("DEPRECATION")          // SCREEN_BRIGHT_WAKE_LOCK + ACQUIRE_CAUSES_WAKEUP is still the way to wake the screen on Android 6
    fun on(ctx: Context) {
        if (isOn(ctx)) return
        val lock = power(ctx).newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
            "mirrorkiosk:screen")
        lock.acquire(3000)          // released by itself; ON_AFTER_RELEASE gives the page time to take over
        offAskedMs = 0L
        wakeFlags(on = true, wait = false)      // the page's keep-screen-on flag takes over (it came off with the screen, see off())
        Kiosk.log("screen_on", "asked")
    }

    fun json(ctx: Context): String =
        "{\"on\":" + isOn(ctx) + ",\"off_ready\":" + offReady(ctx) +
            ",\"follows_presence\":" + Kiosk.screenFollowsPresence(ctx) + ",\"dimmed\":" + Kiosk.dimmedForNobody(ctx) + "}"
}

/** Pure rules for [Screen] (tested without a device). */
object ScreenWake {
    /** A wake this soon after an off the app asked for is the screen coming straight back (#63), not someone waking it. */
    const val EARLY_MS = 3000L

    fun cameBackEarly(offAskedMs: Long, sinceOffMs: Long): Boolean = offAskedMs > 0L && sinceOffMs in 0..EARLY_MS
}
