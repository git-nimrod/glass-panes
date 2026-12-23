package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaneCoreTest {
    private val tue = PaneText.Parts(2026, 11, 24, 21, 5, 7, "Tuesday", "tue")
    private val morning = PaneText.Parts(2026, 3, 1, 0, 30, 0, "Sunday", "sun")

    @Test fun clockReadsLikeThePlayer() {
        assertEquals("9:05", PaneText.clockLine(tue, emptyMap()))
        assertEquals("21:05", PaneText.clockLine(tue, mapOf("format" to "24h")))
        assertEquals("9:05:07 PM", PaneText.clockLine(tue, mapOf("show_seconds" to true, "hide_meridiem" to false)))
        assertEquals("12:30", PaneText.clockLine(morning, emptyMap()), "midnight hour is 12 in 12-hour time")
        assertEquals("00:30", PaneText.clockLine(morning, mapOf("format" to "24h")))
    }

    @Test fun datesReadLikeThePlayer() {
        assertEquals("Tuesday, Nov 24", PaneText.dateText(tue, null))
        assertEquals("Tuesday, November 24, 2026", PaneText.dateText(tue, "weekday_month_day_year"))
        assertEquals("Tue 24 Nov", PaneText.dateText(tue, "short_weekday_day_month"))
        assertEquals("11/24/26", PaneText.dateText(tue, "mdy"))
        assertEquals("24.11.2026", PaneText.dateText(tue, "dmy_dots"))
        assertEquals("2026-03-01", PaneText.dateText(morning, "iso"))
        assertEquals("Tuesday, Nov 24", PaneText.dateText(tue, "not-a-format"))
    }

    @Test fun timeZonesAndOffsets() {
        val utcNoon = 1_795_521_600_000L                     // 2026-11-24 12:00 UTC (a Tuesday)
        val chicago = PaneText.parts(utcNoon, "America/Chicago")
        assertEquals(6, chicago.h)
        assertEquals("tue", chicago.day)
        assertEquals("Tomorrow: Wednesday, Nov 25", PaneText.dateLine(utcNoon, "America/Chicago", mapOf("day_offset" to 1.0, "prefix" to "Tomorrow: ")))
    }

    @Test fun onlyPanesItCanDrawExactlyGoNative() {
        org.junit.Assume.assumeTrue("the public default font (Roboto)", PaneExtras.DEFAULT_FONT == null)
        val ok = Json.parse("""{"id":"p","theme":"midnight","widgets":[
            {"id":"c","type":"clock","x":0,"y":0,"w":500,"h":200,"style":{"size":120,"weight":200},"options":{"format":"24h"}},
            {"id":"d","type":"date","x":0,"y":200,"w":500,"h":60,"options":{"format":"iso"},"show_when":{"conditions":[{"kind":"presence"}]}},
            {"id":"l","type":"divider","x":0,"y":300,"w":500,"h":4}]}""").obj()
        assertNull(NativeSupport.problem(ok))
        fun with(json: String) = NativeSupport.problem(Json.parse(json).obj())
        assertEquals("widget type 'not_a_widget'", with("""{"widgets":[{"id":"s","type":"not_a_widget","x":0,"y":0,"w":1,"h":1}]}"""))
        assertEquals("clock: style 'neon'", with("""{"widgets":[{"id":"c","type":"clock","x":0,"y":0,"w":1,"h":1,"options":{"style":"neon"}}]}"""))
        assertEquals("date: option 'moon_phase'", with("""{"widgets":[{"id":"c","type":"date","x":0,"y":0,"w":1,"h":1,"options":{"moon_phase":"iso"}}]}"""))
        assertEquals("text: font 'lora'", with("""{"widgets":[{"id":"t","type":"text","x":0,"y":0,"w":1,"h":1,"style":{"font":"lora"}}]}"""))
        // Inter is a bundled web font: drawing it in Roboto would look different, so it stays on the web player for now
        assertEquals("text: font 'inter'", with("""{"widgets":[{"id":"t","type":"text","x":0,"y":0,"w":1,"h":1,"style":{"font":"inter"}}]}"""))
        assertNull(with("""{"widgets":[{"id":"t","type":"text","x":0,"y":0,"w":1,"h":1,"style":{"font":"system-sans"}}]}"""))
        assertEquals("pane setting 'wallpaper'", with("""{"wallpaper":{"folder":"x"},"widgets":[]}"""))
        assertEquals("widget type 'zodiac'", with("""{"widgets":[{"id":"e","type":"zodiac","x":0,"y":0,"w":1,"h":1}]}"""))
        assertNull(with("""{"widgets":[{"id":"i","type":"icon","x":0,"y":0,"w":1,"h":1}]}"""))
        assertNull(with("""{"widgets":[{"id":"i","type":"icon","x":0,"y":0,"w":1,"h":1,"options":{"icon":"home"}},{"id":"m","type":"image","x":0,"y":0,"w":1,"h":1,"options":{"media":"m_0123456789ab","fit":"cover"}}]}"""))
    }

    @Test fun compressedUpdatesKeepStatesLikeThePlayer() {
        val s = EntityStream()
        assertEquals(listOf("light.a"), s.apply(Json.parse("""{"a":{"light.a":{"s":"on","a":{"brightness":200,"friendly_name":"A"},"c":"x","lc":100}}}""").obj()))
        s.apply(Json.parse("""{"c":{"light.a":{"+":{"s":"off","lc":200,"a":{"color_mode":"onoff"}},"-":{"a":["brightness"]}}}}""").obj())
        val a = s.state("light.a")!!
        assertEquals("off", a["state"])
        assertEquals(200.0, a["last_changed"])
        assertTrue("friendly_name" in a["attributes"].obj() && "brightness" !in a["attributes"].obj())
        // the same whole state again (a new subscription, a reconnect) is not a change; a different one is (Dec 2026)
        val again = """{"a":{"light.a":{"s":"off","a":{"friendly_name":"A","color_mode":"onoff"},"c":"y","lc":200}}}"""
        assertEquals("the same state as whole, after the changes", emptyList<String>(), s.apply(Json.parse(again).obj()))
        assertEquals(emptyList<String>(), s.apply(Json.parse(again).obj()))
        assertEquals(listOf("light.a"), s.apply(Json.parse(again.replace("\"off\"", "\"on\"")).obj()))
        assertEquals(listOf("light.a"), s.apply(Json.parse("""{"r":["light.a"]}""").obj()))
        assertNull(s.state("light.a"))
    }

    // Roboto's metrics as fractions of the size (hhea ascender 1900, descender 500, x-height 1082, 2048 units per em)
    private val asc = 1900f / 2048; private val desc = 500f / 2048; private val xh = 1082f / 2048

    @Test fun textSitsInItsLineBoxTheCssWay() {
        // the clock: 86 px at line-height 1.0 starts about 7.4 px above its box (the font is taller than the line)
        org.junit.Assert.assertEquals(-7.4f, PaneLook.halfLeading(86f, 86 * asc, 86 * desc), 0.05f)
        // the date: 28 px at 1.2 starts a little below
        org.junit.Assert.assertEquals(0.4f, PaneLook.halfLeading(1.2f * 28, 28 * asc, 28 * desc), 0.05f)
    }

    @Test fun anIconSitsWhereVerticalAlignMiddlePutsIt() {
        // measured on the tested mirror: a 48 px icon in a 48 px line of 1.3 starts about 11 px down in the web player
        org.junit.Assert.assertEquals(10.9f, PaneLook.iconTop(48f, 1.3f, 48 * asc, 48 * desc, 48 * xh, 48f), 0.2f)
        // a big icon in small text: the line box grows, so it starts at the top
        org.junit.Assert.assertEquals(0f, PaneLook.iconTop(16f, 1.0f, 16 * asc, 16 * desc, 16 * xh, 96f), 0f)
    }

    private val fontList = Json.parse("""{
      "stacks": {"dm-serif-display": ["DM Serif Display", "Georgia", "serif"], "inter": ["Inter", "system-ui", "sans-serif"],
                 "nyt-masthead": ["GP Masthead", "GP Blackletter", "Georgia", "serif"]},
      "faces": {
        "DM Serif Display": [{"min": 400, "max": 400, "style": "normal", "files": {"400": "dm-400.ttf"}}],
        "Inter": [{"min": 300, "max": 300, "style": "normal", "files": {"300": "inter-300.ttf"}},
                  {"min": 400, "max": 400, "style": "normal", "files": {"400": "inter-400.ttf"}},
                  {"min": 600, "max": 600, "style": "normal", "files": {"600": "inter-600.ttf"}}],
        "gp-arimo": [{"min": 100, "max": 900, "style": "normal", "files": {"300": "arimo-300.ttf", "400": "arimo-400.ttf", "700": "arimo-700.ttf"}}],
        "GP Masthead": [{"min": 400, "max": 400, "style": "normal", "files": {"400": "masthead-400.ttf"}}]
      },
      "cover": {"masthead-400.ttf": [[65, 90], [97, 122]], "inter-400.ttf": [[32, 126]]}
    }""").obj()

    @Test fun theBrowsersFontIsPickedTheCssWay() {
        org.junit.Assume.assumeTrue("the public default font (Roboto)", PaneExtras.DEFAULT_FONT == null)
        val f = PaneFonts(fontList)
        org.junit.Assert.assertEquals(PaneFonts.Choice(null), f.resolve(null, 300, false))                  // Roboto, as before
        org.junit.Assert.assertEquals("dm-400.ttf", f.resolve("dm-serif-display", 300, false).file)         // only one weight: that one
        org.junit.Assert.assertEquals("inter-600.ttf", f.resolve("inter", 700, false).file)                 // above 500: look up, then down
        org.junit.Assert.assertEquals("inter-400.ttf", f.resolve("inter", 500, false).file)                 // 400-500: up to 500, then down
        org.junit.Assert.assertEquals("inter-300.ttf", f.resolve("inter", 200, false).file)                 // below 400: down, then up
        org.junit.Assert.assertEquals("arimo-300.ttf", f.resolve("arimo", 300, false).file)                 // a lookalike: gp-<id>
        assertTrue("a weight with no file", f.resolve("arimo", 500, false).problem != null)
        assertTrue("the browser would fake bold", f.resolve("dm-serif-display", 700, false).problem != null)
        assertTrue("the browser would fake italic", f.resolve("inter", 400, true).problem != null)
        assertTrue("no such font", f.resolve("lora", 400, false).problem != null)
    }

    @Test fun aMissingCharacterIsFineOnlyWhenBothSidesFallBackToRoboto() {
        val f = PaneFonts(fontList)
        assertTrue(f.covers("masthead-400.ttf", 'A'.code) && !f.covers("masthead-400.ttf", '7'.code))
        assertTrue(!f.fallsBackToRoboto("nyt-masthead"))      // the browser takes digits from GP Blackletter
        assertTrue(f.fallsBackToRoboto("inter"))              // the browser takes them from system-ui: Roboto, like Android
        assertTrue(f.covers("unknown.ttf", 0x1F600))          // a file the list does not describe: assumed complete
    }

    @Test fun nativeSupportUsesTheFontList() {
        val f = PaneFonts(fontList)
        fun with(style: String) = NativeSupport.problem(Json.parse("""{"widgets":[{"id":"t","type":"text","x":0,"y":0,"w":1,"h":1,"style":$style}]}""").obj(), f)
        assertNull(with("""{"font":"dm-serif-display"}"""))
        assertEquals("text: font 'lora' (no file for gp-lora)", with("""{"font":"lora"}"""), "an unknown font stays on the web player")
        assertTrue(with("""{"font":"inter","weight":400,"italic":true}""") != null)
        // a style rule's font counts too
        val ruled = NativeSupport.problem(Json.parse("""{"widgets":[{"id":"t","type":"text","x":0,"y":0,"w":1,"h":1,"style":{},
            "style_rules":[{"test":"is","value":"on","style":{"font":"lora"}}]}]}""").obj(), f)
        assertTrue(ruled != null)
    }

    @Test fun aMessagePicksTheSameLineAsThePlayer() {
        // the expected lines are the player's own picks (util.js seeded, run in node) for these times
        val four = mapOf("lines" to listOf("a", "b", "c", "d"))
        org.junit.Assert.assertEquals("a", PaneText.messageLine(1795557443629L, four, null))
        org.junit.Assert.assertEquals("d", PaneText.messageLine(1700000000000L, four, null))
        val seven = mapOf("lines" to listOf("0", "1", "2", "3", "4", "5", "6"), "rotate_minutes" to 5.0)
        org.junit.Assert.assertEquals("4", PaneText.messageLine(1795557443629L, seven, null))
        // an entity with a state wins; an unavailable one does not; prefix and suffix wrap whatever shows
        org.junit.Assert.assertEquals("> hi!", PaneText.messageLine(0L, four + mapOf("prefix" to "> ", "suffix" to "!"), "hi"))
        org.junit.Assert.assertEquals("a", PaneText.messageLine(1795557443629L, four, "unavailable"))
        org.junit.Assert.assertEquals("", PaneText.messageLine(0L, emptyMap(), null))
    }

    @Test fun warningsJudgeChecksLikeThePlayer() {
        fun st(v: String) = mapOf("state" to v)
        val door = mapOf("entity" to "binary_sensor.door", "bad" to listOf("on"))
        assertEquals("on", PaneRules.checkProblem(door, st("on")), "a bad state names itself")
        assertNull(PaneRules.checkProblem(door, st("off")))
        assertNull(PaneRules.checkProblem(door, st("unavailable")))                       // offline is not a warning by itself here
        val battery = mapOf("entity" to "sensor.b", "below" to 20.0)
        assertEquals("low", PaneRules.checkProblem(battery, st("12")), "below")
        assertNull(PaneRules.checkProblem(battery, st("unavailable")))                     // a number test only judges numbers
        assertNull(PaneRules.checkProblem(battery, st("012")))                             // a leading zero is text
        val plain = mapOf("entity" to "sensor.x")
        assertEquals("offline", PaneRules.checkProblem(plain, null), "a missing entity")
        assertEquals("offline", PaneRules.checkProblem(plain, st("unknown")), "unknown")
        val okList = mapOf("entity" to "lock.front", "ok" to listOf("locked"))
        assertEquals("unlocked", PaneRules.checkProblem(okList, st("unlocked")), "not one of the ok states")
        assertEquals(listOf(mapOf("entity" to "a.b")), PaneRules.asChecks(listOf("a.b", 5, mapOf("name" to "no entity"))))
        val night = mapOf("entity" to "x", "from" to "22:00", "to" to "06:00")
        assertTrue(PaneRules.checkInWindow(night, 23 * 60) && !PaneRules.checkInWindow(night, 12 * 60) && PaneRules.checkInWindow(plain, 0))
    }

    @Test fun theNewWidgetsAreNativeOnlyInTheLooksTheyDraw() {
        org.junit.Assume.assumeTrue("the public default font (Roboto)", PaneExtras.DEFAULT_FONT == null)
        fun with(w: String) = NativeSupport.problem(Json.parse("""{"widgets":[$w]}""").obj())
        assertNull(with("""{"id":"a","type":"entity_value","x":0,"y":0,"w":1,"h":1,"options":{"decimals":1,"show_label":false}}"""))
        assertNull(with("""{"id":"a","type":"entity_value","x":0,"y":0,"w":1,"h":1,"options":{"look":"tile"}}"""))
        assertNull(with("""{"id":"a","type":"entity_value","x":0,"y":0,"w":1,"h":1,"options":{"icon":"auto"}}"""))
        assertTrue(with("""{"id":"a","type":"entity_value","x":0,"y":0,"w":1,"h":1,"options":{"look":"poster"}}""") != null)
        assertNull(with("""{"id":"a","type":"status_summary","x":0,"y":0,"w":1,"h":1,"options":{"hide_when_ok":true}}"""))
        assertNull(with("""{"id":"a","type":"video","x":0,"y":0,"w":1,"h":1,"options":{"media":"m_1","sources":[]}}"""))
        assertTrue(with("""{"id":"a","type":"video","x":0,"y":0,"w":1,"h":1,"options":{"sources":["a.mp4"]}}""") != null)
        // the playoff series line (#20) is drawn natively, so turning it off keeps the pane native
        assertNull(with("""{"id":"a","type":"sports","x":0,"y":0,"w":1,"h":1,"options":{"layout":"rows","head_top":true,"show_series":false}}"""))
    }

    @Test fun aDashboardIsNativeWhenItNamesAView() {
        org.junit.Assume.assumeTrue("the public default font (Roboto)", PaneExtras.DEFAULT_FONT == null)
        fun with(o: String) = NativeSupport.problem(Json.parse("""{"widgets":[{"id":"d","type":"ha_dashboard","x":0,"y":0,"w":1000,"h":1000,"options":$o}]}""").obj())
        assertNull(with("""{"path":"dashboard-mirror/home","zoom":1.2,"hide_header":true,"transparent":false,"dark":true}"""))
        assertNull(with("""{"path":"/ang-day/"}"""))
        assertNull(with("""{"path":"lovelace/0"}"""))
        assertTrue("no view picked: the player's note", with("""{}""") != null)
        assertTrue(with("""{"path":null}""") != null)
        assertTrue("a bad address: the player's note", with("""{"path":"Not A Path!"}""") != null)
        assertTrue("an option the native dashboard does not know", with("""{"path":"a/b","shiny":true}""") != null)
        assertEquals("ang-day", PaneDashboard.cleanPath("/ang-day/"), "slashes at the ends go, like the player")
    }

    @Test fun oneHomeAssistantCardIsDrawnByVitroAsAPanelView() {
        org.junit.Assume.assumeTrue("the public default font (Roboto)", PaneExtras.DEFAULT_FONT == null)
        fun with(o: String) = NativeSupport.problem(Json.parse("""{"widgets":[{"id":"k","type":"ha_card","x":0,"y":0,"w":1000,"h":600,"options":$o}]}""").obj())
        assertNull(with("""{"card":{"type":"custom:mushroom-entity-card","entity":"light.desk"},"zoom":1.5,"fit":true,"transparent":true,"dark":true,"source":"dashboard-mirror/home"}"""))
        assertTrue("no card picked", with("""{}""") != null)
        assertTrue("a card without a type", with("""{"card":{"entity":"light.desk"}}""") != null)
        assertTrue("an option the native card does not know", with("""{"card":{"type":"tile"},"shiny":1}""") != null)
        val dash = PaneDashboard.cardDashboard(Json.parse("""{"card":{"type":"custom:button-card","template":"big"},"theme":"noctis",
            "templates":{"button_card_templates":{"big":{"size":"80%"}},"decluttering_templates":{"x":{}}}}""").obj())!!
        val view = (dash["views"] as List<*>).single().obj()
        assertEquals("panel", view["type"], "one card, the whole width")
        assertEquals("custom:button-card", (view["cards"] as List<*>).single().obj()["type"], "the card as it came")
        assertEquals("noctis", view["theme"], "the widget's theme on the view")
        assertEquals(setOf("big"), dash["button_card_templates"].obj().keys, "button-card's templates where it looks for them")
        assertTrue("decluttering-card isn't native: its templates are not passed", "decluttering_templates" !in dash)
        assertNull(PaneDashboard.cardDashboard(Json.parse("""{"card":{}}""").obj()))
    }

    @Test fun aSquareCardTooTallEvenAtTheSmallestZoomIsMadeNarrowerAsThePlayerDoes() {
        val min = PaneDashboard.MIN_FIT
        assertEquals(0.98f * 600 / 900, PaneDashboard.narrowNext(1f, 0, 900, min, 600)!!, 0.001f)            // 900 px in a 600 px box
        assertNull(PaneDashboard.narrowNext(1f, 0, 900, 1.2f, 600))                                          // a bigger zoom fit: nothing to do
        assertNull(PaneDashboard.narrowNext(1f, 0, 590, min, 600))                                           // it fits
        assertEquals(0.33f, PaneDashboard.narrowNext(0.4f, 900, 850, min, 300)!!, 0.001f)                   // never under a third
        assertNull(PaneDashboard.narrowNext(0.33f, 900, 850, min, 300))                                      // a third already: leave it
        assertEquals(1f, PaneDashboard.narrowNext(0.6f, 900, 905, min, 600)!!, 0f)                           // narrower made it no shorter: full width
    }

    @Test fun aSettledDashboardIsFittedAgainOnlyWhenItsHeightChanged() {
        assertTrue("the same height, even a too tall one", !PaneDashboard.refit(700, 701, 600, false))
        assertTrue("grew past the box", PaneDashboard.refit(560, 640, 600, false))
        assertTrue("shrank and left room", PaneDashboard.refit(560, 400, 600, false))
        assertTrue("already at its biggest", !PaneDashboard.refit(560, 400, 600, true))
        assertTrue("grew but still fits", !PaneDashboard.refit(530, 580, 600, false))
        assertTrue("not measured", !PaneDashboard.refit(560, -1, 600, false))
    }

    @Test fun weatherParticlesAreNative() {
        org.junit.Assume.assumeTrue("the public default font (Roboto)", PaneExtras.DEFAULT_FONT == null)
        fun with(o: String) = NativeSupport.problem(Json.parse("""{"widgets":[{"id":"fx","type":"weather_particles","x":0,"y":0,"w":1080,"h":1920,"options":$o}]}""").obj())
        assertNull(with("""{"effect":"auto","amount":"heavy","speed":"fast","slant":12,"lightning":false,"color":"#ffffff","opacity":60,"ground":true,
            "blowing":"seasonal","hemisphere":"south","sway":true,"frost":true}"""))
        assertTrue("an option the native widget does not know", with("""{"shiny":1}""") != null)
    }

    @Test fun customCardsVitroHasNoNativeVersionOfShareFourIslandPagesOnTheMirror() {
        // real HACS cards as people's dashboards hold them: apexcharts-card and power-flow-card-plus have no native version (island
        // pages), Mushroom and mini-graph-card do, and a stack Vitro draws natively counts the islands inside it
        val dash = dev.glassworks.engine.vitro.model.LovelaceParser.parseDashboard(org.json.JSONObject("""{"views":[{"cards":[
            {"type":"custom:apexcharts-card","series":[{"entity":"sensor.grid_power"}]},
            {"type":"custom:power-flow-card-plus","entities":{"grid":{"entity":"sensor.grid_power"},"solar":{"entity":"sensor.solar_power"}}},
            {"type":"custom:mushroom-light-card","entity":"light.desk"},
            {"type":"custom:mini-graph-card","entities":["sensor.outside_temperature"]},
            {"type":"vertical-stack","cards":[{"type":"tile","entity":"light.desk"},{"type":"custom:apexcharts-card","series":[{"entity":"sensor.load"}]}]}]}]}"""))
        val pages = dev.glassworks.engine.vitro.compat.IslandBudget.islandCount(dash.views.single(), dev.glassworks.engine.vitro.compat.IslandScripts.ANY)
        assertEquals(3, pages)
        assertEquals(4, PaneIsland.VitroPages.budget(emptyList(), critical = false), "the first dashboard on the mirror")
        assertEquals(1, PaneIsland.VitroPages.budget(listOf(pages), critical = false), "the next one gets what is left")
        assertEquals(0, PaneIsland.VitroPages.budget(listOf(3, 2), critical = false), "never below none")
        assertEquals(0, PaneIsland.VitroPages.budget(emptyList(), critical = true), "memory stayed critical: none (the view goes to a box, which shows paused)")
        // the island budget Vitro reads before it opens a view: over it, HA's frontend draws the view in a box
        assertNull(dev.glassworks.engine.vitro.compat.IslandBudget.reason(pages, 4))
        assertTrue(dev.glassworks.engine.vitro.compat.IslandBudget.reason(pages, 1) != null)
    }

    @Test fun aWidgetTheNativeCodeCantDrawGoesInABrowserBox() {
        org.junit.Assume.assumeTrue("the public default font (Roboto)", PaneExtras.DEFAULT_FONT == null)
        val pane = Json.parse("""{"widgets":[{"id":"c","type":"clock","x":0,"y":0,"w":1,"h":1},
            {"id":"v","type":"entity_value","x":0,"y":0,"w":1,"h":1,"options":{"look":"poster"}}]}""").obj()
        assertTrue("not exactly native", NativeSupport.problem(pane) != null)
        assertNull(NativeSupport.paneProblem(pane))                                   // but native, with one box
        assertEquals(setOf("v"), NativeSupport.islands(pane).keys)
        val grows = Json.parse("""{"widgets":[{"id":"v","type":"entity_value","x":0,"y":0,"w":1,"h":1,"auto_height":true,"options":{"look":"poster"}}]}""").obj()
        assertTrue("a box can't tell the layout its height", NativeSupport.paneProblem(grows) != null)
        assertTrue("a pane setting still needs the web player", NativeSupport.paneProblem(Json.parse("""{"shiny":1,"widgets":[]}""").obj()) != null)
        assertNull(NativeSupport.paneProblem(Json.parse("""{"canvas":{"width":1080,"height":1920},"widgets":[]}""").obj()))
        assertTrue("a wide pane goes to the web player",
            NativeSupport.paneProblem(Json.parse("""{"canvas":{"width":1920,"height":1080},"widgets":[]}""").obj()) != null)
        assertNull("fades stay native (PaneView.fadeMs)", NativeSupport.paneProblem(Json.parse("""{"motion":{"widgets":"fade","fade_s":1.2},"widgets":[]}""").obj()))
        assertNull("the burn-in saver drifts natively (PaneDrift)", NativeSupport.paneProblem(Json.parse("""{"burn_in_saver":true,"widgets":[]}""").obj()))
        assertEquals(0f to 0f, PaneDrift.at(0))
        assertEquals(6f to 0f, PaneDrift.at(PaneDrift.LAP_MS / 4))
        assertEquals(6f to 6f, PaneDrift.at(PaneDrift.LAP_MS / 2))
        assertEquals(0f to 6f, PaneDrift.at(PaneDrift.LAP_MS * 3 / 4))
        assertEquals(3f to 0f, PaneDrift.at(PaneDrift.LAP_MS / 8))
    }

    @Test fun aDashboardFitsTheBiggestSizeThatShowsItAll() {
        // a short view fits at the biggest size at once
        val short = PaneDashboard.FitSearch(2f, 1920)
        assertEquals(2f, short.next(2f, 1200), 0.001f); assertTrue(short.done)
        // a long view: 3000 px at 2x, about 1500 px at 1x (a column more), settles between, never above the box
        val long = PaneDashboard.FitSearch(2f, 1920)
        var z = 2f
        val heightAt = { zoom: Float -> (1500 * zoom).toInt() }      // grows with the size, as the cards get bigger
        while (!long.done) z = long.next(z, heightAt(z))
        assertTrue("fits", heightAt(z) <= 1920); assertTrue("as big as it can", z >= 1.2f)
        // too long even at the smallest: the smallest, cut off at the bottom
        val huge = PaneDashboard.FitSearch(2f, 1920)
        z = 2f
        while (!huge.done) z = huge.next(z, (6000 * z).toInt())
        assertEquals(PaneDashboard.MIN_FIT, z, 0.001f)
    }

    @Test fun anIslandLoadsThePlayerForOneWidget() {
        val u = PaneIsland.url("http://ha.local:8123/glass_panes/player/index.html?display=mirror&kiosk=1&pane=old&tokenkey=k", "morning", "cam_1", "tok.en")
        assertEquals("http://ha.local:8123/glass_panes/player/index.html?display=mirror&tokenkey=k&pane=morning&island=cam_1#t=tok.en", u)
        assertNull(PaneIsland.url("not a page", "p", "w", ""))
    }

    @Test fun textAndTimesReadLikeTheBrowser() {
        assertEquals("72° Sunny · 75/60", PaneText.collapse("72° Sunny  ·  75/60"), "runs of spaces are one")
        assertEquals("a b", PaneText.collapse("  a\n\t b  "), "newlines too, none at the ends")
        val now = 1795557443629L                                   // Tue Nov 24 2026, 3:57 pm in Chicago
        assertEquals(1795500000000L, PaneText.dayStart(now, 0, "America/Chicago"), "today's midnight in the display's zone")
        assertEquals(1795586400000L, PaneText.dayStart(now, 1, "America/Chicago"), "tomorrow's")
        assertEquals("3:57", PaneText.shortTime(now, "America/Chicago"), "short time")
        assertEquals("15:57", PaneText.time24(now, "America/Chicago"), "24 h")
    }

    private fun assertEquals(expected: Any?, actual: Any?, message: String) = org.junit.Assert.assertEquals(message, expected, actual)
}
