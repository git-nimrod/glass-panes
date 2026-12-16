package com.nimrod.mirrorkiosk

import java.net.URI

/** Pure Kotlin (no Android), so it is tested on its own in src/test. */
object Origins {
    private val HOST_DOTS = Regex("^([A-Za-z][A-Za-z0-9+.-]*://)([^/?#:\\[\\]@]*?)\\.+(?=[:/?#]|$)")

    /** The same address with any dot at the end of its host taken off ("http://10.0.0.5.:8123/x" -> "http://10.0.0.5:8123/x").
     *  An IP with a dot after it is no longer an IP to Android: it goes to DNS, which can't find it, and the mirror never loads
     *  its page (Discord, Dec 11: a Gen 1 stuck on the logo with "Unable to resolve host "<ip>."" in its log). */
    fun withoutHostDot(url: String): String = HOST_DOTS.replace(url) { it.groupValues[1] + it.groupValues[2] }

    /** "http://host:port" (lower case, the scheme's usual port filled in), or null for anything that is not http(s) or does not parse. */
    fun of(url: String): String? = try {
        val u = URI(url)
        val scheme = u.scheme?.lowercase()
        val host = u.host?.lowercase()
        if ((scheme == "http" || scheme == "https") && !host.isNullOrEmpty()) {
            val port = if (u.port != -1) u.port else if (scheme == "https") 443 else 80
            "$scheme://$host:$port"
        } else null
    } catch (e: Exception) { null }

    /** Same scheme, host and port. Two addresses that do not parse are never the same. */
    fun same(a: String, b: String): Boolean {
        val oa = of(a) ?: return false
        return oa == of(b)
    }

    /** Calls the page on the mirror may make without the key even when it sends no Origin (an older player calls some with mode
     *  no-cors, which sends none). Only harmless ones: a page from some other site, shown in a frame on the mirror, reaches no more. */
    private val OPEN_ON_THE_MIRROR = setOf("/alive", "/status", "/sign", "/light", "/video/stop")

    /** A request from the mirror itself (127.0.0.1) skips the key only from the player's own page ([origin] == [pageOrigin]) or for
     *  the harmless calls above. Anything else on the mirror (a dashboard's iframe card from another site) needs the key like the network. */
    fun localNeedsKey(path: String, origin: String, pageOrigin: String): Boolean =
        !(origin.isNotEmpty() && origin == pageOrigin) && path !in OPEN_ON_THE_MIRROR && !path.startsWith("/brightness/")

    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val IPV6 = Regex("^[0-9a-f:.]+(%[0-9a-z]+)?$")
    private val HOME_SUFFIXES = listOf(".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain")

    /** The name in a Host header, lower case, without the port, the brackets of an IPv6 address or a dot at the end. */
    fun hostName(header: String): String {
        val h = header.trim().lowercase()
        if (h.startsWith("[")) return if (h.contains("]")) h.substring(1, h.indexOf(']')) else ""
        return (if (h.count { it == ':' } == 1) h.substringBefore(':') else h).trimEnd('.')
    }

    /** The Host a caller used must be an IP address, localhost, or a home-network name (one word, or .local, .lan, .home, .home.arpa,
     *  .internal, .localdomain). A web page that points its own name at the mirror (DNS rebinding) sends that name and is refused.
     *  No Host at all (HTTP/1.0, a script) is fine: browsers always send one. Same rule as the Linux kiosk (access.py). */
    fun hostOk(header: String): Boolean {
        if (header.isBlank()) return true
        val name = hostName(header)
        if (name.isEmpty()) return false
        if (IPV4.matches(name) || (name.contains(':') && IPV6.matches(name))) return true
        if (name == "localhost" || !name.contains('.')) return true
        return HOME_SUFFIXES.any { name.endsWith(it) }
    }
}
