package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** App 1.3.2: the native renderer counts as "drawing" before its first pane, so a failed connect then must still count. */
class CantReachTest {
    @Test fun beforeTheFirstPaneAFailedConnectCounts() = assertTrue(NativePaneHost.cantReach(drawing = true, shownOnce = false))
    @Test fun handedToTheWebPlayerItCounts() = assertTrue(NativePaneHost.cantReach(drawing = false, shownOnce = true))
    @Test fun aDrawnPaneOnScreenDoesNot() = assertFalse(NativePaneHost.cantReach(drawing = true, shownOnce = true))
}
