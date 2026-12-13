package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardTest {
    @Test fun mirror11IsFoundByItsDeviceName() {
        assertTrue(Board.isMirror11("mirror_v1_1"))
        assertEquals("mirror_v1_1", Board.statusName("mirror_v1_1", "imx8mm"))
    }

    @Test fun everythingElseKeepsItsBoardName() {
        assertFalse(Board.isMirror11("msm8916_64"))
        assertFalse(Board.isMirror11(null))
        assertEquals("MSM8916", Board.statusName("msm8916_64", "MSM8916"))
        assertEquals(null, Board.statusName(null, null))
    }
}
