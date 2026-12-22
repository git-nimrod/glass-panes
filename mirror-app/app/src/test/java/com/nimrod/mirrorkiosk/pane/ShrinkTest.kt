package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Public issue #28: logos are shrunk in halves to their drawn size, not in one jagged step. */
class ShrinkTest {
    @Test fun aBigLogoIsHalvedThenFinishedAtItsSize() {
        // ESPN's 500 px logo, decoded at 250 px, drawn at 46 px (font size 19, rows layout)
        assertEquals(listOf(125 to 125, 62 to 62, 46 to 46), Shrink.steps(250, 250, 46, 46))
        // no step ever shrinks by more than half (give or take the odd pixel when a side is odd)
        var w = 250
        for ((sw, _) in Shrink.steps(250, 250, 46, 46)) { assertTrue("$w -> $sw", sw * 2 + 1 >= w); w = sw }
    }

    @Test fun anExactHalfNeedsNoLastStep() {
        assertEquals(listOf(100 to 100, 50 to 50), Shrink.steps(200, 200, 50, 50))
    }

    @Test fun aSmallShrinkIsOneStep() {
        assertEquals(listOf(46 to 46), Shrink.steps(60, 60, 46, 46))
    }

    @Test fun nothingGrowsOrStaysTheSame() {
        assertEquals(emptyList<Pair<Int, Int>>(), Shrink.steps(46, 46, 46, 46))
        assertEquals(emptyList<Pair<Int, Int>>(), Shrink.steps(30, 30, 46, 46))
        assertEquals(emptyList<Pair<Int, Int>>(), Shrink.steps(0, 0, 46, 46))
        assertEquals(emptyList<Pair<Int, Int>>(), Shrink.steps(250, 250, 0, 0))
    }

    @Test fun aWideLogoStopsHalvingWhenItsShortSideWould() {
        // 400 x 200 into 58 x 29: halves while both sides stay at least twice the goal
        assertEquals(listOf(200 to 100, 100 to 50, 58 to 29), Shrink.steps(400, 200, 58, 29))
    }

    @Test fun containKeepsTheShape() {
        assertEquals(46 to 46, Shrink.contain(250, 250, 46))
        assertEquals(46 to 23, Shrink.contain(400, 200, 46))
        assertEquals(23 to 46, Shrink.contain(200, 400, 46))
        assertEquals(46 to 1, Shrink.contain(5000, 10, 46))
        assertEquals(46 to 46, Shrink.contain(0, 0, 46))
    }

    @Test fun aBigPhotoIsDecodedNoBiggerThanNeeded() {
        // a 4000 x 3000 camera photo shown 600 px wide: 1000 x 750, not the full 48 MB
        assertEquals(4, Shrink.sample(4000, 3000, 640, 0))
        // both sides must stay at least the goal
        assertEquals(2, Shrink.sample(4000, 3000, 640, 1000))
        assertEquals(1, Shrink.sample(500, 500, 640, 640))
        assertEquals(1, Shrink.sample(1279, 1279, 640, 640))
        assertEquals(2, Shrink.sample(1280, 1280, 640, 640))
    }

    @Test fun noGoalMeansNoShrink() {
        assertEquals(1, Shrink.sample(4000, 3000, 0, 0))
        assertEquals(1, Shrink.sample(0, 0, 46, 46))
    }
}

/** The playing bars: ten steps a second, the same heights as player.css's gp-eq keyframes. */
class EqBarsTest {
    private val css = listOf(0.25f, 0.328f, 0.514f, 0.736f, 0.922f, 1f, 0.922f, 0.736f, 0.514f, 0.328f)

    @Test fun theFirstBarFollowsTheKeyframes() {
        for (i in 0 until 30) assertEquals(css[i % 10], EqBars.level(i.toLong(), 0), 0.001f)
    }

    @Test fun theOthersRunAheadByTheirDelay() {
        for (i in 0 until 10) {
            assertEquals(css[(i + 3) % 10], EqBars.level(i.toLong(), 1), 0.001f)
            assertEquals(css[(i + 6) % 10], EqBars.level(i.toLong(), 2), 0.001f)
            assertEquals(css[(i + 2) % 10], EqBars.level(i.toLong(), 3), 0.001f)
        }
    }

    @Test fun aMirrorUpForMonthsStillCounts() {
        assertEquals(EqBars.level(7, 1), EqBars.level(10_000_000_007L, 1), 0f)
    }
}
