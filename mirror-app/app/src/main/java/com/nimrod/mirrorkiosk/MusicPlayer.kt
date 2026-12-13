package com.nimrod.mirrorkiosk

import android.content.Context
import android.content.SharedPreferences
import dev.glassworks.sendspin.SendspinPlayer
import dev.glassworks.sendspin.SsIdentity
import dev.glassworks.sendspin.SsPairingRecord
import dev.glassworks.sendspin.SsStore
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * The Music Assistant player: Music Assistant plays to the mirror as one of its own speakers, in step with its other Sendspin
 * speakers, without Home Assistant's media player in between. The player is Glassworks' Sendspin player (../sendspin).
 *
 * The rules (MusicLogic): switched in Home Assistant ("Music Assistant player", /esphome/music/<on|off>), OFF by default, nothing
 * runs unless it is on. While it is on, the ESPHome server runs too (EspServer): Home Assistant 2026.11 and later reads the
 * player's id from it and hands Music Assistant the pairing token over the encrypted connection, so Music Assistant pairs by
 * itself. The player finds Music Assistant on its own (mDNS, then port 8927 on the Home Assistant host) and dials out to it; the
 * mirror opens no port for it.
 *
 * Secrets (the player's key, the pairing keys) stay in the app's private storage (`sendspin.xml`) and are never logged or shown;
 * /status says only whether the player is paired.
 */
object MusicPlayer {
    private const val PREF_ON = "music_on"
    private const val PREF_NAME = "music_name"
    private const val DUCK_EVERY_MS = 200L

    @Volatile private var app: Context? = null
    @Volatile private var player: SendspinPlayer? = null
    @Volatile var on = false; private set
    @Volatile private var failed = false
    @Volatile private var ducker: Thread? = null

    /** Read the switch at app start and start the player if it is on. After EspServer.init: a player that is on runs its server. */
    @Synchronized
    fun init(ctx: Context) {
        app = ctx.applicationContext
        apply(Kiosk.prefs(ctx).getBoolean(PREF_ON, false))
        if (on) EspServer.musicChanged()
    }

    /** The app's service is going away: say goodbye to Music Assistant (the switch stays as it is). */
    @Synchronized
    fun shutdown() = stopPlayer("shutdown")

    /**
     * Switch the player. [name] (the mirror's name in Lemon Glass Panes, sent by Home Assistant) is what Music Assistant lists it
     * as; a new name restarts the player so Music Assistant hears it. Blocking (a stop waits for the goodbye): not on the main thread.
     */
    @Synchronized
    fun set(ctx: Context, on: Boolean, name: String? = null) {
        app = ctx.applicationContext
        val p = Kiosk.prefs(ctx)
        val ed = p.edit().putBoolean(PREF_ON, on)
        val renamed = name != null && MusicLogic.cleanName(name) != MusicLogic.cleanName(p.getString(PREF_NAME, null))
        if (name != null) ed.putString(PREF_NAME, MusicLogic.cleanName(name))
        ed.apply()
        if (renamed) stopPlayer("restart")
        apply(on)
        EspServer.musicChanged()                  // the ESPHome server runs while this is on, and Home Assistant re-reads the id
    }

    @Synchronized
    private fun apply(want: Boolean) {
        if (want != on) Kiosk.log("music", if (want) "music assistant player on" else "music assistant player off")
        on = want
        if (want) startPlayer() else { stopPlayer("user_request"); failed = false }
    }

    private fun startPlayer() {
        if (player != null) return
        val ctx = app ?: return
        val p = Kiosk.prefs(ctx)
        val identity = SendspinPlayer.Identity(
            name = MusicLogic.cleanName(p.getString(PREF_NAME, null)),
            productName = "Lululemon Studio mirror",
            manufacturer = "Lemon Glass Panes",
            softwareVersion = "Mirror app " + Kiosk.versionName(ctx),
            macAddress = EspServer.mac(),       // the mirror's ESPHome MAC, so Music Assistant can tell it is the same device
        )
        val settings = object : SendspinPlayer.Settings {
            override val server = SendspinPlayer.AUTO
            override val flac = true             // only offered when the mirror has a FLAC decoder; otherwise PCM
            override val unpairedAccess = false  // paired only: Home Assistant hands Music Assistant the token
        }
        val made = try {
            SendspinPlayer(ctx, PrefsStore(ctx), identity, settings, homeAssistantUrl = { haBase(ctx) })
        } catch (e: Exception) {
            failed = true
            Kiosk.log("music", "player failed to start: " + e.javaClass.simpleName)
            return
        }
        try { made.start() } catch (e: Exception) {
            failed = true
            Kiosk.log("music", "player failed to start: " + e.javaClass.simpleName)
            return
        }
        failed = false
        player = made
        startDucker(made)
    }

    private fun stopPlayer(reason: String) {
        val pl = player ?: return
        player = null
        ducker?.interrupt(); ducker = null
        try { pl.stop(reason) } catch (e: Exception) { }
    }

    /** Quiet while the speaker, a phone cast or the voice assistant has the sound (MusicLogic.duck); polled, the cheapest way. */
    private fun startDucker(pl: SendspinPlayer) {
        ducker = thread(isDaemon = true, name = "music-duck") {
            try {
                while (player === pl) {
                    pl.setDucked(MusicLogic.duck(AudioPlayer.state == AudioLogic.State.PLAYING, CastPlayer.state == "playing", EspServer.voiceBusy()))
                    Thread.sleep(DUCK_EVERY_MS)
                }
            } catch (e: InterruptedException) { }
        }
    }

    /** The scheme, host and port of the paired page address: Music Assistant often runs on the Home Assistant host. */
    private fun haBase(ctx: Context): String? = try {
        val u = java.net.URI(Kiosk.prefs(ctx).getString("url", "") ?: "")
        if (u.host.isNullOrEmpty()) null else u.scheme + "://" + u.host + (if (u.port > 0) ":" + u.port else "")
    } catch (e: Exception) { null }

    // ---------------- what the ESPHome server asks (EspServer) ----------------

    /** The player's id for `DeviceCapabilitiesResponse`, while it is on; "" otherwise. */
    fun clientId(): String = try { player?.clientId ?: "" } catch (e: Exception) { "" }

    /** The answer to `SendspinPairingTokenRequest` on a [link]: (status, token or null). The token is a credential: never log it. */
    fun pairingToken(link: EspLogic.Link): Pair<Int, String?> {
        val pl = player
        val status = MusicLogic.tokenStatus(link, on, pl != null, failed, pl?.pairingReady ?: false)
        if (status != MusicLogic.TOKEN_OK || pl == null) return status to null
        return try { status to pl.pairingToken() } catch (e: Exception) { MusicLogic.TOKEN_NOT_READY to null }
    }

    /** The `music` block of /status. */
    fun json(): String {
        val pl = player
        val st = pl?.status
        val view = MusicLogic.View(on, pl != null, failed, st?.phase?.name ?: "CLOSED", st?.paired ?: false)
        return MusicLogic.json(view, pl?.statusText() ?: (if (failed) "failed to start" else "off"), st?.serverName, pl?.volume ?: 0)
    }

    /**
     * The player's identity, pairings and volume, in the app's private storage (`sendspin.xml`, readable only by this app; keys as
     * base64, EspProto's, since Android 6 has no java.util.Base64). Not
     * sealed with the Android key store: the mirror's other secrets (its ESPHome key, its Home Assistant login) are kept the same way.
     */
    private class PrefsStore(ctx: Context) : SsStore {
        private val sp: SharedPreferences = ctx.applicationContext.getSharedPreferences("sendspin", Context.MODE_PRIVATE)
        @Volatile private var cached: SsIdentity? = null

        @Synchronized override fun identity(): SsIdentity {
            cached?.let { return it }
            val saved = sp.getString("identity", null)?.let { s -> EspProto.unbase64(s)?.takeIf { it.size == 32 }?.let { SsIdentity(it) } }
            val id = saved ?: SsIdentity.generate().also { sp.edit().putString("identity", EspProto.base64(it.privateKey)).commit() }
            cached = id
            return id
        }

        @Synchronized override fun pairingPsk(): ByteArray {
            sp.getString("pairing_psk", null)?.let { s -> EspProto.unbase64(s)?.takeIf { it.size == 32 }?.let { return it } }
            val psk = ByteArray(32).also { SecureRandom().nextBytes(it) }
            sp.edit().putString("pairing_psk", EspProto.base64(psk)).commit()
            return psk
        }

        @Synchronized override fun records(): List<SsPairingRecord> = SsStore.decodeRecords(sp.getString("records", null))
        @Synchronized override fun putRecord(r: SsPairingRecord, protectedServerIds: Set<String>) {
            sp.edit().putString("records", SsStore.encodeRecords(SsStore.merge(records(), r, protectedServerIds))).commit()
        }
        @Synchronized override fun removeRecord(serverId: String) {
            sp.edit().putString("records", SsStore.encodeRecords(records().filter { it.serverId != serverId })).commit()
        }
        @Synchronized override fun touchRecord(serverId: String, nowMs: Long) {
            sp.edit().putString("records", SsStore.encodeRecords(records().map { if (it.serverId == serverId) it.copy(lastUsedMs = nowMs) else it })).apply()
        }

        override var outputDelayMs: Int
            get() = sp.getInt("output_delay_ms", 0)
            set(v) { sp.edit().putInt("output_delay_ms", v.coerceIn(0, 5000)).apply() }
        override var volume: Int
            get() = sp.getInt("volume", 60)
            set(v) { sp.edit().putInt("volume", v.coerceIn(0, 100)).apply() }
        override var muted: Boolean
            get() = sp.getBoolean("muted", false)
            set(v) { sp.edit().putBoolean("muted", v).apply() }
        override var lastPlaybackServerId: String?
            get() = sp.getString("last_playback_server", null)
            set(v) { sp.edit().putString("last_playback_server", v).apply() }
    }
}
