package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.View
import dev.glassworks.engine.vitro.ui.MdiIcons
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * flights.js drawn natively: the planes over home from FlightRadar24 or Flights Above sensors, as the nearest plane's card, a round
 * radar scope or an airport board. Reading the sensors, the merging and the words are the player's, ported exactly and checked
 * against it in pane/flights.cases.json.
 */
object PaneFlights {
    private const val KM_PER_NM = 1.852
    private const val RAD = Math.PI / 180

    private fun num(v: Any?): Double? = when (v) {
        null -> null; is Double -> v; is Boolean -> if (v) 1.0 else 0.0
        is String -> if (v.isEmpty()) null else v.trim().let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() }
        else -> null
    }

    /** flights.js bearingTo: compass bearing (degrees) and distance (km). */
    fun bearingTo(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Pair<Double, Double> {
        val p1 = lat1 * RAD; val p2 = lat2 * RAD; val dl = (lon2 - lon1) * RAD
        val y = Math.sin(dl) * Math.cos(p2); val x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl)
        val a = Math.pow(Math.sin((p2 - p1) / 2), 2.0) + Math.cos(p1) * Math.cos(p2) * Math.pow(Math.sin(dl / 2), 2.0)
        return ((Math.atan2(y, x) / RAD + 360) % 360) to 6371 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
    }

    data class Data(val home: Pair<Double, Double>?, val radiusKm: Double?, val planes: List<Map<String, Any?>>)

    /** flights.js planesFrom: every plane the sensors know, merged by call sign, nearest first, the ones on the ground left out. */
    fun planesFrom(states: List<Map<String, Any?>?>): Data {
        val byId = LinkedHashMap<String, MutableMap<String, Any?>>()
        var home: Pair<Double, Double>? = null; var radius: Double? = null
        fun add(p: Map<String, Any?>) {
            val id = (listOf(p["callsign"], p["flight"], p["id"]).firstOrNull { it != null && it != "" && it != false && it != 0.0 }?.let { jsString(it) } ?: "").trim().uppercase()
            if (id.isEmpty()) return
            val merged = LinkedHashMap(byId[id] ?: emptyMap<String, Any?>())
            for ((k, v) in p) if (v != null && v != "") merged[k] = v
            merged["id"] = id
            byId[id] = merged
        }
        for (s in states) {
            val st = s?.get("state")?.let { jsString(it) }
            if (s == null || st == null || st in setOf("unknown", "unavailable", "")) continue
            val a = s["attributes"] as? Map<*, *> ?: continue
            @Suppress("UNCHECKED_CAST") val at = a as Map<String, Any?>
            if (num(at["latitude"]) != null && num(at["longitude"]) != null && at["radar"] is List<*>) {
                home = num(at["latitude"])!! to num(at["longitude"])!!; radius = num(at["radius_km"])
            }
            val bounds = (at["bounds"] as? String)?.split(",") ?: (at["bounds"] as? List<*>)
            if (bounds != null && bounds.size == 4 && home == null) {
                val v = bounds.map { num(it) }
                if (v.all { it != null }) { home = (v[0]!! + v[1]!!) / 2 to (v[2]!! + v[3]!!) / 2; radius = Math.abs(v[0]!! - v[1]!!) * 111 / 2 }
            }
            (at["flights"] as? List<*>)?.forEach { fl ->
                val f = (fl as? Map<*, *>)?.let { @Suppress("UNCHECKED_CAST") (it as Map<String, Any?>) } ?: return@forEach
                if (f.containsKey("flight_number") || f.containsKey("airport_origin_code_iata") || f.containsKey("aircraft_model")) {
                    add(mapOf("callsign" to f["callsign"], "flight" to f["flight_number"], "airline" to (f["airline_short"]?.takeIf { it != "" } ?: f["airline"]),
                        "from" to f["airport_origin_code_iata"], "to" to f["airport_destination_code_iata"], "fromCity" to f["airport_origin_city"], "toCity" to f["airport_destination_city"],
                        "alt" to num(f["altitude"]), "speed" to num(f["ground_speed"]), "heading" to num(f["heading"]), "km" to num(f["distance"]), "aircraft" to f["aircraft_model"],
                        "photo" to f["aircraft_photo_small"], "lat" to num(f["latitude"]), "lon" to num(f["longitude"]), "ground" to (f["on_ground"] == 1.0 || f["on_ground"] == true)))
                } else add(mapOf("callsign" to f["callsign"], "from" to f["origin"], "to" to f["destination"], "km" to num(f["distance_km"])))
            }
            (at["radar"] as? List<*>)?.forEach { rr ->
                val r = (rr as? Map<*, *>) ?: return@forEach
                add(mapOf("callsign" to r["callsign"], "km" to num(r["distance_km"]), "bearing" to num(r["bearing"]), "heading" to num(r["heading"]), "alt" to num(r["altitude_ft"])))
            }
            if (at["in_range"] == true && st != "unknown") {
                add(mapOf("callsign" to st, "from" to (at["origin_iata"]?.takeIf { it != "" } ?: at["origin_icao"]), "to" to (at["destination_iata"]?.takeIf { it != "" } ?: at["destination_icao"]),
                    "fromCity" to at["origin_name"], "toCity" to at["destination_name"], "alt" to num(at["altitude_ft"]),
                    "speed" to num(at["ground_speed_kmh"])?.let { Math.floor(it / KM_PER_NM + 0.5) }, "heading" to num(at["heading"]), "km" to num(at["distance_km"]),
                    "aircraft" to at["aircraft_type"], "lat" to num(at["latitude"]), "lon" to num(at["longitude"])))
            }
        }
        val planes = byId.values.toList()
        home?.let { h ->
            for (p in planes) {
                val lat = p["lat"] as? Double; val lon = p["lon"] as? Double
                if (lat != null && lon != null) {
                    val (b, km) = bearingTo(h.first, h.second, lat, lon)
                    if (p["bearing"] == null) p["bearing"] = b
                    if (p["km"] == null) p["km"] = km
                }
            }
        }
        return Data(home, radius, planes.sortedBy { (it["km"] as? Double) ?: 1e9 }.filter { it["ground"] != true })
    }

    /** flights.js aircraftName: "Boeing 777-36N(ER)" -> "Boeing 777". */
    fun aircraftName(model: Any?) = (model as? String ?: "").replace(Regex("\\s*\\(.*?\\)\\s*$"), "").replace(Regex("-[0-9A-Z]{2,4}$"), "").trim()
    fun ft(v: Double?): String = if (v == null) "" else "%,d ft".format(java.util.Locale.US, (Math.floor(v / 100 + 0.5) * 100).toLong())
    fun speedText(kt: Double?, units: String?) = if (kt == null || kt == 0.0) "" else if (units == "mi") "${Math.floor(kt * 1.15078 + 0.5).toLong()} mph" else "${Math.floor(kt * 1.852 + 0.5).toLong()} km/h"
    private fun s(p: Map<String, Any?>, k: String) = (p[k] as? String)?.takeIf { it.isNotEmpty() }
    fun route(p: Map<String, Any?>): String {
        val a = s(p, "fromCity") ?: s(p, "from"); val b = s(p, "toCity") ?: s(p, "to")
        return if (a != null && b != null) "$a → $b" else if (s(p, "from") != null && s(p, "to") != null) s(p, "from") + " → " + s(p, "to") else ""
    }
    private fun fixed(v: Double, f: Int) = BigDecimal(v).setScale(f, RoundingMode.HALF_UP).toPlainString()
    fun dist(km: Double?, units: String?) = if (km == null) "" else if (units == "mi") fixed(km / 1.609, if (km < 16) 1 else 0) + " mi" else fixed(km, if (km < 10) 1 else 0) + " km"
    /** flights.js featured: the nearest plane, or one almost as near whose route is known. */
    fun featured(planes: List<Map<String, Any?>>): Map<String, Any?>? {
        val near = planes.firstOrNull() ?: return null
        if (route(near).isNotEmpty()) return near
        val within = ((near["km"] as? Double) ?: 0.0) * 2 + 3
        return planes.firstOrNull { route(it).isNotEmpty() && ((it["km"] as? Double) ?: 1e9) <= within } ?: near
    }

    private const val PLANE = "M12 2c.8 0 1.3.7 1.3 1.6v5.6l7.7 4.4v2l-7.7-2.3v4.8l2.2 1.6v1.6L12 20.4l-3.5.9v-1.6l2.2-1.6v-4.8L3 15.6v-2l7.7-4.4V3.6C10.7 2.7 11.2 2 12 2z"
    private val planePath: Path by lazy { MdiIcons.parseSvgPath(PLANE, Path.FillType.WINDING) }

    class Canvasy(ctx: Context) : View(ctx) {
        var draw: ((Canvas) -> Unit)? = null
        override fun onDraw(c: Canvas) { draw?.invoke(c) }
    }

    class Flights(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, Canvasy(ctx), host) {
        private val v = view as Canvasy
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun render(now: Long, zone: String?) {
            val ids = (host.slotValue(id, "entities") as? List<*>)?.mapNotNull { it as? String } ?: listOfNotNull(host.slotValue(id, "entities") as? String)
            if (ids.any { !host.io.hasState(it) }) return
            val data = planesFrom(ids.map { host.io.state(it) })
            redrawIf(listOf(data, style, tokens, opts).toString()) {
                val o = opts
                v.draw = when {
                    ids.isEmpty() -> null
                    data.planes.isEmpty() -> { c -> line(c, if (o.containsKey("empty_text")) (o.str("empty_text") ?: "") else "No planes nearby right now", 0f, S, S * lh, color("dim"), 1f) }
                    o.str("look") == "radar" -> { c -> radar(c, data) }
                    o.str("look") == "board" -> { c -> board(c, data) }
                    else -> { c -> overhead(c, data) }
                }
                v.invalidate()
            }
        }

        private fun face(weight: Double? = null) = host.typefaceFor(if (weight != null) style + ("weight" to weight) else style).first
        private fun line(c: Canvas, t: String, top: Float, size: Float, box: Float, color: Int, alpha: Float, x: Float = 0f, maxW: Float = Float.MAX_VALUE) {
            p.typeface = face(); p.textSize = size; p.color = color; p.alpha = Math.round(alpha * android.graphics.Color.alpha(color))
            val shown = if (p.measureText(t) > maxW) android.text.TextUtils.ellipsize(t, android.text.TextPaint(p), maxW, android.text.TextUtils.TruncateAt.END).toString() else t
            val fm = p.fontMetrics
            c.drawText(shown, x, top + PaneLook.halfLeading(box, -fm.ascent, fm.descent) - fm.ascent, p)
        }
        private fun plane(c: Canvas, x: Float, y: Float, size: Float, heading: Double, color: Int, alpha: Float) {
            c.save(); c.translate(x, y); c.rotate(heading.toFloat(), size / 2, size / 2); c.scale(size / 24f, size / 24f)
            p.style = Paint.Style.FILL; p.color = color; p.alpha = Math.round(alpha * android.graphics.Color.alpha(color)); c.drawPath(planePath, p); c.restore()
        }

        /** The nearest plane as a card: an icon pointing where it heads, the route, the airline and flight, the facts, how many more. */
        private fun overhead(c: Canvas, d: Data) {
            val pl = featured(d.planes) ?: return
            val o = opts; val fs = style.num("size")?.takeIf { it != 0.0 }?.toFloat() ?: 32f; val H = v.height.toFloat()
            val icon = Math.round(fs * 2.4f).toFloat()
            val ink = if (style["color"] != null) fg else color("accent")
            val r = route(pl); val who = listOfNotNull(s(pl, "airline"), s(pl, "flight") ?: s(pl, "callsign")).joinToString(" ")
            val facts = listOf(aircraftName(pl["aircraft"]), ft(pl["alt"] as? Double), speedText(pl["speed"] as? Double, o.str("units")),
                dist(pl["km"] as? Double, o.str("units")).let { if (it.isNotEmpty()) "$it away" else "" }).filter { it.isNotEmpty() }.joinToString("  ·  ")
            val more = d.planes.size - 1
            val lines = ArrayList<Triple<String, Float, Float>>()      // text, size, alpha
            lines.add(Triple(r.ifEmpty { who }, fs, 1f))
            if (r.isNotEmpty() && who.isNotEmpty()) lines.add(Triple(who, fs * 0.72f, 0.9f))
            if (facts.isNotEmpty()) lines.add(Triple(facts, fs * 0.6f, 0.78f))
            if (more > 0) lines.add(Triple(more.toString() + if (more == 1) " more plane nearby" else " more planes nearby", fs * 0.52f, 0.6f))
            val gap = Math.round(fs * 0.12f).toFloat()
            val textH = lines.sumOf { (it.second * 1.15f).toDouble() }.toFloat() + gap * (lines.size - 1)
            plane(c, 0f, (H - icon) / 2, icon, (pl["heading"] as? Double) ?: 0.0, ink, 1f)
            val x = icon + Math.round(fs * 0.7f)
            var y = (H - textH) / 2
            for ((t, sz, a) in lines) { line(c, t, y, sz, sz * 1.15f, fg, a, x, width - x); y += sz * 1.15f + gap }
        }

        /** A round scope: home in the middle, north up, each plane pointing where it heads, the nearest few labelled. */
        private fun radar(c: Canvas, d: Data) {
            val o = opts; val W = width.toFloat(); val Hh = v.height.toFloat()
            val S = maxOf(80f, minOf(W, Hh)); val k = S / 100f
            c.save(); c.translate((W - S) / 2, 0f); c.scale(k, k)
            val R = 46f; val ink = fg
            p.style = Paint.Style.STROKE
            for (f in listOf(1f, 0.66f, 0.33f)) { p.color = ink; p.alpha = Math.round(0.35f * 255); p.strokeWidth = 0.4f; c.drawCircle(50f, 50f, R * f, p) }
            p.strokeWidth = 0.3f; p.alpha = Math.round(0.25f * 255); c.drawLine(50f, 50 - R, 50f, 50 + R, p); c.drawLine(50 - R, 50f, 50 + R, 50f, p)
            p.style = Paint.Style.FILL
            fun txt(t: String, x: Float, y: Float, size: Float, alpha: Float, anchor: String) {
                p.typeface = face(); p.textSize = size; p.color = ink; p.alpha = Math.round(alpha * 255)
                val w = p.measureText(t)
                c.drawText(t, when (anchor) { "middle" -> x - w / 2; "end" -> x - w; else -> x }, y, p)
            }
            txt("N", 50f, 50 - R - 1.5f, 4f, 0.6f, "middle")
            p.color = ink; p.alpha = 255; c.drawCircle(50f, 50f, 1.2f, p)
            val maxKm = num(o["radius_km"])?.takeIf { it != 0.0 } ?: d.radiusKm?.takeIf { it != 0.0 } ?: maxOf(10.0, d.planes.maxOfOrNull { (it["km"] as? Double) ?: 0.0 } ?: 0.0)
            txt(dist(maxKm, o.str("units")).replace(Regex("\\.0 "), " "), (50 + R * 0.72f).let { Math.round(it * 100) / 100f }, (50 + R * 0.72f + 4).let { Math.round(it * 100) / 100f }, 3.4f, 0.55f, "start")
            data class Box(val x: Float, val y: Float, val w: Float, val h: Float)
            val placed = arrayListOf(Box(46f, 50 - R - 6, 8f, 6f)); var labelled = 0
            val maxLabels = num(o["labels"]) ?: 3.0
            d.planes.take(40).forEachIndexed { i, pl ->
                val b = pl["bearing"] as? Double ?: return@forEachIndexed; val km = pl["km"] as? Double ?: return@forEachIndexed
                val dd = (minOf(1.0, km / maxKm) * R).toFloat()
                val x = 50 + dd * Math.sin(b * RAD).toFloat(); val y = 50 - dd * Math.cos(b * RAD).toFloat()
                // translate(x y) rotate(heading) scale(.22) translate(-12 -12)
                c.save(); c.translate(x, y); c.rotate(Math.floor(((pl["heading"] as? Double) ?: 0.0) + 0.5).toFloat()); c.scale(0.22f, 0.22f); c.translate(-12f, -12f)
                p.color = if (i == 0) color("accent") else ink; p.alpha = if (i == 0) 255 else Math.round(0.75f * 255); c.drawPath(planePath, p); c.restore()
                if (labelled < maxLabels) {
                    val text = (s(pl, "flight") ?: s(pl, "callsign") ?: "") + ((pl["alt"] as? Double)?.takeIf { it != 0.0 }?.let { " " + ft(it) } ?: "")
                    val w = text.length * 2.1f; val left = x > 70
                    val bx = Box(if (left) x - 3 - w else x + 3, y - 6, w, 4.6f)
                    if (placed.none { q -> bx.x < q.x + q.w && q.x < bx.x + bx.w && bx.y < q.y + q.h && q.y < bx.y + bx.h }) {
                        placed.add(bx); labelled++
                        txt(text, if (left) x - 3 else x + 3, y - 2, 3.8f, 0.9f, if (left) "end" else "start")
                    }
                }
            }
            c.restore()
        }

        /** An airport board: flight, route, height and distance, nearest first, as many rows as the box holds. */
        private fun board(c: Canvas, d: Data) {
            val o = opts; val fs = style.num("size")?.takeIf { it != 0.0 }?.toFloat() ?: 28f
            val Hh = (spec.num("h") ?: 0.0)
            val fit = if (Hh > 0) maxOf(1, Math.floor(Hh / (fs * 1.5)).toInt()) else 99
            val rows = maxOf(1, minOf((num(o["max_flights"])?.takeIf { it != 0.0 } ?: 6.0).toInt(), d.planes.size, fit))
            p.typeface = face(); p.textSize = fs; p.fontFeatureSettings = "tnum"
            val cells = d.planes.take(rows).map { pl -> listOf(s(pl, "flight") ?: s(pl, "callsign") ?: "", route(pl).ifEmpty { s(pl, "airline") ?: "" }, ft(pl["alt"] as? Double), dist(pl["km"] as? Double, o.str("units"))) }
            val gap = 0.8f * fs
            val w0 = cells.maxOf { p.measureText(it[0]) }; val w2 = cells.maxOf { p.measureText(it[2]) }; val w3 = cells.maxOf { p.measureText(it[3]) }
            val w1 = maxOf(0f, width - w0 - w2 - w3 - 3 * gap)
            val lineBox = fs * lh
            cells.forEachIndexed { i, r ->
                val top = i * (lineBox + 0.25f * fs)
                line(c, r[0], top, fs, lineBox, fg, 1f, 0f)
                line(c, r[1], top, fs, lineBox, fg, 0.85f, w0 + gap, w1)
                line(c, r[2], top, fs, lineBox, fg, 0.65f, w0 + gap + w1 + gap)
                line(c, r[3], top, fs, lineBox, fg, 0.65f, w0 + gap + w1 + gap + w2 + gap)
            }
            p.fontFeatureSettings = null
        }
    }
}
