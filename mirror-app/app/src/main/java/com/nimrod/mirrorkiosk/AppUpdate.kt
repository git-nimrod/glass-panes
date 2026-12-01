package com.nimrod.mirrorkiosk

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Installs a newer version of this app that Home Assistant sends (POST /update/install?sha256=..., the APK as the body; ControlService).
 *
 * Only possible when the app is a built-in privileged app (the 2AO image from mirror-android-3 on): Android 6 then gives it INSTALL_PACKAGES, and
 * PackageInstaller installs without anyone tapping. On older images (the app installed with adb) `can_install` is false and Home
 * Assistant says to install with adb instead.
 *
 * Steps: the file is written to the app's own cache while its SHA-256 is computed; then UpdateLogic decides (hash, same app, newer,
 * same signing key); then Home Assistant gets its answer; then Android installs it. Installing a new version of itself stops the app;
 * Android starts it again (it is the home app, persistent, and UpdateReceiver below also starts it), and the diary says "app_updated".
 */
object AppUpdate {
    @Volatile var state = "idle"           // idle | receiving | checking | installing | failed
    @Volatile var detail = ""
    @Volatile var received = 0L
    @Volatile var total = 0L
    private val busy = AtomicBoolean(false)
    const val ACTION_STATUS = "com.nimrod.mirrorkiosk.UPDATE_STATUS"

    fun canInstall(ctx: Context): Boolean =
        ctx.checkSelfPermission(android.Manifest.permission.INSTALL_PACKAGES) == PackageManager.PERMISSION_GRANTED

    private fun file(ctx: Context) = File(ctx.cacheDir, "update.apk")

    @Suppress("DEPRECATION")          // GET_SIGNATURES is the Android 6 way (GET_SIGNING_CERTIFICATES came in Android 9)
    fun signers(info: PackageInfo?): Set<String> =
        (info?.signatures ?: emptyArray<Signature>()).map { UpdateLogic.hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet()

    @Suppress("DEPRECATION")
    fun installedSigners(ctx: Context): Set<String> = try {
        signers(ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES))
    } catch (e: Exception) { emptySet() }

    @Suppress("DEPRECATION")
    fun versionCode(ctx: Context): Int = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode } catch (e: Exception) { -1 }

    fun json(ctx: Context): String {
        val p = Kiosk.prefs(ctx)
        val base = UpdateLogic.json(canInstall(ctx), state, detail, received, total, versionCode(ctx), installedSigners(ctx), BuildConfig.VERSION_CODE)
        // going back: the last version that ran well, how often this one has started without settling, and what was given up last
        return base.dropLast(1) + ",\"good_version_code\":" + p.getInt("good_version_code", -1) +
            ",\"probation_starts\":" + (if (p.getInt("probation_code", -1) == versionCode(ctx)) p.getInt("probation_starts", 0) else 0) +
            ",\"rolled_back_from\":" + p.getInt("rolled_back_from", -1) + ",\"can_roll_back\":" + (rollbackTarget(ctx) != null) + "}"
    }

    // ---------------- going back when an update keeps falling over ----------------

    /** A version that has run this long without the app stopping is a good one (its file is kept to go back to). */
    private const val GOOD_AFTER_MS = 3 * 60_000L
    /** A new version that starts this many times without lasting [GOOD_AFTER_MS] is given up. */
    const val STARTS_TO_GIVE_UP = 3
    /** Android's PackageManager.INSTALL_ALLOW_DOWNGRADE (hidden). Android 6 honours it for any app that may install; 7 and later
     *  only for debuggable builds, which is why going back is done this way only on the mirror's Android 6. */
    private const val INSTALL_ALLOW_DOWNGRADE = 0x00000080

    private fun goodFile(ctx: Context) = File(ctx.filesDir, "known-good.apk")

    /** At every start (ControlService): a version that is not known good yet is on probation until it has run 3 minutes. */
    fun watchHealth(ctx: Context) {
        val app = ctx.applicationContext
        val p = Kiosk.prefs(app)
        val code = versionCode(app)
        if (code <= 0 || p.getInt("good_version_code", -1) == code) return
        val starts = (if (p.getInt("probation_code", -1) == code) p.getInt("probation_starts", 0) else 0) + 1
        p.edit().putInt("probation_code", code).putInt("probation_starts", starts).commit()
        if (starts > STARTS_TO_GIVE_UP && rollbackTarget(app) != null) {
            val why = "version $code stopped $STARTS_TO_GIVE_UP times before running 3 minutes"
            Kiosk.main.postDelayed({ rollback(app, why) }, 20_000)                 // let it say so in the diary and to Home Assistant first
            return
        }
        Kiosk.main.postDelayed({ markGood(app, code) }, GOOD_AFTER_MS)
    }

    /** This version ran 3 minutes: it is the one to go back to from now on (its file is copied, about 90 MB, once per version). */
    private fun markGood(ctx: Context, code: Int) {
        if (versionCode(ctx) != code) return
        thread(name = "app-known-good", isDaemon = true) {
            try {
                val src = File(ctx.applicationInfo.sourceDir)
                val dest = goodFile(ctx)
                val tmp = File(ctx.filesDir, "known-good.apk.part")
                if (src.isFile && ctx.filesDir.usableSpace > src.length() * 3) {
                    src.inputStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o, 64 * 1024) } }
                    if (!tmp.renameTo(dest)) { dest.delete(); tmp.renameTo(dest) }
                }
                Kiosk.prefs(ctx).edit().putInt("good_version_code", code).putInt("probation_starts", 0).apply()
                Kiosk.log("update_good", "version $code ran 3 minutes: kept as the one to go back to")
            } catch (e: Exception) {
                Kiosk.log("update_good", "could not keep this version's file (" + e.javaClass.simpleName + ")")
            }
        }
    }

    /** What going back would install: "file" (the kept last good version), "built_in" (drop the updates, back to the image's own
     *  copy), or null (nothing to go back to). */
    fun rollbackTarget(ctx: Context): String? {
        val good = Kiosk.prefs(ctx).getInt("good_version_code", -1)
        if (!canInstall(ctx)) return null
        if (good > 0 && good != versionCode(ctx) && goodFile(ctx).isFile) return "file"
        if ((ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) return "built_in"
        return null
    }

    /** Go back now (a new version that keeps falling over, or Home Assistant asked). Null when it has started, else why not. */
    fun rollback(ctx: Context, why: String): String? {
        val app = ctx.applicationContext
        val target = rollbackTarget(app) ?: return "there is no earlier version on this mirror to go back to"
        if (!busy.compareAndSet(false, true)) return "an update is being received or installed"
        val from = versionCode(app)
        Kiosk.prefs(app).edit().putInt("rolled_back_from", from).putInt("rollback_stage", if (target == "file") 1 else 2).commit()
        state = "rolling_back"; detail = why
        Kiosk.log("update_rollback", "from version $from to " + (if (target == "file") "the last good version" else "the built-in version") + ": " + why)
        thread(name = "app-rollback", isDaemon = true) {
            try { Thread.sleep(1_500); if (target == "file") installGood(app) else dropUpdates(app) }
            catch (e: Exception) { fail("going back failed (" + e.javaClass.simpleName + ")"); busy.set(false) }
        }
        return null
    }

    /** Install the kept last good version over a newer one (allowed on Android 6 with the downgrade flag). */
    private fun installGood(app: Context) {
        val f = goodFile(app)
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(app.packageName)
        params.setSize(f.length())
        try {
            val field = params.javaClass.getField("installFlags")
            field.setInt(params, field.getInt(params) or INSTALL_ALLOW_DOWNGRADE)
        } catch (e: Exception) { Kiosk.log("update_rollback", "could not ask for an older version (" + e.javaClass.simpleName + ")") }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, f.length()).use { out ->
                f.inputStream().use { it.copyTo(out, 64 * 1024) }
                session.fsync(out)
            }
            val status = PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java).setAction(ACTION_STATUS), PendingIntent.FLAG_UPDATE_CURRENT)
            session.commit(status.intentSender)
        }
    }

    /** Remove the installed updates: Android goes back to the copy built into the mirror's image (needs DELETE_PACKAGES). */
    private fun dropUpdates(app: Context) {
        Kiosk.prefs(app).edit().putInt("rollback_stage", 2).commit()
        if (UpdateLogic.dropAdminFirst("built_in", Screen.offReady(app))) Screen.dropAdmin(app)
        val status = PendingIntent.getBroadcast(app, 7, Intent(app, UpdateReceiver::class.java).setAction(ACTION_STATUS), PendingIntent.FLAG_UPDATE_CURRENT)
        app.packageManager.packageInstaller.uninstall(app.packageName, status.intentSender)
    }

    private fun persistentSystemApp(ctx: Context): Boolean {
        val f = ctx.applicationInfo.flags
        return (f and android.content.pm.ApplicationInfo.FLAG_PERSISTENT) != 0 &&
            (f and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
    }

    /**
     * Notice when a newer version is installed than the code that is running (see UpdateLogic.needsRestart). Android 6 can keep a
     * persistent built-in app on its old code after an update until the mirror loses power. The app does NOT restart the mirror
     * itself: a soft restart brings back this board's striped, grainy text, and only a power cut clears that. So it says so instead:
     * /status shows update state "restart_needed", and Home Assistant tells the person to turn the mirror off and on.
     * Called when Android says the install worked, when the app is told it was replaced, and at every start.
     */
    fun checkRunningCode(ctx: Context, why: String) {
        val installed = versionCode(ctx)
        if (!UpdateLogic.needsRestart(BuildConfig.VERSION_CODE, installed, persistentSystemApp(ctx), alreadyTriedFor = -1)) return
        state = "restart_needed"; detail = "version code " + installed + " is installed but " + BuildConfig.VERSION_CODE + " is running: turn the mirror off and on to finish"
        Kiosk.log("update_restart_needed", why + ": running " + BuildConfig.VERSION_CODE + ", installed " + installed)
    }

    /** At every start: drop a file left from an earlier try, and note in the diary when the app came back as a newer version. */
    fun onStart(ctx: Context) {
        try { file(ctx).delete() } catch (e: Exception) { }
        val p = Kiosk.prefs(ctx)
        val now = versionCode(ctx)
        val before = p.getInt("last_version_code", -1)
        if (before in 1 until now) Kiosk.log("app_updated", "from " + before + " to " + now + " (" + Kiosk.versionName(ctx) + ")")
        if (before != now) p.edit().putInt("last_version_code", now).apply()
        checkRunningCode(ctx, "at start")
    }

    /**
     * Reads [length] bytes of the upload from [input] and checks them. Returns null when the file is good and installing has been
     * scheduled (call [installLater] after answering), or the reason it was refused. Never throws.
     */
    fun receive(ctx: Context, input: InputStream, length: Long, sha256: String?): String? {
        if (!canInstall(ctx)) return "this mirror cannot install updates by itself (it needs the app built into the 2AO image from mirror-android-3 on); install it with adb"
        if (!busy.compareAndSet(false, true)) return "an update is already being received or installed"
        var ok = false
        try {
            val f = file(ctx)
            val problem = UpdateLogic.requestProblem(sha256, length, ctx.cacheDir.usableSpace)
            if (problem != null) return fail(problem)
            state = "receiving"; detail = ""; received = 0; total = length
            Kiosk.log("update_receiving", (length / 1_048_576).toString() + " MB")
            val digest = MessageDigest.getInstance("SHA-256")
            f.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (received < length) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), length - received).toInt())
                    if (n < 0) return fail("the upload stopped after " + received + " of " + length + " bytes")
                    out.write(buf, 0, n)
                    digest.update(buf, 0, n)
                    received += n
                }
            }
            state = "checking"
            @Suppress("DEPRECATION")
            val info = ctx.packageManager.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNATURES)
            @Suppress("DEPRECATION")
            val why = UpdateLogic.installProblem(
                UpdateLogic.hex(digest.digest()), sha256!!,
                info?.packageName, ctx.packageName,
                info?.versionCode ?: -1, versionCode(ctx),
                signers(info), installedSigners(ctx))
            if (why != null) return fail(why)
            state = "installing"
            detail = "version " + (info?.versionName ?: "?")
            ok = true
            return null
        } catch (e: Exception) {
            return fail("the update could not be saved (" + e.javaClass.simpleName + ")")
        } finally {
            if (!ok) { try { file(ctx).delete() } catch (e: Exception) { }; busy.set(false) }
        }
    }

    private fun fail(why: String): String {
        state = "failed"; detail = why
        Kiosk.log("update_refused", why)
        return why
    }

    /** Hands the checked file to Android's installer, a moment after Home Assistant has its answer (installing stops this app). */
    fun installLater(ctx: Context) {
        val app = ctx.applicationContext
        thread(name = "app-update", isDaemon = true) {
            try {
                Thread.sleep(1_500)
                val f = file(app)
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                params.setSize(f.length())
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("base.apk", 0, f.length()).use { out ->
                        f.inputStream().use { it.copyTo(out, 64 * 1024) }
                        session.fsync(out)
                    }
                    Kiosk.log("update_installing", detail)
                    val status = PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java).setAction(ACTION_STATUS),
                        PendingIntent.FLAG_UPDATE_CURRENT)
                    session.commit(status.intentSender)
                }
                // if Android answers instead of replacing us, UpdateReceiver records why; the file is dropped at the next start
            } catch (e: Exception) {
                fail("Android's installer refused it (" + e.javaClass.simpleName + ")")
                try { file(app).delete() } catch (x: Exception) { }
                busy.set(false)
            }
        }
    }

    /** Called by UpdateReceiver with Android's answer, when the app is still running to hear it (a failure, usually). */
    fun installerSaid(ctx: Context, status: Int, message: String?) {
        val p = Kiosk.prefs(ctx)
        val stage = p.getInt("rollback_stage", 0)
        if (stage == 1 && status != PackageInstaller.STATUS_SUCCESS &&
            (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) {
            // the kept version was refused: the built-in one is the last way back
            Kiosk.log("update_rollback", "the last good version was refused (status $status); going back to the built-in one")
            thread(name = "app-rollback", isDaemon = true) {      // off the receiver's thread: dropping the admin waits a moment
                try { dropUpdates(ctx) } catch (e: Exception) { fail("going back failed (" + e.javaClass.simpleName + ")"); busy.set(false) }
            }
            return
        }
        // going back to the built-in copy did not happen: the app stays, so it takes its screen admin back now
        if (stage == 2 && status != PackageInstaller.STATUS_SUCCESS) SystemSetup.ensureScreenAdmin(ctx)
        if (stage != 0) p.edit().putInt("rollback_stage", 0).apply()
        if (status == PackageInstaller.STATUS_SUCCESS) {
            state = "idle"; detail = "installed"
            Kiosk.log("update_installed")
            checkRunningCode(ctx, "installer said done")
        } else {
            fail("Android's installer said no (status " + status + (if (message.isNullOrBlank()) "" else ": " + message) + ")")
        }
        try { file(ctx).delete() } catch (e: Exception) { }
        busy.set(false)
    }
}

/**
 * Two broadcasts for updates: Android's answer from the installer (ACTION_STATUS, from our own PendingIntent), and "this app was
 * replaced by a newer version" (MY_PACKAGE_REPLACED), which starts the screen again straight away.
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Kiosk.init(ctx)
        when (intent.action) {
            AppUpdate.ACTION_STATUS -> AppUpdate.installerSaid(ctx,
                intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE),
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                AppUpdate.checkRunningCode(ctx, "app replaced")
                try {
                    ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) { /* the home screen comes back by itself anyway */ }
            }
        }
    }
}
