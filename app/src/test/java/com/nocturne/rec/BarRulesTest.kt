package com.nocturne.rec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BarRulesTest {
    private val sh = 2424
    private val area = Area(0, 152, 1080, 2298)
    private val w = 168
    private val h = 336

    private fun canShow(sdk: Int, canFloat: Boolean = true, screenReader: Boolean = false) =
        BarRules.canShow(sdk, canFloat, screenReader)

    @Test fun onlyTestedAndroidVersionsGetTheBar() {
        assertTrue(canShow(37))
        for (sdk in (29..36) + (38..40)) assertFalse("API $sdk was not tested on a phone", canShow(sdk))
        assertFalse("no permission to float", canShow(37, canFloat = false))
    }

    // Android 12 to 13: the picture Android takes for the turn animation shows the bar, and that picture is recorded.
    @Test fun noBarWhereAScreenTurnWouldRecordIt() {
        for (sdk in 31..33) assertFalse("API $sdk", canShow(sdk))
    }

    // Android draws the screen reader's focus frame into the bar's window, where the video sees it.
    @Test fun noBarWithAScreenReader() {
        assertFalse(canShow(37, screenReader = true))
    }

    // The bar can appear right where the red record button was: the second tap of a double tap must not pause or stop.
    @Test fun doubleTapOnTheRecordButtonPressesNothing() {
        assertFalse("just before the bar was there", BarRules.acceptsPress(downAt = 9_990, shownAt = 10_000, doubleTapMs = 300))
        assertFalse(BarRules.acceptsPress(downAt = 10_150, shownAt = 10_000, doubleTapMs = 300))
        assertTrue(BarRules.acceptsPress(downAt = 10_300, shownAt = 10_000, doubleTapMs = 300))
    }

    @Test fun touchTargetsAreBigEnough() {
        assertTrue("two buttons on top of each other", BarRules.BAR_W >= 48 && BarRules.BAR_H / 2 >= 48)
    }

    @Test fun draggingAcrossTheMiddleSwitchesTheSide() {
        assertTrue(BarRules.onRight(1000f, area))
        assertTrue(BarRules.onRight(541f, area))
        assertFalse(BarRules.onRight(539f, area))
        // Landscape with a camera cutout on the left: the middle of the allowed area counts.
        assertFalse(BarRules.onRight(1220f, Area(152, 63, 2298, 1080)))
    }

    @Test fun sitsAtTheEdgeAndStaysInsideTheArea() {
        assertEquals(1080 - w to 1000 - h / 2, BarRules.place(true, 1000, w, h, area))
        assertEquals(0 to 1000 - h / 2, BarRules.place(false, 1000, w, h, area))
        assertEquals("below the status bar", 152, BarRules.place(true, 0, w, h, area).second)
        assertEquals("above the nav bar", 2298 - h, BarRules.place(true, sh, w, h, area).second)
        assertEquals("beside the cutout", 152, BarRules.place(false, 500, w, h, Area(152, 63, 2298, 1080)).first)
    }

    private fun startTop(bubble: Area?) = BarRules.start(null, sh, w, h, area, bubble).second - h / 2

    @Test fun firstSpotDoesNotCoverTheBubble() {
        val free = startTop(null)
        assertTrue(free >= area.top && free + h <= area.bottom)
        assertEquals("bubble lower down", free, startTop(Area(702, 1212, 1026, 1536)))
        assertEquals("bubble at the other edge", free, startTop(Area(0, free, 324, free + 324)))
        for (top in area.top..area.bottom - 324 step 7) {
            val b = Area(756, top, 1080, top + 324)
            val y = startTop(b)
            assertTrue("bubble at $top, bar at $y", y + h <= b.top || y >= b.bottom)
            assertTrue("bar at $y", y >= area.top && y + h <= area.bottom)
        }
    }

    private fun firstSpotCovers(sh: Int, a: Area, bubble: Area): Boolean {
        val (right, center) = BarRules.start(null, sh, w, h, a, bubble)
        val (x, y) = BarRules.place(right, center, w, h, a)
        return x < bubble.right && x + w > bubble.left && y < bubble.bottom && y + h > bubble.top
    }

    // Phone held sideways: a bubble at the right edge can leave no room for the bar above or below it.
    @Test fun firstSpotDoesNotCoverTheBubbleSideways() {
        val sideways = Area(142, 63, 2361, 1080)
        val big = Area(1605, 324, 2361, 1080)
        assertFalse("big bubble in the corner", firstSpotCovers(1080, sideways, big))
        assertFalse("left edge", BarRules.start(null, 1080, w, h, sideways, big).first)
        assertTrue("a remembered edge stays", BarRules.start(true to 0.5f, 1080, w, h, sideways, big).first)
        for ((screenH, a) in listOf(1080 to sideways, sh to area)) {
            val most = minOf(a.right - a.left, a.bottom - a.top)
            for (d in 108..most step 27) for (x in a.left..a.right - d step 27) for (y in a.top..a.bottom - d step 9) {
                val b = Area(x, y, x + d, y + d)
                assertFalse("$b in $a", firstSpotCovers(screenH, a, b))
            }
        }
    }

    @Test fun hugeBubbleStillGivesASpotOnScreen() {
        val y = startTop(Area(0, 152, 1080, 2298))
        assertTrue("$y", y >= area.top && y + h <= area.bottom)
    }

    @Test fun rememberedSpotIsUsedAndBadOnesAreNot() {
        assertEquals(true to 1212, BarRules.start(true to 0.5f, sh, w, h, area, Area(756, 1100, 1080, 1424)))
        assertEquals(false to 1212, BarRules.start(false to 0.5f, sh, w, h, area, null))
        for (bad in listOf(Float.NaN, -1f, 2f, Float.POSITIVE_INFINITY)) {
            assertEquals("$bad", BarRules.start(null, sh, w, h, area, null), BarRules.start(true to bad, sh, w, h, area, null))
        }
    }

    // Older versions saved the center of a much smaller handle, which could sit closer to the top or bottom.
    @Test fun anOldHandleSpotStillShowsTheWholeBar() {
        for (center in listOf(area.top + 84, area.bottom - 84)) {
            val (right, c) = BarRules.start(true to center / sh.toFloat(), sh, w, h, area, null)
            val y = BarRules.place(right, c, w, h, area).second
            assertTrue("handle at $center, bar at $y", y >= area.top && y + h <= area.bottom)
        }
    }
}
