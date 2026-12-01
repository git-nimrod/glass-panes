package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** PaneCalGrid gives the player's own answers for the shared calendar grid cases (calgrid.cases.json; made by the player). */
class PaneCalGridTest {
    private fun resource(name: String) = Json.parse(File(javaClass.classLoader!!.getResource("pane/$name")!!.toURI()).readText()).obj()
    private val c = resource("calgrid.cases.json")
    private val want = resource("calgrid.expected.json")["results"].obj()
    private val zone = c.str("zone")

    @Test fun theDaysAGridCovers() = c["days"].list().forEachIndexed { k, p ->
        val (ms, view, ws) = p.list()
        assertEquals("days $k", want["days"].list()[k].list().map { (it as Double).toLong() }, PaneCalGrid.gridDays((ms as Double).toLong(), zone, view as String?, ws as String?))
    }

    @Test fun whichDaysAnEventCovers() {
        val days = PaneCalGrid.gridDays((c["days"].list()[0].list()[0] as Double).toLong(), zone, "month", null)
        c["events"].list().forEachIndexed { k, ev -> assertEquals("event $k", want["events"].list()[k].list().map { (it as Double).toInt() }, PaneCalGrid.eventCells(ev.obj(), days, zone)) }
    }

    @Test fun howAGridFits() = c["layouts"].list().forEachIndexed { k, p ->
        val l = p.list()
        val got = PaneCalGrid.gridLayout(l[0] as Double, l[1] as Double, l[2] as Double, l[3] as String?, (l[4] as Double).toInt(), l[5] as Boolean, (l[6] as Double).toInt(),
            if (l[7] == "poster") PaneCalGrid.POSTER_EM else PaneCalGrid.GRID_EM)
        val e = want["layouts"].list()[k].obj()
        assertEquals("font $k", e.num("font")!!, got.font, 1e-9); assertEquals("cellW $k", e.num("cellW")!!, got.cellW, 1e-9); assertEquals("rowH $k", e.num("rowH")!!, got.rowH, 1e-9)
        assertEquals("layout $k", listOf(e["useTitles"], e.num("lines"), e["showTimes"], e.num("maxDots"), e["longDays"], e["wdLong"]),
            listOf(got.useTitles, got.lines.toDouble(), got.showTimes, got.maxDots.toDouble(), got.longDays, got.wdLong))
    }

    @Test fun theTodayColumn() = c["agendas"].list().forEachIndexed { k, p ->
        val l = p.list()
        val got = PaneCalGrid.agendaLayout(l[0] as Double, l[1] as Double, l[2] as Double, l[3] as String?, l[4] as Double?)
        val e = want["agendas"].list()[k]
        if (e == null) assertEquals("agenda $k", null, got)
        else { val m = e.obj(); assertEquals("agenda $k", listOf(m.num("w"), m.num("gap"), m.num("gridW"), m.num("lines")), listOf(got!!.w.toDouble(), got.gap.toDouble(), got.gridW.toDouble(), got.lines.toDouble()))
            assertEquals(m.num("font")!!, got.font, 1e-9) }
    }
}
