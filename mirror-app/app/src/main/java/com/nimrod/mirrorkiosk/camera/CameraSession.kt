package com.nimrod.mirrorkiosk.camera

import com.nimrod.mirrorkiosk.pane.Json
import com.nimrod.mirrorkiosk.pane.obj
import com.nimrod.mirrorkiosk.pane.str
import dev.glassworks.sendspin.WsClient
import java.net.URI
import kotlin.concurrent.thread

/**
 * Asks Home Assistant for a camera's live stream, with the mirror's own login, over its websocket: camera/capabilities (which
 * streams the camera offers), then camera/stream with format "hls" (the address of an HLS playlist, a few seconds behind live;
 * Home Assistant keeps the stream going while it is being read). The picture itself is played by CameraView (Android's ExoPlayer).
 *
 * Why HLS and not WebRTC: the app's browser engine (GeckoView) carries its own copy of Google's WebRTC Java classes, so a second
 * WebRTC library cannot be packed into the same app (Nov 27, 2026). A camera that offers only WebRTC (a Wyze camera through the
 * wyzeapi integration) gets "web": the page plays it in its own WebRTC instead.
 *
 * [onState] gets "url <address>", or "failed <problem> <why>" (problem off | offline | error | web), from its own thread, once.
 */
class CameraSession(
    private val haBase: String,
    private val token: String,
    val entity: String,
    private val onState: (String) -> Unit,
) {
    @Volatile private var stopped = false
    @Volatile private var sock: WsClient? = null
    @Volatile private var done = false

    fun start() { thread(name = "camera-ws", isDaemon = true) { run() } }

    fun stop() {
        stopped = true
        val s = sock; sock = null
        if (s != null) thread(name = "camera-close", isDaemon = true) { try { s.close() } catch (e: Exception) { } }
    }

    private fun finish(state: String) {
        if (done || stopped) return
        done = true
        onState(state)
        stop()
    }

    private fun run() {
        val u = try { URI(haBase) } catch (e: Exception) { finish("failed error no Home Assistant address"); return }
        val wsUrl = (if (u.scheme == "https") "wss" else "ws") + "://" + u.rawAuthority + "/api/websocket"
        val s = try { WsClient.connect(wsUrl, 10_000, 30_000) } catch (e: Exception) { finish("failed offline cannot reach Home Assistant"); return }
        if (stopped) { try { s.close() } catch (e: Exception) { }; return }
        sock = s
        try {
            while (!stopped && !done) {
                val msg = s.receive() ?: break
                if (!msg.text) continue
                val m = Json.parse(msg.data.toString(Charsets.UTF_8)).obj()
                when (m.str("type")) {
                    "auth_required" -> s.sendText(CameraLogic.authMsg(token))
                    "auth_ok" -> s.sendText(CameraLogic.capabilitiesMsg(1, entity))
                    "auth_invalid" -> finish("failed error Home Assistant refused the mirror's login")
                    "result" -> when (val step = CameraLogic.streamStep(m)) {
                        is CameraLogic.Step.AskHls -> s.sendText(CameraLogic.streamMsg(2, entity))
                        is CameraLogic.Step.Play -> finish("url " + (if (step.url.startsWith("http")) step.url else haBase.trimEnd('/') + step.url))
                        is CameraLogic.Step.Failed -> finish("failed " + step.problem + " " + step.why)
                        null -> {}
                    }
                }
            }
            if (!stopped && !done) finish("failed offline Home Assistant closed the connection")
        } catch (e: Exception) {
            if (!stopped && !done) finish("failed offline lost the connection to Home Assistant")
        }
    }
}
