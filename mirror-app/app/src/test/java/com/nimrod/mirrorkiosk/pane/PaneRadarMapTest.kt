package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Test

/** PaneRadarMap gives the player's own answers for the shared live-map cases (radarmap.cases.json; made by radarmap.js). */
class PaneRadarMapTest {
    private val d = Json.parse(javaClass.classLoader!!.getResourceAsStream("pane/radarmap.cases.json")!!.use { it.readBytes().toString(Charsets.UTF_8) }).obj()
    private val cases = d["cases"].obj()
    private val want = d["answers"].obj()
    private fun r3(v: Double) = Math.round(v * 1000) / 1000.0

    @Test fun viewsTilesHomeAndRadarAddress() = cases["views"].list().forEachIndexed { i, c ->
        val (la, lo, z, w, h) = (c as List<*>).map { (it as Double) }
        val v = PaneRadarMap.view(la, lo, z.toInt(), w, h)
        val e = want["views"].list()[i].obj()
        assertEquals("tiles $i", e["tiles"].list().map { t -> (t as List<*>).map { (it as Double) } },
            v.tiles.map { listOf(it.x.toDouble(), it.y.toDouble(), r3(it.left), r3(it.top)) })
        assertEquals("home $i", e["home"].list().map { it as Double }, listOf(r3(v.home.x), r3(v.home.y)))
        assertEquals("radar url $i", e["url"], PaneRadarMap.radarUrl("conus", v.bbox, w.toInt(), h.toInt()))
    }

    @Test fun regions() = assertEquals(want["regions"].list(), cases["places"].list().map { p -> (p as List<*>).let { PaneRadarMap.regionFor(it[0] as Double, it[1] as Double) } })

    @Test fun loops() {
        assertEquals(want["loop"].list().map { (it as Double).toLong() }, PaneRadarMap.loopScans(PaneRadarMap.scanTimes(cases.str("xml"))))
        assertEquals(want["sparse"].list().map { (it as Double).toLong() }, PaneRadarMap.loopScans(cases["sparse"].list().map { (it as Double).toLong() }))
    }

    @Test fun whenTheLoopPlays() = assertEquals(want["play"].list(), cases["play"].list().map { p -> (p as List<*>).let { PaneRadarMap.shouldPlay(it[0] as String?, it[1] as Boolean?) } })
}
