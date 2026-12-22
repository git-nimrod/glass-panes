package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaneDeferTest {
    private fun widgets(json: String): List<Map<String, Any?>> = Json.parse(json).obj()["widgets"].list().map { it.obj() }

    // a radar on wet days and a commute tile on dry work mornings, in the same spot
    private val swap = widgets("""{"widgets":[
        {"id":"clock","type":"clock","x":0,"y":0,"w":500,"h":150},
        {"id":"radar","type":"radar","x":767,"y":1590,"w":270,"h":270,
         "show_when":{"conditions":[{"kind":"entity","slot":"when_rain","test":"is","value":"on"}]}},
        {"id":"commute","type":"entity_value","x":767,"y":1650,"w":270,"h":120,
         "show_when":{"match":"all","conditions":[{"kind":"entity","slot":"when_rain","test":"is","value":"off"},
                                                  {"kind":"days","days":["tue","wed","thu"]},{"kind":"time","from":"06:00","to":"12:00"}]}}
    ]}""")

    @Test fun alternativesInOneSpotMayWait() {
        assertEquals(setOf("radar", "commute"), PaneDefer.deferrableIds(swap, null))
    }

    @Test fun widgetsWithoutARuleAreBuiltAtOnce() {
        assertFalse(PaneDefer.deferrable(swap[0], emptySet(), fades = false))
    }

    @Test fun presenceRulesFadeSoTheyAreBuilt() {
        val w = widgets("""{"widgets":[{"id":"hi","type":"text","x":0,"y":0,"w":100,"h":40,
            "show_when":{"conditions":[{"kind":"presence","test":"is"}]}}]}""")
        assertTrue(PaneDefer.deferrableIds(w, null).isEmpty())
    }

    @Test fun aRuleMixingPresenceIsBuilt() {
        val w = widgets("""{"widgets":[{"id":"hi","type":"text","x":0,"y":0,"w":100,"h":40,
            "show_when":{"match":"any","conditions":[{"kind":"time","from":"06:00","to":"09:00"},{"kind":"presence","test":"is"}]}}]}""")
        assertTrue(PaneDefer.deferrableIds(w, null).isEmpty())
    }

    @Test fun aPaneThatFadesWidgetsBuildsEverything() {
        assertTrue(PaneDefer.deferrableIds(swap, "fade").isEmpty())
    }

    @Test fun widgetsOthersLookAtAreBuilt() {
        // a fallback shows when the agenda is empty: the agenda's content must be known, so it is built even with a rule
        val w = widgets("""{"widgets":[
            {"id":"agenda","type":"calendar_agenda","x":0,"y":0,"w":500,"h":200,
             "show_when":{"conditions":[{"kind":"days","days":["mon"]}]}},
            {"id":"free","type":"text","x":0,"y":0,"w":500,"h":40,
             "show_when":{"conditions":[{"kind":"empty","widget":"agenda"}]}},
            {"id":"below","type":"text","x":0,"y":0,"w":500,"h":40,"flow":{"after":"free"}}
        ]}""")
        assertEquals(setOf("agenda", "free"), PaneDefer.watched(w))
        assertTrue(PaneDefer.deferrableIds(w, null).isEmpty())
    }

    @Test fun autoHeightAndFlowWidgetsAreBuilt() {
        val w = widgets("""{"widgets":[
            {"id":"a","type":"rss","x":0,"y":0,"w":500,"h":200,"auto_height":true,
             "show_when":{"conditions":[{"kind":"time","from":"06:00","to":"09:00"}]}},
            {"id":"b","type":"text","x":0,"y":0,"w":500,"h":40,"flow":{"after":"a"},
             "show_when":{"conditions":[{"kind":"time","from":"06:00","to":"09:00"}]}}
        ]}""")
        assertTrue(PaneDefer.deferrableIds(w, null).isEmpty())
    }

    @Test fun wholeScreenDecorationsAreBuilt() {
        val w = widgets("""{"widgets":[{"id":"s","type":"sparkles","x":0,"y":0,"w":100,"h":100,"options":{"whole_screen":true},
            "show_when":{"conditions":[{"kind":"days","days":["sat"]}]}}]}""")
        assertTrue(PaneDefer.deferrableIds(w, null).isEmpty())
    }

    @Test fun anEmptyRuleShowsAlwaysSoItIsBuilt() {
        val w = widgets("""{"widgets":[{"id":"t","type":"text","x":0,"y":0,"w":100,"h":40,"show_when":{"conditions":[]}}]}""")
        assertTrue(PaneDefer.deferrableIds(w, null).isEmpty())
    }

    /** The cases the player and the integration also run (resources pane/defer.cases.json), so all three pick the same widgets. */
    @Test fun sameAnswersAsThePlayerAndTheIntegration() {
        val text = javaClass.classLoader!!.getResourceAsStream("pane/defer.cases.json")!!.use { it.readBytes().toString(Charsets.UTF_8) }
        for (c in Json.parse(text).obj()["cases"].list().map { it.obj() }) {
            val pane = c["pane"].obj()
            val ids = PaneDefer.deferrableIds(pane["widgets"].list().map { it.obj() }, pane["motion"].obj().str("widgets")).sorted()
            assertEquals(c.str("name"), c["expect"].list().map { it as String }, ids)
        }
    }
}
