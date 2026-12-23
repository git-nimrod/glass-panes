package com.nimrod.mirrorkiosk.pane

import com.nimrod.mirrorkiosk.pane.BoxWatch.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoxWatchTest {
    private fun at(plan: List<Pair<Int, Step>>, s: Step): Int = plan.take(plan.indexOfFirst { it.second == s } + 1).sumOf { it.first }

    @Test fun aBoxThatShowedBeforeIsHelpedWithinSeconds() {
        val p = BoxWatch.plan(shownBefore = true, plain = false, canReopen = true)
        assertEquals(listOf(Step.LOOK, Step.SURFACE, Step.RELOAD, Step.REOPEN, Step.LOOK), p.map { it.second })
        assertTrue("a new surface within 10 s of the screen coming on", at(p, Step.SURFACE) <= 10)
    }

    @Test fun aNewPageGetsAMinuteBeforeItIsLoadedAgain() {
        val p = BoxWatch.plan(shownBefore = false, plain = false, canReopen = true)
        assertEquals("the first look is harmless", Step.LOOK, p.first().second)
        assertTrue(p.first().first <= 10)
        assertTrue("Home Assistant's frontend is slow on this board", at(p, Step.RELOAD) >= 60)
        assertTrue("the last try is checked too", p.last().second == Step.LOOK)
    }

    @Test fun aCardThatIsEmptyOnPurposeIsNotLoadedOverAndOver() {
        for (before in listOf(true, false))
            assertTrue(BoxWatch.plan(before, plain = true, canReopen = true).all { it.second == Step.LOOK || it.second == Step.SURFACE })
    }

    @Test fun vitroPagesAreNeverStartedOverFromHere() =
        assertFalse(BoxWatch.plan(shownBefore = true, plain = false, canReopen = false).any { it.second == Step.REOPEN })

    @Test fun everyBoxHearsTheScreenGoDarkAndComeBack() {
        val heard = mutableListOf<Boolean>()
        val box: (Boolean) -> Unit = { heard.add(it) }
        try {
            BoxScreen.add(box)
            BoxScreen.set(true)                        // nothing changed, nothing said
            BoxScreen.set(false); BoxScreen.set(false)
            BoxScreen.set(true)
            assertEquals(listOf(true, false, true), heard)
            BoxScreen.remove(box)
            BoxScreen.set(false)
            assertEquals("a closed box hears nothing", 3, heard.size)
            BoxScreen.add(box)
            assertEquals("a box made in the dark knows it", false, heard.last())
        } finally { BoxScreen.remove(box); BoxScreen.set(true) }
    }

    @Test fun oneColourIsNoPicture() {
        val black = 0xFF000000.toInt()
        assertTrue(BoxWatch.flat(IntArray(1080) { black }, black))
        assertTrue("a shade off is still nothing", BoxWatch.flat(IntArray(1080) { 0xFF040404.toInt() }, black))
        assertFalse("one thin dim stroke is a picture", BoxWatch.flat(IntArray(1080) { if (it == 700) 0xFF2A2A2A.toInt() else black }, black))
    }
}
