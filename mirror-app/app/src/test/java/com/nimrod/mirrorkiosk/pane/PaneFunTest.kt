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

    @Test fun whereTheWeatherFalls() {
        c["fx_layout"].list().map { it.obj() }.forEachIndexed { i, k ->
            val got = PaneFun.fxLayout(k["o"].obj(), k.str("effect"), k.num("w")!!, k.num("h")!!, k.num("slant")!!, k.str("seed")!!, k.num("max")!!.toInt()).map {
                mapOf("kind" to it.kind, "x" to it.x.toDouble(), "s" to it.s.toDouble(), "len" to it.len.toDouble(), "dur" to it.dur, "delay" to it.delay + 0.0,
                    "dx" to it.dx.toDouble() + 0.0, "sway" to it.sway.toDouble(), "swayDur" to it.swayDur, "op" to it.op)
            }
            assertEquals("fx layout $i", want["fx_layout"].list()[i], got)
        }
        c["fx_blow"].list().forEachIndexed { i, b ->
            val (kind, band, w, h, seed) = b.list()
            val got = PaneFun.blowLayout(kind as String, (band as Double).toInt(), w as Double, h as Double, seed as String).map {
                mapOf("x0" to it.x0.toDouble(), "y" to it.y.toDouble(), "dy" to it.dy.toDouble() + 0.0, "s" to it.s.toDouble(), "dur" to it.dur, "delay" to it.delay + 0.0,
                    "spin" to it.spin.toDouble(), "color" to it.color, "w" to it.w.toDouble())
            }
            assertEquals("blow $i", want["fx_blow"].list()[i], got)
        }
        c["fx_pile"].list().forEachIndexed { i, p ->
            val (w, ph, seed) = p.list()
            val got = PaneFun.pileProfile(w as Double, (ph as Double).toInt(), seed as String).map { listOf(it.first.toDouble(), it.second.toDouble()) }
            assertEquals("pile $i", want["fx_pile"].list()[i], got)
        }
        val pts = PaneFun.pileProfile(1080.0, 96, "fxp1w1pile")
        c["fx_surface"].list().forEachIndexed { i, x -> assertEquals("surface $i", want["fx_surface"].list()[i], PaneFun.pileSurface(pts, x as Double).toDouble()) }
        listOf(0.0, 0.05, 0.5, 1.0).forEachIndexed { i, l ->
            assertEquals("pile height $i", want["fx_height"].list()[i], listOf(PaneFun.pileHeight(l, 1920.0).toDouble(), PaneFun.pileHeight(l, 600.0).toDouble()))
        }
    }

    @Test fun theWeatherAndTheGround() {
        c["fx_ground"].list().forEachIndexed { i, g ->
            val (sw, w, min) = g.list()
            val (snow, water) = sw.list().map { it as Double }
            val (s2, w2) = PaneFun.groundStep(snow, water, w.obj().str("cond"), w.obj().num("tempC"), min as Double)
            assertEquals("ground $i", want["fx_ground"].list()[i], mapOf("snow" to s2, "water" to w2))
        }
        c["fx_depth"].list().forEachIndexed { i, d -> assertEquals("depth $i", want["fx_depth"].list()[i], PaneFun.depthLevel(d.obj())) }
        c["fx_effect"].list().forEachIndexed { i, e ->
            val (o, cond) = e.list()
            assertEquals("effect $i", want["fx_effect"].list()[i], PaneFun.fxEffect(o.obj(), cond as String?))
        }
        val attrs = c["fx_attrs"].list().map { it.obj() }
        attrs.forEachIndexed { i, a ->
            val mph = PaneFun.fxWindMph(a)
            assertEquals("wind $i", want["fx_wind"].list()[i], listOf(mph, PaneFun.fxTempC(a), PaneFun.fxWindBand(mph).toDouble()))
        }
        val slants = c["fx_slant_opts"].list().flatMap { o -> attrs.map { a -> PaneFun.fxSlant(o.obj(), a) + 0.0 } }
        assertEquals("slants", want["fx_slant"].list(), slants)
        c["fx_blowing"].list().forEachIndexed { i, b ->
            val (o, season, snowy) = b.list()
            assertEquals("blowing $i", want["fx_blowing"].list()[i], PaneFun.fxBlowing(o.obj(), season as String, snowy as Boolean))
        }
        c["fx_season"].list().forEachIndexed { i, m ->
            val (month, hemi) = m.list()
            assertEquals("season $i", want["fx_season"].list()[i], PaneFun.fxSeason((month as Double).toInt(), hemi as String?))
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
