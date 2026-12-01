package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The native pane must lay out and switch widgets exactly like the player in a browser. Both run the shared cases in this test's
 * resources (pane/pane-layout.cases.json); the expected answers (pane-layout.expected.json) are made by the player itself.
 * A difference here means the Kotlin port drifted from the player's engine.js / conditions.js.
 */
class PaneParityTest {
    private fun resource(name: String): String? = javaClass.classLoader?.getResourceAsStream("pane/$name")?.use { it.readBytes().toString(Charsets.UTF_8) }

    private val dayOf = mapOf("mon" to "mon", "tue" to "tue", "wed" to "wed", "thu" to "thu", "fri" to "fri", "sat" to "sat", "sun" to "sun")

    private fun run(c: Map<String, Any?>): Map<String, List<Any>> {
        val widgets = c["widgets"].list().map { it.obj() }
        val natural = c["natural"].obj()
        val slots = c["slots"].obj()
        val states = c["states"].obj()
        val clock = c["clock"].obj()
        val minutes = (clock.num("minutes") ?: 720.0).toInt()
        val day = dayOf[clock.str("day") ?: "wed"]
        val presence = c["presence"] as? Boolean
        val force = c["force"].obj().mapValues { it.value as String }
        val placed = PaneLayout.place(
            widgets,
            natural = { id -> natural.num(id) ?: widgets.first { it.str("id") == id }.num("h")!! },
            env = { w, hasContent ->
                PaneRules.Env(
                    entityState = { slot ->
                        val id = slots[w.str("id")].obj().str(slot)
                        if (id == null || !states.containsKey(id)) PaneRules.NOT_LOADED else states[id]
                    },
                    hasContent = hasContent,
                    clockMinutes = { minutes },
                    clockDay = { day },
                    presence = { presence },
                )
            },
            force = force,
        )
        return placed.mapValues { (_, p) -> listOf<Any>(p.top, p.room, p.state) }
    }

    @Test fun nativeLayoutMatchesThePlayerOnEverySharedCase() {
        val casesText = resource("pane-layout.cases.json"); val expectedText = resource("pane-layout.expected.json")
        assumeTrue("shared cases not found", casesText != null && expectedText != null)
        val cases = Json.parse(casesText!!).obj()["cases"].list().map { it.obj() }
        val expected = Json.parse(expectedText!!).obj()["results"].obj()
        assertTrue("there are shared cases", cases.size >= 5)
        for (c in cases) {
            val name = c.str("name")!!
            val want = expected[name].obj().mapValues { (_, v) -> v.list().let { listOf<Any>(it[0] as Double, it[1] as Double, it[2] as String) } }
            assertEquals(name, want, run(c))
        }
    }

    @Test fun jsonReaderKeepsNumbersStringsAndNesting() {
        val v = Json.parse("""{"a":[1,2.5,-3e2],"b":"x\"yé","c":{"d":null,"e":true}}""").obj()
        assertEquals(listOf(1.0, 2.5, -300.0), v["a"])
        assertEquals("x\"yé", v["b"])
        assertEquals(null, v["c"].obj()["d"])
        assertEquals(true, v["c"].obj()["e"])
        assertEquals("5", jsString(5.0))
        assertEquals("27.5", jsString(27.5))
    }
}
