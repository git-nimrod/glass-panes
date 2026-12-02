package com.nimrod.mirrorkiosk

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * The FCast receiver (protocol v3, see CastLogic): phone apps that speak FCast (Grayjay, FUTO's FCast sender) find the mirror on the
 * home network (mDNS `_fcast._tcp`, named after the display) and send it a link to play; CastPlayer plays it full screen.
 *
 * OFF until switched on (setting "fcast", GET /cast/fcast?on=1, Home Assistant's "Casting from phones" switch): an open casting port
 * lets anyone on the Wi-Fi put a video on the mirror, so it stays off until you switch it on. Up to 4 senders at once; a sender that says nothing
 * for 2 minutes is dropped (it pings to stay).
 */
object CastServer {
    private const val MAX_SENDERS = 4
    private const val IDLE_MS = 120_000
    private var server: ServerSocket? = null
    private val conns = CopyOnWriteArrayList<Conn>()
    private var nsd: NsdManager? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var lastSent = ""

    fun enabled(ctx: Context? = Kiosk.activity): Boolean = ctx != null && Kiosk.prefs(ctx).getBoolean("fcast", false)
    fun senders(): Int = conns.size

    /** Switch casting from phones on or off (remembered), and start or stop the receiver to match. */
    fun set(ctx: Context, on: Boolean) {
        Kiosk.prefs(ctx).edit().putBoolean("fcast", on).apply()
        Kiosk.log("settings", "casting from phones " + if (on) "on" else "off")
        if (on) start(ctx) else stop()
    }

    /** At app start, and whenever it is switched on. */
    @Synchronized fun start(ctx: Context) {
        if (!enabled(ctx) || server != null) return
        CastPlayer.onChange = { Kiosk.main.removeCallbacks(sendUpdate); Kiosk.main.post(sendUpdate) }
        val s = try { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(CastLogic.PORT)) } } catch (e: Exception) {
            Kiosk.log("cast", "could not open port ${CastLogic.PORT} (" + e.javaClass.simpleName + ")"); return
        }
        server = s
        thread(name = "fcast-accept", isDaemon = true) {
            while (!s.isClosed) {
                val sock = try { s.accept() } catch (e: Exception) { break }
                if (conns.size >= MAX_SENDERS) { try { sock.close() } catch (e: Exception) { }; continue }
                val c = Conn(sock)
                conns.add(c)
                thread(name = "fcast-sender", isDaemon = true) { c.run() }
            }
        }
        announce(ctx)
        Kiosk.log("cast", "casting from phones is on (FCast, port ${CastLogic.PORT})")
    }

    @Synchronized fun stop() {
        try { server?.close() } catch (e: Exception) { }
        server = null
        conns.forEach { it.close() }
        conns.clear()
        try { registration?.let { nsd?.unregisterService(it) } } catch (e: Exception) { }
        registration = null
    }

    /** Announce `_fcast._tcp` on the home network under the display's name, so senders list it. */
    private fun announce(ctx: Context) {
        val name = displayName(ctx)
        val info = NsdServiceInfo().apply { serviceName = name; serviceType = CastLogic.SERVICE_TYPE; port = CastLogic.PORT }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { Kiosk.log("cast", "announced on the network") }
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) { Kiosk.log("cast", "could not announce on the network ($code)") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        try {
            val m = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
            nsd = m; registration = listener
            m.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) { Kiosk.log("cast", "could not announce on the network (" + e.javaClass.simpleName + ")") }
    }

    /** "Glass Panes <display>" from the page address (?display=), else "Glass Panes mirror". */
    fun displayName(ctx: Context): String {
        val url = Kiosk.prefs(ctx).getString("url", "") ?: ""
        val d = com.nimrod.mirrorkiosk.pane.NativePaneHost.displayOf(url)?.replace('_', ' ')
        return ("Lemon Glass Panes " + (d ?: "mirror")).take(60)
    }

    /** Tell every sender where playback is (on a change, and once a second while something plays). */
    private val sendUpdate = Runnable {
        val now = System.currentTimeMillis()
        val body = CastLogic.playbackUpdate(now, CastLogic.stateNumber(CastPlayer.state), CastPlayer.positionS(), CastPlayer.durationS(), CastPlayer.speed)
        val key = body.substringAfter(",")
        if (key == lastSent && CastPlayer.state != "playing") return@Runnable
        lastSent = key
        conns.forEach { it.send(CastLogic.PLAYBACK_UPDATE, body) }
    }

    /** Something failed while playing: the senders hear why. */
    fun error(why: String) { conns.forEach { it.send(CastLogic.PLAYBACK_ERROR, CastLogic.errorBody(why)) } }

    private class Conn(val sock: Socket) {
        private val out: OutputStream = sock.getOutputStream()
        private val lock = Any()

        fun send(opcode: Int, body: String? = null) {
            try { synchronized(lock) { out.write(CastLogic.encode(opcode, body)); out.flush() } } catch (e: Exception) { close() }
        }

        fun close() {
            try { sock.close() } catch (e: Exception) { }
            conns.remove(this)
        }

        fun run() {
            try {
                sock.soTimeout = IDLE_MS
                sock.tcpNoDelay = true
                val input = BufferedInputStream(sock.getInputStream())
                val ctx = Kiosk.activity
                send(CastLogic.VERSION_MSG, CastLogic.versionBody())
                Kiosk.log("cast", "a sender connected")                       // never its address
                while (true) {
                    val p = CastLogic.read(input) ?: break
                    handle(p, ctx)
                }
            } catch (e: Exception) {
                // a broken packet, a timeout, or the sender went away: just drop it
            } finally { close() }
        }

        private fun handle(p: CastLogic.Packet, ctx: Context?) {
            when (p.opcode) {
                CastLogic.VERSION_MSG -> {
                    // v3 and above exchange Initial once the versions are known
                    send(CastLogic.INITIAL, CastLogic.initialBody(ctx?.let { displayName(it) } ?: "Lemon Glass Panes", Kiosk.versionName(ctx ?: return)))
                }
                CastLogic.INITIAL -> {}
                CastLogic.PING -> send(CastLogic.PONG)
                CastLogic.PONG -> {}
                CastLogic.PLAY -> {
                    val (play, problem) = CastLogic.parsePlay(p.body)
                    if (play == null) { send(CastLogic.PLAYBACK_ERROR, CastLogic.errorBody(problem ?: "can't play that")); return }
                    Kiosk.main.post { CastPlayer.play(play, "fcast") }
                }
                CastLogic.PAUSE -> Kiosk.main.post { CastPlayer.pause() }
                CastLogic.RESUME -> Kiosk.main.post { CastPlayer.resume() }
                CastLogic.STOP -> Kiosk.main.post { CastPlayer.stop() }
                CastLogic.SEEK -> CastLogic.parseSeek(p.body)?.let { s -> Kiosk.main.post { CastPlayer.seek(s) } }
                CastLogic.SET_VOLUME -> CastLogic.parseVolume(p.body)?.let { v ->
                    Kiosk.main.post { CastPlayer.changeVolume(v) }
                    send(CastLogic.VOLUME_UPDATE, CastLogic.volumeUpdate(System.currentTimeMillis(), v))
                }
                CastLogic.SET_SPEED -> CastLogic.parseSpeed(p.body)?.let { s -> Kiosk.main.post { CastPlayer.changeSpeed(s) } }
                else -> {}                                                    // playlists, events: not offered
            }
        }
    }
}
