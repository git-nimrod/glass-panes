package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSwitchTest {
    @Test fun `the select naming the pane on its way is left to that load`() {
        val l = LocalSwitch()
        l.begin("house")
        assertTrue(l.hears("house"))
        assertTrue(l.end("house"))
        assertFalse(l.hears("house"))                 // loaded: from here on the select counts again
    }

    @Test fun `another pane chosen meanwhile is not left`() {
        val l = LocalSwitch()
        l.begin("house")
        assertFalse(l.hears("morning"))
        assertFalse(l.end("house"))
    }

    @Test fun `a newer swipe replaces the one on its way`() {
        val l = LocalSwitch()
        l.begin("house"); l.hears("house"); l.begin("morning")
        assertFalse(l.wanted("house"))
        assertFalse(l.end("house"))
        assertTrue(l.wanted("morning"))
        assertFalse(l.end("morning"))                 // the word about house does not count for morning
    }

    @Test fun `swiped back to the pane on screen`() {
        val l = LocalSwitch()
        l.begin("house"); l.drop()
        assertFalse(l.wanted("house"))
        assertFalse(l.end("house"))
    }
}
