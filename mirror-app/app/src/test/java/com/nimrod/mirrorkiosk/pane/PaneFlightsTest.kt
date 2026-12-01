package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** PaneFlights gives the player's own answers for the shared flight cases (flights.cases.json; made by the player). */
class PaneFlightsTest {
    private fun resource(name: String) = Json.parse(File(javaClass.classLoader!!.getResource("pane/$name")!!.toURI()).readText()).obj()
    private val c = resource("flights.cases.json")
    private val want = resource("flights.expected.json")["results"].obj()

    @Test fun readingTheSensors() = c["sets"].list().forEachIndexed { k, set ->
        @Suppress("UNCHECKED_CAST") val d = PaneFlights.planesFrom(set.list().map { it as Map<String, Any?>? })
        val e = want["sets"].list()[k].obj()
        assertEquals("home $k", e["home"]?.obj()?.let { listOf(it.num("lat"), it.num("lon")) }, d.home?.let { listOf(it.first, it.second) })
        assertEquals("radius $k", e.num("radius_km"), d.radiusKm)
        val exp = e["planes"].list().map { it.obj() }
        assertEquals("count $k", exp.size, d.planes.size)
        exp.zip(d.planes).forEach { (x, g) ->
            assertEquals("keys $k", x.keys, g.keys)
            for ((key, v) in x) if (v is Double) assertEquals("$k ${x["id"]} $key", v, g[key] as Double, 1e-9) else assertEquals("$k ${x["id"]} $key", v, g[key])
        }
        assertEquals("featured $k", e["featured"], PaneFlights.featured(d.planes)?.get("id"))
    }

    @Test fun aircraftNames() = c["names"].list().forEachIndexed { k, n -> assertEquals("name $k", want["names"].list()[k], PaneFlights.aircraftName(n)) }

    @Test fun bearings() = c["bearings"].list().forEachIndexed { k, b ->
        val (a, bb, x, y) = b.list().map { (it as Double) }
        val (brg, km) = PaneFlights.bearingTo(a, bb, x, y); val e = want["bearings"].list()[k].obj()
        assertEquals(e.num("bearing")!!, brg, 1e-9); assertEquals(e.num("km")!!, km, 1e-9)
    }

    @Test fun words() {
        assertEquals("36,000 ft", PaneFlights.ft(35975.0)); assertEquals("", PaneFlights.ft(null))
        assertEquals("837 km/h", PaneFlights.speedText(452.0, null)); assertEquals("520 mph", PaneFlights.speedText(452.0, "mi"))
        assertEquals("12 km", PaneFlights.dist(12.34, null)); assertEquals("3.2 km", PaneFlights.dist(3.2, null)); assertEquals("7.7 mi", PaneFlights.dist(12.34, "mi"))
    }
}
