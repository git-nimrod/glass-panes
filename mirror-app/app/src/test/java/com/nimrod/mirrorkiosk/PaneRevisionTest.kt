package com.nimrod.mirrorkiosk

import com.nimrod.mirrorkiosk.pane.PaneRevision
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A pane saved while it is on screen is loaded again; nothing else reloads it. */
class PaneRevisionTest {
    @Test fun anotherPaneIsLoaded() = assertTrue(PaneRevision.reload("house", "mirror", "abc", "abc"))
    @Test fun theSamePaneSavedAgainIsReloaded() = assertTrue(PaneRevision.reload("mirror", "mirror", "def", "abc"))
    @Test fun theSameRevisionIsNotReloaded() = assertFalse(PaneRevision.reload("mirror", "mirror", "abc", "abc"))
    @Test fun aJustLoadedPaneWaitsForItsFirstRevision() = assertFalse(PaneRevision.reload("mirror", "mirror", "abc", null))
    @Test fun anOlderHomeAssistantWithoutRevisionsChangesNothing() = assertFalse(PaneRevision.reload("mirror", "mirror", null, null))
}
