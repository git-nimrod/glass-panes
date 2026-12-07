package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** PaneFormat (format.js describe) gives the player's own answers for the shared cases (the expected answers are made by the player). */
class PaneFormatTest {
    private fun resource(name: String) = File(javaClass.classLoader!!.getResource("pane/$name")!!.toURI()).readText()

    @Test fun everySharedCaseReadsLikeThePlayer() {
        val words = listOf("src/main/assets/state-words.json", "app/src/main/assets/state-words.json").map { File(it) }.first { it.isFile }
        val f = PaneFormat(Json.parse(words.readText()).obj())
        val doc = Json.parse(resource("format.cases.json")).obj()
        val now = (doc["now"] as Double).toLong()
        val expected = Json.parse(resource("format.expected.json")).obj()["results"].list().map { it.obj() }
        doc["cases"].list().map { it.obj() }.forEachIndexed { i, c ->
            val o = c["opts"].obj()
            val shown = f.describe(c["raw"], PaneFormat.Options(o.str("domain"), o.str("deviceClass"), o.str("format"), o.num("decimals")?.toInt(),
                o["thousands"] as? Boolean, o["rawState"] == true, o.str("durationUnit"), o.str("zone")), now)
            val want = expected[i]
            assertEquals("case $i ${c["raw"]}: text", want["text"], shown.text)
            assertEquals("case $i ${c["raw"]}: number", want["n"] as? Double, if (shown.n.isNaN()) null else shown.n)
        }
    }

    /** Public issue #29: the mirror shows a state with line breaks on one line, like the player's CSS (white-space: normal). */
    @Test fun lineBreaksReadLikeThePlayer() {
        assertEquals("Mon · Cloudy · 48° / 38°", PaneFormat.cssText("Mon · Cloudy ·\n48° /\n38°"))
        assertEquals("a b c", PaneFormat.cssText("  a\r\n\tb   c \n"))
        assertEquals("", PaneFormat.cssText("\n \n"))
        assertEquals("12\u00A0kWh", PaneFormat.cssText("12\u00A0kWh"))
        assertEquals("\u00A0x\u00A0", PaneFormat.cssText(" \u00A0x\u00A0\n"))
    }
}
