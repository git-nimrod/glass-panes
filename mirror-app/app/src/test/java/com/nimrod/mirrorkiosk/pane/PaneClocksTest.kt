package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** PaneClocks gives the player's own answers for the shared clock cases (clocks.cases.json; the answers are made by the player). */
class PaneClocksTest {
    private fun resource(name: String) = Json.parse(File(javaClass.classLoader!!.getResource("pane/$name")!!.toURI()).readText()).obj()
    private val c = resource("clocks.cases.json")
    private val want = resource("clocks.expected.json")["results"].obj()
    private fun parts(m: Any?) = m.obj().let { PaneText.Parts(it.num("y")!!.toInt(), it.num("mo")!!.toInt(), it.num("d")!!.toInt(), it.num("h")!!.toInt(),
        it.num("mi")!!.toInt(), it.num("s")!!.toInt(), it.str("wd")!!, "") }
    private fun i(v: Any?) = (v as Double).toInt()

    @Test fun theTimeInWords() = c["words"].list().forEachIndexed { k, p -> val (h, m) = p.list(); assertEquals("words $k", want["words"].list()[k], PaneClocks.timeInWords(i(h), i(m))) }

    @Test fun handAngles() = c["angles"].list().forEachIndexed { k, p ->
        val (h, mi, s) = p.list(); val a = PaneClocks.clockAngles(i(h), i(mi), i(s)); val w = want["angles"].list()[k].obj()
        assertEquals(w.num("hour")!!, a.first, 1e-9); assertEquals(w.num("minute")!!, a.second, 1e-9); assertEquals(w.num("second")!!, a.third, 1e-9)
    }

    @Test fun digitalPieces() = c["pieces"].list().forEachIndexed { k, p ->
        val (pp, o) = p.list(); val pc = PaneClocks.clockPieces(parts(pp), o.obj())
        assertEquals("pieces $k", want["pieces"].list()[k], listOf(pc.h, pc.m, pc.s, pc.ap, PaneClocks.clockLine(pc)))
    }

    @Test fun secondZone() {
        c["second"].list().forEachIndexed { k, p -> val l = p.list(); assertEquals("second $k", want["second"].list()[k], PaneClocks.secondLine(parts(l[0]), parts(l[1]), l[2].obj(), l[3] as String)) }
        c["zones"].list().forEachIndexed { k, z -> assertEquals("zone $k", want["zones"].list()[k], PaneClocks.zoneName(z as String)) }
    }

    @Test fun stackedAndSideways() {
        c["stacked"].list().forEachIndexed { k, p ->
            val (w, h, s) = p.list(); val (big, small) = PaneClocks.stackedSizes(w as Double, h as Double, s as Boolean); val e = want["stacked"].list()[k].obj()
            assertEquals("stacked $k", listOf(e.num("big"), e.num("small")), listOf(big.toDouble(), small.toDouble()))
        }
        c["sideways"].list().forEachIndexed { k, p -> val (w, h, n) = p.list(); assertEquals("sideways $k", i(want["sideways"].list()[k]), PaneClocks.sidewaysSize(w as Double, h as Double, i(n))) }
    }

    @Test fun flipCards() {
        c["flip"].list().forEachIndexed { k, p ->
            val (mode, w, h, s) = p.list()
            val got = PaneClocks.flipLayout(mode as String?, w as Double, h as Double, s as Boolean)
            val e = want["flip"].list()[k].list().map { it.obj() }
            assertEquals("flip $k count", e.size, got.size)
            e.zip(got).forEach { (x, g) ->
                assertEquals(x.str("key"), g.key); assertEquals(x.str("kind"), g.kind); assertEquals(x.str("align"), g.align)
                for ((name, v) in listOf("x" to g.x, "y" to g.y, "w" to g.w, "h" to g.h, "font" to g.font)) assertEquals("flip $k $name", x.num(name)!!, v, 1e-9)
            }
        }
        c["values"].list().forEachIndexed { k, p -> val (pp, o) = p.list(); assertEquals("values $k", want["values"].list()[k], PaneClocks.flipValues(parts(pp), o.obj())) }
    }

    @Test fun weekNumbers() = c["weeks"].list().forEachIndexed { k, p ->
        val (y, mo, d) = p.list()
        assertEquals("weeks $k", want["weeks"].list()[k], listOf(PaneText.isoWeek(i(y), i(mo), i(d)).toDouble(), PaneText.usWeek(i(y), i(mo), i(d)).toDouble()))
    }
}
