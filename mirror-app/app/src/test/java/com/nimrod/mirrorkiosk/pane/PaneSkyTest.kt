package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** PaneSky gives the player's own answers for the shared moon cases (sky.cases.json; the expected answers are made by the player). */
class PaneSkyTest {
    private fun resource(name: String) = Json.parse(File(javaClass.classLoader!!.getResource("pane/$name")!!.toURI()).readText()).obj()
    private val c = resource("sky.cases.json")
    private val want = resource("sky.expected.json")["results"].obj()

    // the two engines' sine and cosine may differ in the last bit, so moments match to a millisecond and fractions to 1e-9
    @Test fun phaseMoments() {
        c["k"].list().forEachIndexed { i, k -> assertEquals("k $k", want["phases"].list()[i] as Double, PaneSky.phaseTime(k as Double), 1.0) }
    }

    @Test fun theMoonAtAMoment() {
        c["moments"].list().forEachIndexed { i, ms ->
            val w = want["moons"].list()[i].list()
            val m = PaneSky.moonAt(ms as Double)
            assertEquals("lit $i", w[0] as Double, m.lit, 1e-9)
            assertEquals("waxing $i", w[1], m.waxing)
            assertEquals("phase $i", w[2], m.phase)
            assertEquals("next new $i", w[3] as Double, m.nextNew!!, 1.0)
            assertEquals("next full $i", w[4] as Double, m.nextFull!!, 1.0)
        }
    }

    @Test fun whenTheNextOneIs() {
        val zone = c.str("zone")
        c["when"].list().forEachIndexed { i, p ->
            val (t, now) = p.list()
            assertEquals("when $i", want["when"].list()[i], PaneSky.whenText((t as Double).toLong(), (now as Double).toLong(), zone))
        }
    }

    @Test fun nasaPictures() {
        c["nasa"].list().forEachIndexed { i, p ->
            val (ms, south) = p.list()
            assertEquals("nasa $i", want["nasa"].list()[i], PaneSky.nasaMoonUrl((ms as Double).toLong(), south as Boolean))
        }
    }
}
