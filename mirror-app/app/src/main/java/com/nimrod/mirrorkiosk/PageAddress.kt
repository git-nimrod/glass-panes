package com.nimrod.mirrorkiosk

import java.net.URI

/**
 * The Home Assistant address inside the mirror's saved page address, and moving the page to a new one when Home Assistant's address
 * changes (a router restart gave it a new IP, Dec 15, 2026: the mirror kept trying the old one and sat on the loading screen).
 *
 * Only the scheme, host and port may change: the path and the query (which display this mirror is) stay as they were paired, so a
 * caller can never point the mirror at another page. Home Assistant sends its new address over the keyed control link
 * (GET /page/address?origin=...) and the mirror only takes it after loading the page from it worked (ControlService).
 *
 * Pure Kotlin (no Android), so it is tested on its own in src/test.
 */
object PageAddress {
    /** How long the page must have failed before the loading screen names the address it can't reach. */
    const val CANT_REACH_AFTER_S = 60L

    private val ORIGIN = Regex("^(https?)://([A-Za-z0-9.\\-]{1,253}|\\[[0-9A-Fa-f:.]{2,45}\\])(?::([0-9]{1,5}))?$", RegexOption.IGNORE_CASE)

    /** "http://192.0.2.5:8123" from a page address (the port only when it is written), or "" when there is none or it does not parse. */
    fun origin(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            val u = URI(url)
            val scheme = u.scheme?.lowercase() ?: return ""
            val host = u.host ?: return ""
            if (scheme != "http" && scheme != "https") return ""
            "$scheme://$host" + (if (u.port > 0) ":" + u.port else "")
        } catch (e: Exception) { "" }
    }

    /** "192.0.2.5:8123": what the loading screen names. */
    fun hostPort(url: String?): String = origin(url).substringAfter("://")

    /**
     * The saved page address with [newOrigin] in place of its scheme, host and port. Returns (new address, null) or (null, reason).
     * [newOrigin] must be just `http(s)://host[:port]` (a trailing slash and a dot after the host are taken off).
     */
    fun withOrigin(saved: String, newOrigin: String): Pair<String?, String?> {
        val oldOrigin = origin(saved)
        if (oldOrigin.isEmpty()) return null to "this mirror has no page address yet: pair it first"
        val given = Origins.withoutHostDot(newOrigin.trim().trimEnd('/'))
        val m = ORIGIN.matchEntire(given) ?: return null to "the address must be just http(s)://host:port"
        val port = m.groupValues[3]
        if (port.isNotEmpty() && (port.toInt() < 1 || port.toInt() > 65535)) return null to "the port must be 1 to 65535"
        val clean = m.groupValues[1].lowercase() + "://" + m.groupValues[2] + (if (port.isNotEmpty()) ":$port" else "")
        if (Origins.same(clean + "/", saved)) return null to "the mirror already uses that address"
        val rest = try {
            val u = URI(saved)
            (u.rawPath ?: "") + (if (u.rawQuery != null) "?" + u.rawQuery else "")
        } catch (e: Exception) { return null to "the saved page address does not parse" }
        val next = clean + rest
        if (!PairLogic.isPlayerAddress(next)) return null to "the new page address is not a Lemon Glass Panes player address"
        return next to null
    }

    /** The loading screen's line once the page has failed for a while: "Can't reach Home Assistant at 192.0.2.5:8123 · 3 min". */
    fun cantReachLine(hostPort: String, seconds: Long): String {
        val time = if (seconds < 120) "$seconds s" else "${seconds / 60} min"
        return (if (hostPort.isEmpty()) "Can't reach Home Assistant" else "Can't reach Home Assistant at $hostPort") + " · " + time
    }
}
