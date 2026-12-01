package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** PaneFun gives the player's own answers for the shared decoration cases (fun.cases.json; the expected answers are made by the player). */
class PaneFunTest {
    private fun resource(name: String) = Json.parse(File(javaClass.classLoader!!.getResource("pane/$name")!!.toURI()).readText()).obj()
    private val c = resource("fun.cases.json")
    private val want = resource("fun.expected.json")["results"].obj()

    @Test fun theSeededNumbers() {
        c["seeds"].list().forEachIndexed { i, s ->
            val r = PaneFun.rng(s as String)
            assertEquals("seed $i", want["rng"].list()[i], List(5) { r() })
        }
    }

    @Test fun whereTheSparklesGo() {
        c["sparkles"].list().map { it.obj() }.forEachIndexed { i, k ->
            val got = PaneFun.sparkleLayout(k["o"].obj(), k.num("w")!!, k.num("h")!!, k.str("seed")!!).map {
                mapOf("x" to it.x.toDouble(), "y" to it.y.toDouble(), "s" to it.s.toDouble(), "star" to it.star, "color" to it.color, "tilt" to it.tilt.toDouble())
            }
            assertEquals("sparkles $i", want["sparkles"].list()[i], got)
        }
    }

    @Test fun whereThePetalsGo() {
        c["petals"].list().map { it.obj() }.forEachIndexed { i, k ->
            val got = PaneFun.petalLayout(k["o"].obj(), k.num("w")!!, k.num("h")!!, k.str("seed")!!).map {
                mapOf("x" to it.x.toDouble(), "y" to it.y.toDouble(), "s" to it.s.toDouble(), "color" to it.color, "dur" to it.dur,
                    "delay" to it.delay + 0.0, "dx" to it.dx.toDouble(), "spin" to it.spin.toDouble(), "sway" to it.sway.toDouble(), "swayDur" to it.swayDur)
            }
            assertEquals("petals $i", want["petals"].list()[i], got)
        }
    }

    @Test fun asciiArtWords() {
        c["digits"].list().forEachIndexed { i, t -> assertEquals("digits $i", want["digits"].list()[i], PaneAscii.bigDigits(t as String)) }
        c["weather"].list().forEachIndexed { i, w ->
            val (cond, temp, unit) = w.list()
            assertEquals("weather $i", want["weather"].list()[i], PaneAscii.asciiWeather(cond as String?, temp, unit as String?))
        }
        val library = Json.parse(File("src/main/assets/ascii-art.json").readText()).obj()["art"].obj()
        c["lines"].list().forEachIndexed { i, o -> assertEquals("lines $i", want["lines"].list()[i], PaneAscii.asciiLines(o.obj(), library)) }
        c["fit"].list().forEachIndexed { i, f ->
            val (lines, w, h) = f.list()
            assertEquals("fit $i", (want["fit"].list()[i] as Double).toInt(), PaneAscii.asciiFit(lines.list().map { it as String }, w as Double, h as Double))
        }
    }

    @Test fun radarAddressesAndTimes() {
        c["radar_every"].list().forEachIndexed { i, p ->
            val (e, r) = p.list()
            assertEquals("every $i", want["radar_every"].list()[i] as Double, PaneRadar.radarEvery(e as String?, r), 0.0)
        }
        c["fresh"].list().forEachIndexed { i, p ->
            val (u, now) = p.list()
            assertEquals("fresh $i", want["fresh"].list()[i], PaneRadar.freshUrl(u as String, (now as Double).toLong()))
        }
        c["radar_time"].list().forEachIndexed { i, p ->
            val (st, at) = p.list()
            assertEquals("time $i", (want["radar_time"].list()[i] as Double).toLong(), PaneRadar.radarTime(st as Map<String, Any?>?, (at as Double).toLong()))
        }
    }

    @Test fun theArtPond() {
        val sizes = Json.parse(File("../../custom_components/glass_panes/player/art/monet-lilies/sizes.json").readText()).obj()
        val monet = PanePond.setPieces(sizes, "m/")
        assertEquals("the Monet set", want["monet_pieces"],
            monet.map { mapOf("id" to it.id, "role" to it.role, "w" to it.w, "h" to it.h, "url" to it.url) })
        c["ponds"].list().map { it.obj() }.forEachIndexed { i, k ->
            val pieces = if (k.str("set") == "own") k["pieces"].list().map { p ->
                (p as? Map<*, *>)?.let { PanePond.Piece(it["id"] as String, it["role"] as String, it["w"] as Double, it["h"] as Double) }
            } else monet
            val got = PanePond.pondLayout(pieces, k["o"].obj(), k.num("w")!!, k.num("h")!!, k.str("seed")!!).map {
                mapOf("id" to it.id, "x" to it.x.toDouble(), "bottom" to it.bottom.toDouble(), "w" to it.w.toDouble(), "h" to it.h.toDouble(), "z" to it.z.toDouble(), "opacity" to it.opacity)
            }
            assertEquals("pond $i", want["ponds"].list()[i], got)
        }
    }

    @Test fun cssEaseInOut() {
        assertEquals(0f, PaneFun.ease(0f), 1e-4f)
        assertEquals(0.5f, PaneFun.ease(0.5f), 1e-4f)
        assertEquals(1f, PaneFun.ease(1f), 1e-4f)
        assertEquals(0.0817f, PaneFun.ease(0.2f), 1e-3f)     // cubic-bezier(.42, 0, .58, 1) at x = .2
        for (i in 0..1000) assertEquals(PaneFun.easeExact(i / 1000f), PaneFun.ease(i / 1000f), 1e-4f)   // the table matches the curve
    }
}
