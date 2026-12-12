package com.nocturne.rec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinchMathTest {
    private fun full(sw: Int, sh: Int) = Area(0, 0, sw, sh)
    // A 1080x2424 phone in portrait: status bar 152 px, 3-button nav bar 126 px.
    private val phone = PinchMath.area(1080, 2424, 0, 152, 0, 126)

    @Test fun diameterFollowsFingerSpread() {
        // Fingers twice as far apart: bubble twice as big.
        assertEquals(324, PinchMath.diameter(162, 200f, 400f, 162, 648))
        // Fingers half as far apart: half size.
        assertEquals(162, PinchMath.diameter(324, 400f, 200f, 162, 648))
    }

    @Test fun diameterStaysInLimits() {
        assertEquals(162, PinchMath.diameter(200, 400f, 100f, 162, 648))
        assertEquals(648, PinchMath.diameter(500, 100f, 400f, 162, 648))
    }

    @Test fun diameterSurvivesZeroStartSpan() {
        assertEquals(648, PinchMath.diameter(300, 0f, 50f, 162, 648))
    }

    @Test fun recenterKeepsCenter() {
        // Center at 500 stays at 500: 400 + 200/2 = 500, 300 + 400/2 = 500.
        assertEquals(300, PinchMath.recenter(400, 200, 400, 0, 1080))
    }

    @Test fun recenterKeepsBubbleOnScreen() {
        assertEquals(0, PinchMath.recenter(10, 100, 400, 0, 1080))
        assertEquals(680, PinchMath.recenter(900, 180, 400, 0, 1080))
        assertEquals(0, PinchMath.recenter(50, 100, 1200, 0, 1080))
    }

    // B13: tap-grow near the right edge is pushed left by the clamp; tap-shrink must land where it started.
    @Test fun growThenShrinkReturnsToStart() {
        val x0 = 900
        val grown = PinchMath.toggled(x0, 180, 400, 0, 1080, null)
        assertEquals(680, grown)
        assertEquals(x0, PinchMath.toggled(grown, 400, 180, 0, 1080, x0))
    }

    @Test fun shrinkWithoutSavedPositionRecenters() {
        assertEquals(PinchMath.recenter(300, 400, 180, 0, 1080), PinchMath.toggled(300, 400, 180, 0, 1080, null))
    }

    @Test fun shrinkToSavedPositionStaysOnScreen() {
        // Screen got smaller (rotation) while big: the saved spot is pulled back inside.
        assertEquals(900, PinchMath.toggled(500, 400, 180, 0, 1080, 1000))
    }

    // B4: landscape 2424x1080, bubble 648 px (60% of 1080): must start fully on screen.
    @Test fun startPositionIsOnScreen() {
        val (x, y) = PinchMath.start(2424, 1080, 648, full(2424, 1080))
        assertEquals(2424 - 648 - 2424 / 20, x)
        assertEquals(1080 - 648, y)
    }

    @Test fun startPositionPortraitUnchanged() {
        assertEquals(Pair(1080 - 324 - 54, 1212), PinchMath.start(1080, 2424, 324, full(1080, 2424)))
    }

    // Remembered bubble spot: saved as the bubble center in fractions of the screen.
    @Test fun spotRoundTripPortrait() {
        val (fx, fy) = PinchMath.posToSpot(200, 1500, 162, 1080, 2424)
        assertEquals((200 + 81f) / 1080, fx, 1e-6f)
        assertEquals((1500 + 81f) / 2424, fy, 1e-6f)
        assertEquals(Pair(200, 1500), PinchMath.spotToPos(fx, fy, 1080, 2424, 162, full(1080, 2424)))
    }

    @Test fun spotRoundTripEveryPixelPortrait() {
        for (x in 0..(1080 - 162)) {
            val (fx, fy) = PinchMath.posToSpot(x, x, 162, 1080, 2424)
            assertEquals(Pair(x, x), PinchMath.spotToPos(fx, fy, 1080, 2424, 162, full(1080, 2424)))
        }
    }

    @Test fun sameSpotLandsInSameRelativePlaceInLandscape() {
        // Saved in portrait, center at 25% across and 75% down.
        val (fx, fy) = PinchMath.posToSpot(270 - 81, 1818 - 81, 162, 1080, 2424)
        assertEquals(0.25f, fx, 1e-6f)
        assertEquals(0.75f, fy, 1e-6f)
        val (x, y) = PinchMath.spotToPos(fx, fy, 2424, 1080, 162, full(2424, 1080))
        assertEquals(606 - 81, x) // center 0.25 * 2424 = 606
        assertEquals(810 - 81, y) // center 0.75 * 1080 = 810
        assertTrue(x >= 0 && x + 162 <= 2424 && y >= 0 && y + 162 <= 1080)
    }

    @Test fun spotNearEdgeIsClampedFullyOnScreen() {
        // Saved at the bottom-right corner in portrait; a bigger bubble in landscape must still fit.
        val (fx, fy) = PinchMath.posToSpot(1080 - 162, 2424 - 162, 162, 1080, 2424)
        assertEquals(Pair(2424 - 648, 1080 - 648), PinchMath.spotToPos(fx, fy, 2424, 1080, 648, full(2424, 1080)))
        // Bubble wider than the screen: left/top edge 0.
        assertEquals(Pair(0, 0), PinchMath.spotToPos(0.5f, 0.5f, 100, 100, 200, full(100, 100)))
    }

    @Test fun noSavedSpotUsesDefaultStart() {
        assertEquals(PinchMath.start(1080, 2424, 324, full(1080, 2424)), PinchMath.spotToPos(null, null, 1080, 2424, 324, full(1080, 2424)))
        assertEquals(PinchMath.start(2424, 1080, 648, full(2424, 1080)), PinchMath.spotToPos(null, null, 2424, 1080, 648, full(2424, 1080)))
        // Only one of the two keys present counts as no saved spot.
        assertEquals(PinchMath.start(1080, 2424, 324, full(1080, 2424)), PinchMath.spotToPos(0.1f, null, 1080, 2424, 324, full(1080, 2424)))
    }

    @Test fun bigAndSmallBubbleWithSameCenterGiveSameSpot() {
        // Big 400 px at 300 and small 180 px at 410 share center 500: same saved spot.
        assertEquals(PinchMath.posToSpot(300, 300, 400, 1080, 2424), PinchMath.posToSpot(410, 410, 180, 1080, 2424))
    }

    // B18: the allowed area is the screen minus the bars, in screen pixels.
    @Test fun areaLeavesOutSystemBars() {
        assertEquals(Area(0, 152, 1080, 2298), phone)
        // Landscape: cutout 152 px on the left, nav bar 126 px on the right, status bar on top.
        assertEquals(Area(152, 63, 2424 - 126, 1080), PinchMath.area(2424, 1080, 152, 63, 126, 0))
    }

    // B18: drag a 648 px bubble far past the bottom: it stops above the nav bar, not 152 px below the screen.
    @Test fun dragToBottomStaysAboveNavBar() {
        assertEquals(2298 - 648, PinchMath.clamp(2400, 648, phone.top, phone.bottom))
        assertEquals(152, PinchMath.clamp(-50, 648, phone.top, phone.bottom))
        assertEquals(1080 - 648, PinchMath.clamp(2000, 648, phone.left, phone.right))
    }

    // B18: pinch / grow near the bottom keeps the bubble above the nav bar.
    @Test fun growAtBottomStaysAboveNavBar() {
        assertEquals(2298 - 900, PinchMath.recenter(2298 - 648, 648, 900, phone.top, phone.bottom))
        assertEquals(2298 - 900, PinchMath.toggled(2298 - 648, 648, 900, phone.top, phone.bottom, null))
    }

    // B18: the spot saved by the old build at the bottom (y=0.866, real frame 152 px lower) starts above the nav bar.
    @Test fun savedBottomSpotStartsInsideArea() {
        val (x, y) = PinchMath.spotToPos(0.7f, 0.86633664f, 1080, 2424, 648, phone)
        assertEquals(1080 - 648, x)
        assertEquals(2298 - 648, y)
    }

    // B18: default start and a saved top-left spot are inside the area too.
    @Test fun startAndTopSpotInsideArea() {
        val (sx, sy) = PinchMath.start(1080, 2424, 648, phone)
        assertTrue(sx >= 0 && sx + 648 <= 1080 && sy >= 152 && sy + 648 <= 2298)
        assertEquals(Pair(0, 152), PinchMath.spotToPos(0f, 0f, 1080, 2424, 648, phone))
    }

    // B18: the saved spot is where the bubble really is (screen pixels), so it comes back at the same place.
    @Test fun spotRoundTripInsideArea() {
        for (y in phone.top..(phone.bottom - 648)) {
            val (fx, fy) = PinchMath.posToSpot(432, y, 648, 1080, 2424)
            assertEquals(Pair(432, y), PinchMath.spotToPos(fx, fy, 1080, 2424, 648, phone))
        }
    }

    // B19: a bad saved spot (NaN, infinite, out of 0..1) counts as no spot: default start, no crash.
    @Test fun badSavedSpotUsesDefaultStart() {
        val start = PinchMath.start(1080, 2424, 324, phone)
        for ((fx, fy) in listOf(Float.NaN to 0.5f, 0.5f to Float.NaN, Float.POSITIVE_INFINITY to 0.5f,
                0.5f to Float.NEGATIVE_INFINITY, -1f to -1f, 5f to 5f, 0.5f to 1.01f)) {
            assertEquals("spot $fx,$fy", start, PinchMath.spotToPos(fx, fy, 1080, 2424, 324, phone))
        }
        // The edges themselves are fine.
        assertEquals(Pair(1080 - 324, 2298 - 324), PinchMath.spotToPos(1f, 1f, 1080, 2424, 324, phone))
    }

    // B20: landscape area 152..2298 x 63..1080 (1017 px tall): react size 95% of 1080 = 1026 px must shrink to fit.
    private val land = Area(152, 63, 2298, 1080)

    @Test fun bigBubbleFitsLandscapeArea() {
        val d = PinchMath.fit(BubbleSize.px(BubbleSize.BIG_MAX, 1080), land)
        assertTrue("d=$d", d <= 1017)
        assertEquals(1017, d)
        // At the bottom edge it is fully inside the area.
        val y = PinchMath.clamp(5000, d, land.top, land.bottom)
        assertTrue("y=$y d=$d", y >= land.top && y + d <= land.bottom)
        // Grow by tap and recenter after rotation stay inside too.
        val ty = PinchMath.toggled(land.bottom - 648, 648, d, land.top, land.bottom, null)
        assertTrue(ty >= land.top && ty + d <= land.bottom)
    }

    @Test fun fitLeavesSizesThatFitAlone() {
        assertEquals(648, PinchMath.fit(648, land))
        assertEquals(1026, PinchMath.fit(1026, phone))
        // Small (60%) stays smaller than the capped react size: tap-grow still grows.
        assertTrue(PinchMath.fit(BubbleSize.px(0.6f, 1080), land) < PinchMath.fit(BubbleSize.px(0.95f, 1080), land))
    }

    // B20: a pinch that ends at the cap does not overwrite the bigger saved size; a smaller pinch is saved.
    @Test fun pinchAtCapKeepsSavedSize() {
        assertEquals(0.95f, PinchMath.pinchedFraction(1017, 1017, 1080, 0.95f), 0f)
        assertEquals(800f / 1080, PinchMath.pinchedFraction(800, 1017, 1080, 0.95f), 0f)
        assertEquals(1017f / 1080, PinchMath.pinchedFraction(1017, 1017, 1080, 0.8f), 0f)
    }
}
