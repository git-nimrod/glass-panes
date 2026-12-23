package com.nimrod.mirrorkiosk.pane

import dev.glassworks.sendspin.WsClient
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlin.concurrent.thread

/**
 * The native pane's connection to Home Assistant, with the display's own login (the token the mirror already has): the display record,
 * the pane and its bindings over HTTP (the same /api/glass_panes/... addresses the player reads), and live states over the websocket,
 * subscribed only to the entities that matter (the display's pane select, its Someone there sensor, its update style, and the pane's own).
 * Runs on its own thread and reconnects by itself (2 s, 4 s ... 60 s). Callbacks come on that thread: the host moves them to the screen.
 */
class PaneClient(private val haBase: String, private val token: String, private val displayId: String, private val cb: Callbacks) {
    interface Callbacks {
        fun onPane(pane: Map<String, Any?>, bindings: Map<String, Any?>, display: Map<String, Any?>)
        fun onEntities(changed: List<String>)
        fun onProblem(why: String)
    }

    val stream = EntityStream()
    @Volatile private var running = false
    @Volatile private var ws: WsClient? = null
    private var nextId = 1
    // open subscribe_entities subscriptions and the entities they cover: a newly tracked entity gets its own, so Home Assistant does not
    // send every tracked state again (Glassworks, Dec 2026)
    private val subIds: MutableSet<Int> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Int, Boolean>())   // not newKeySet: API 24+
    private val subbed = HashSet<String>()
    @Volatile private var live = false
    private val waiting = java.util.concurrent.ConcurrentHashMap<Int, (Map<String, Any?>) -> Unit>()   // wsOnce: message id -> its handler
    private val tracked = LinkedHashSet<String>()
    @Volatile var display: Map<String, Any?> = emptyMap(); private set
    /** The bundled fonts as .ttf (PaneFonts); null when this Home Assistant has none (an older integration). */
    @Volatile var fonts: PaneFonts? = null; private set
    @Volatile private var paneId: String? = null
    // the select's pane_revision for the pane on screen (null until the select has been heard since it was loaded): it changes when
    // that pane or its bindings are saved in Home Assistant, and then the pane is loaded again without a switch
    @Volatile private var shownRev: String? = null
    private var bindingsDoc: Map<String, Any?> = emptyMap()
    @Volatile private var media: Pair<Long, Map<String, String>>? = null

    fun start() {
        if (running) return
        running = true
        thread(name = "pane-client", isDaemon = true) {
            var tries = 0
            while (running) {
                try { session(); tries = 0 } catch (e: Exception) { cb.onProblem(e.javaClass.simpleName + ": " + (e.message ?: "")) }
                if (!running) break
                if (pause(minOf(60_000L, 2_000L shl minOf(tries++, 5)))) tries = 0
            }
        }
    }

    // The wait between tries ends early when the network comes up ([networkUp]): on a cold boot Wi-Fi joins after ~2 minutes, and
    // the doubling wait (up to 64 s) used to leave the mirror on its loading screen for most of another minute after that.
    private val wake = Object()
    private var nudged = false
    private fun pause(ms: Long): Boolean = synchronized(wake) {
        if (!nudged) wake.wait(ms)
        val was = nudged; nudged = false; was
    }

    /** The network just came up: try Home Assistant again now instead of at the end of the current wait. */
    fun networkUp() = synchronized(wake) { nudged = true; wake.notifyAll() }

    fun stop() { running = false; try { ws?.close() } catch (e: Exception) { } }

    fun state(id: String): Map<String, Any?>? = synchronized(stream) { stream.state(id) }
    fun has(id: String): Boolean = synchronized(stream) { stream.has(id) }

    /** A signed link for an uploaded picture (the media list is read at most every 30 minutes). */
    fun mediaUrl(id: String): String? {
        val m = media
        val map = if (m != null && com.nimrod.mirrorkiosk.ClockFix.now() - m.first < 1_800_000 && m.second.containsKey(id)) m.second else try {
            getJson("/api/glass_panes/media").obj()["media"].list().map { it.obj() }
                .mapNotNull { r -> r.str("id")?.let { i -> r.str("url")?.let { u -> i to u } } }.toMap().also { media = com.nimrod.mirrorkiosk.ClockFix.now() to it }
        } catch (e: Exception) { return null }
        return map[id]?.let { absolute(it) }
    }

    fun absolute(path: String): String = if (path.startsWith("http")) path else haBase.trimEnd('/') + path

    /** Any JSON address of Home Assistant, with the display's login (the rss widget's feed). Throws on failure. */
    fun get(path: String): Any? = getJson(path)

    private fun getJson(path: String): Any? {
        val c = URL(absolute(path)).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 20_000
        c.setRequestProperty("Authorization", "Bearer $token")
        try {
            if (c.responseCode == 401) throw IllegalStateException("Home Assistant refused the display's login")
            if (c.responseCode !in 200..299) throw IllegalStateException("$path answered ${c.responseCode}")
            return Json.parse(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        } finally { c.disconnect() }
    }

    /** A calendar's events between two moments (data.js calendar): GET /api/calendars/<id>?start=&end= (ISO, UTC). Throws on failure. */
    fun calendar(id: String, startMs: Long, endMs: Long): List<Map<String, Any?>> {
        fun iso(ms: Long) = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        val q = "?start=" + java.net.URLEncoder.encode(iso(startMs), "UTF-8") + "&end=" + java.net.URLEncoder.encode(iso(endMs), "UTF-8")
        return getJson("/api/calendars/" + java.net.URLEncoder.encode(id, "UTF-8") + q).list().map { it.obj() }
    }

    /** Forecasts and to-do items in the shape of a service response (data.js service). Read over the websocket the way Home Assistant's
     *  own cards read them, so a read-only display login works. When that gives nothing (not connected yet, or a forecast type the
     *  entity lacks) the integration reads them (/api/glass_panes/forecast or /todo, 1.1.2): a read-only login may not call a service,
     *  and Home Assistant logs each refused call as a failed login (public issue #25). The service itself only for an older integration. */
    fun service(domain: String, name: String, data: Map<String, Any?>): Map<String, Any?>? {
        val e = data["entity_id"] as? String
        val read = when {
            e == null -> null
            domain == "weather" -> wsOnce(mapOf("type" to "weather/subscribe_forecast", "entity_id" to e, "forecast_type" to data["type"]), true) { m ->
                m["event"].obj()["forecast"]?.let { mapOf("forecast" to it) } }
            domain == "todo" -> wsOnce(mapOf("type" to "todo/item/list", "entity_id" to e), false) { m ->
                mapOf("items" to m["result"].obj()["items"].list().filter { data["status"] == null || it.obj()["status"] == data["status"] }) }
            else -> null
        }
        if (read != null && e != null) return mapOf("service_response" to mapOf(e to read))
        if (e != null && (domain == "weather" || domain == "todo")) {
            val path = "/api/glass_panes/" + (if (domain == "todo") "todo?status=" + (data["status"] ?: "needs_action") else "forecast?type=" + data["type"]) +
                "&entity_id=" + java.net.URLEncoder.encode(e, "UTF-8")
            val c = URL(absolute(path)).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.setRequestProperty("Authorization", "Bearer $token")
            try {
                val code = c.responseCode
                if (code in 200..299) return Json.parse(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }).obj()
                // only an integration without these addresses (older than 1.1.2) answers a plain 404; any other answer is final
                if (!ServiceRead.olderIntegration(code, c.contentType)) return null
            } catch (ex: Exception) { return null } finally { c.disconnect() }
        }
        return try {
            val c = URL(absolute("/api/services/$domain/$name?return_response")).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 20_000; c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Authorization", "Bearer $token"); c.setRequestProperty("Content-Type", "application/json")
            try {
                c.outputStream.use { it.write(Json.write(data).toByteArray(Charsets.UTF_8)) }
                if (c.responseCode !in 200..299) null else Json.parse(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }).obj()
            } finally { c.disconnect() }
        } catch (ex: Exception) { null }
    }

    /** One answer over the websocket (null if not connected, refused, or nothing in 15 s); a subscription ends after its first event. */
    private fun wsOnce(msg: Map<String, Any?>, subscription: Boolean, pick: (Map<String, Any?>) -> Map<String, Any?>?): Map<String, Any?>? {
        if (!live) return null
        val id = nextId++
        val latch = java.util.concurrent.CountDownLatch(1)
        var out: Map<String, Any?>? = null
        waiting[id] = fun(m: Map<String, Any?>) {
            if (m["success"] == false) { latch.countDown(); return }
            if (subscription && m.str("type") == "result") return             // "subscribed"; the forecast comes as the first event
            out = pick(m); latch.countDown()
        }
        try {
            send(Json.write(msg + ("id" to id)))
            latch.await(15, java.util.concurrent.TimeUnit.SECONDS)
        } finally {
            waiting.remove(id)
            if (subscription) try { send("""{"id":${nextId++},"type":"unsubscribe_events","subscription":$id}""") } catch (ex: Exception) { }
        }
        return out
    }

    /** Save one file from Home Assistant (a font) to [dest], through a temporary file so a cut download never looks complete. */
    fun download(path: String, dest: java.io.File) {
        val c = URL(absolute(path)).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 20_000
        try {
            if (c.responseCode !in 200..299) throw IllegalStateException("$path answered ${c.responseCode}")
            val part = java.io.File(dest.path + ".part")
            c.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
            if (!part.renameTo(dest)) throw IllegalStateException("could not keep $path")
        } finally { c.disconnect() }
    }

    /** Show [id] now, without waiting for the select: the mirror switched panes itself (a swipe, Gestures.switchPane). The select
     *  follows once Glass Panes hears of it, often before this load is done ([local]), so nothing is drawn twice. */
    fun showLocal(id: String) {
        if (id == paneId) { local.drop(); return }        // swiped away and straight back: the pane on its way is not wanted any more
        local.begin(id)
        thread(name = "pane-local", isDaemon = true) {
            var ok = false
            try { loadPane(id) { local.wanted(id) }; subscribe(); ok = true } catch (e: Exception) { cb.onProblem(e.javaClass.simpleName + ": " + (e.message ?: "")) }
            if (local.end(id)) {                          // the select named this pane meanwhile, and was left to this load
                if (ok) shownRev = selectState()?.get("attributes").obj().str("pane_revision")
                else try { ws?.close() } catch (e: Exception) { }      // not loaded: connect again, which loads the select's pane
            }
        }
    }

    private val local = LocalSwitch()

    /** The display's pane select as last heard (its state and its options), or null before the first answer. */
    fun selectState(): Map<String, Any?>? = display.str("entity_id")?.let { state(it) }

    /** [still]: asked once the pane is here; false = a newer swipe replaced it, so it is not shown. */
    private fun loadPane(id: String, still: () -> Boolean = { true }) {
        val pane = getJson("/api/glass_panes/panes/" + java.net.URLEncoder.encode(id, "UTF-8")).obj()
        bindingsDoc = (try { getJson("/api/glass_panes/bindings") } catch (e: Exception) { null }).obj().ifEmpty { bindingsDoc }
        if (!still()) return
        paneId = id
        shownRev = null
        val forPane = bindingsDoc["bindings"].obj()[id].obj()
        synchronized(tracked) {
            listOfNotNull(display.str("entity_id"), display["entities"].obj().str("someone_there"), display["entities"].obj().str("update_style"))
                .forEach { tracked.add(it) }
            collect(forPane) { tracked.add(it) }
        }
        cb.onPane(pane, forPane, display)
    }

    /** Every entity id a pane's bindings name (a slot holds an id, a list of ids, or {entity: id} objects). */
    private fun collect(v: Any?, add: (String) -> Unit) {
        when (v) {
            is String -> if (v.contains('.') && !v.contains(' ')) add(v)
            is List<*> -> v.forEach { collect(it, add) }
            is Map<*, *> -> v.values.forEach { collect(it, add) }
        }
    }

    private fun send(text: String) { ws?.sendText(text) }

    /** Also follow these entities live (a light group's members, found only once the group's state is in). */
    fun track(ids: Collection<String>) {
        val added = synchronized(tracked) { ids.filter { tracked.add(it) } }
        if (added.isNotEmpty()) thread(name = "pane-track", isDaemon = true) { try { subscribe() } catch (e: Exception) { } }
    }

    @Synchronized private fun subscribe() {
        val ids = synchronized(tracked) { tracked.filter { it !in subbed } }
        if (ids.isEmpty()) return                     // an empty list would mean every entity in the house
        val id = nextId++
        subIds.add(id); subbed.addAll(ids)
        send("""{"id":$id,"type":"subscribe_entities","entity_ids":[${ids.joinToString(",") { "\"" + it.replace("\"", "") + "\"" }}]}""")
    }

    private fun session() {
        // a new connection may follow a Home Assistant restart, which changes the key that signs media links: ask for new ones (#25)
        media = null
        if (fonts == null) fonts = try { PaneFonts(getJson("/glass_panes/player/fonts/native/native.json").obj()) } catch (e: Exception) { null }
        display = getJson("/api/glass_panes/displays/" + java.net.URLEncoder.encode(displayId, "UTF-8")).obj()
        // a pane swiped to while Home Assistant was away stays on screen until it has been reported (Gestures.pending)
        loadPane(com.nimrod.mirrorkiosk.Gestures.pending ?: display.str("pane") ?: throw IllegalStateException("the display has no pane"))
        val u = URI(haBase)
        val wsUrl = (if (u.scheme == "https") "wss" else "ws") + "://" + u.rawAuthority + "/api/websocket"
        val sock = WsClient.connect(wsUrl, 10_000, 75_000)
        ws = sock
        nextId = 1
        synchronized(this) { subIds.clear(); subbed.clear() }
        synchronized(stream) { stream.clear() }
        val pinger = thread(name = "pane-ping", isDaemon = true) {
            try { while (running && ws === sock) { Thread.sleep(30_000); send("""{"id":${nextId++},"type":"ping"}""") } } catch (e: Exception) { }
        }
        try {
            while (running) {
                val msg = sock.receive() ?: break
                if (!msg.text) continue
                val m = Json.parse(msg.data.toString(Charsets.UTF_8)).obj()
                waiting[(m.num("id") ?: -1.0).toInt()]?.invoke(m)
                when (m.str("type")) {
                    "auth_required" -> send("""{"type":"auth","access_token":"${token.replace("\"", "")}"}""")
                    "auth_ok" -> { live = true; subscribe() }
                    "auth_invalid" -> throw IllegalStateException("Home Assistant refused the display's login")
                    "event" -> if ((m.num("id") ?: -1.0).toInt() in subIds) {
                        val changed = synchronized(stream) { stream.apply(m["event"].obj()) }
                        val select = display.str("entity_id")
                        if (select != null && select in changed) {
                            val st = state(select)
                            val want = st?.get("state") as? String
                            val rev = st?.get("attributes").obj().str("pane_revision")
                            // while a swipe is still being reported, the select's older value must not take the pane back
                            if (want != null && com.nimrod.mirrorkiosk.Gestures.pending == null && !local.hears(want)) {
                                if (PaneRevision.reload(want, paneId, rev, shownRev)) { loadPane(want); subscribe() }
                                if (want == paneId) shownRev = rev
                            }
                        }
                        cb.onEntities(changed)
                    }
                }
            }
        } finally {
            live = false
            waiting.values.toList().forEach { it(mapOf("success" to false)) }
            ws = null
            try { sock.close() } catch (e: Exception) { }
            pinger.interrupt()
        }
    }
}

/** PaneClient.service's choice, pure for tests: an answer that means the integration has no /forecast or /todo address yet. Home
 *  Assistant answers an unknown address with a plain-text 404; the integration's own "no such entity" 404 is JSON. */
internal object ServiceRead {
    fun olderIntegration(code: Int, contentType: String?): Boolean = code == 404 && contentType?.contains("json") != true
}
