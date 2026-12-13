// Glass Panes shim (not from Glassworks): the few sign-in helpers Vitro uses, written to match Glassworks' core
// (auth/OAuth.kt `origin`, auth/HaThreadClient.kt `HaSocket` and `websocketUrl`). The rest of Glassworks' sign-in code is not needed:
// in the Mirror Kiosk app the mirror already has its Home Assistant address and login.
package dev.glassworks.auth

import java.net.URI
import java.util.Locale

/** One websocket connection to Home Assistant, read on its own thread. */
interface HaSocket {
    fun send(text: String)
    /** The next text message, or null when the connection closed. */
    fun receive(): String?
    fun close()
}

object OAuth {
    /** "scheme://host[:port]" for a web address (the default port left out, the host lower-cased), or null for anything not http(s). */
    fun origin(url: String): String? = try {
        val u = URI(url.trim())
        val scheme = u.scheme?.lowercase(Locale.ROOT)
        val host = u.host?.lowercase(Locale.ROOT)
        if ((scheme != "http" && scheme != "https") || host.isNullOrEmpty()) null
        else {
            val defaultPort = if (scheme == "http") 80 else 443
            val port = u.port
            if (port == -1 || port == defaultPort) "$scheme://$host" else "$scheme://$host:$port"
        }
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

/**
 * Glassworks' own panel sign-in, which Vitro's `HaToken.panel()` reads for Glassworks' engine switching (`VitroEngine`, not built here).
 * The Mirror Kiosk app hands Vitro the mirror's own login itself (`PaneDashboard`), so nothing here asks this for a token; if
 * something ever did, it gets a plain "not signed in" instead of a token from somewhere else.
 */
object HaAuth {
    sealed class Access {
        data class Ok(val accessToken: String, val expiresIn: Long, val signIn: Long = 0L) : Access() {
            override fun toString() = "Ok(expiresIn=$expiresIn, signIn=$signIn)"
        }
        data class Failed(val reason: String, val signedOut: Boolean) : Access()
    }

    /** The Home Assistant a panel sign-in is for: none in this app. */
    val signedInBase: String? get() = null

    fun accessToken(force: Boolean, done: (Access) -> Unit) = done(Access.Failed(reason = "no panel sign-in in the Mirror Kiosk app", signedOut = true))
}
