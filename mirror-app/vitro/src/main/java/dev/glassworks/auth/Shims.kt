// Glass Panes shim (not from Glassworks): the few sign-in helpers Vitro uses, written to match Glassworks' core
// (auth/OAuth.kt `origin`, auth/HaThreadClient.kt `HaSocket` and `websocketUrl`). The rest of Glassworks' sign-in code is not needed:
// in the Mirror Kiosk app the mirror already has its Home Assistant address and login.
package dev.glassworks.auth

import java.net.URI

/** One websocket connection to Home Assistant, read on its own thread. */
interface HaSocket {
    fun send(text: String)
    /** The next text message, or null when the connection closed. */
    fun receive(): String?
    fun close()
}

object OAuth {
    /** "http://host:port" for a web address, or null for anything that is not http(s). */
    fun origin(url: String): String? = try {
        val u = URI(url.trim())
        val scheme = u.scheme?.lowercase()
        if ((scheme != "http" && scheme != "https") || u.host.isNullOrEmpty()) null
        else scheme + "://" + u.rawAuthority.substringAfterLast('@').lowercase()
    } catch (_: Exception) {
        null
    }
}

object HaThreadClient {
    fun websocketUrl(haBase: String): String? {
        val origin = OAuth.origin(haBase) ?: return null
        val u = URI(origin)
        val scheme = if (u.scheme == "https") "wss" else "ws"
        return "$scheme://${u.rawAuthority}/api/websocket"
    }
}

/** Named in Vitro's imports; the one-shot connection it stands for is not used by the engine. */
object WsHaSocket
