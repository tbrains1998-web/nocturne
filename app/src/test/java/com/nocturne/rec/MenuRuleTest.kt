package com.nocturne.rec

import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MenuRuleTest {
    // B23: Android reports the app's own bubble as a system window too.
    @Test fun theBigBubbleIsNotTheMenu() {
        for ((sw, sh) in listOf(1080 to 2424, 1440 to 3120, 1840 to 2208, 2424 to 1080)) {
            for (percent in 15..95) {
                val d = BubbleSize.px(percent / 100f, minOf(sw, sh))
                assertFalse("bubble $d on ${sw}x$sh", MenuRule.isMenu(0, d, d, sw, sh))
            }
        }
    }

    @Test fun theOpenMenuIsTheMenu() {
        assertTrue(MenuRule.isMenu(0, 1080, 2424, 1080, 2424))
        assertTrue(MenuRule.isMenu(0, 2424, 1080, 2424, 1080))
        assertTrue("landscape, kept out of the camera cutout", MenuRule.isMenu(0, 2272, 1080, 2424, 1080))
        assertTrue("same width as the biggest bubble, but not round", MenuRule.isMenu(0, 1026, 2200, 1080, 2424))
        assertTrue("square screen", MenuRule.isMenu(0, 2000, 2000, 2000, 2000))
    }

    @Test fun barsAndPopupsAreNotTheMenu() {
        assertFalse("status bar", MenuRule.isMenu(0, 1080, 152, 1080, 2424))
        assertFalse("heads-up notification", MenuRule.isMenu(0, 1080, 400, 1080, 2424))
        assertFalse("volume panel", MenuRule.isMenu(0, 200, 1200, 1080, 2424))
    }

    /** The box Android reports for a window while the turn animation has it tilted by [deg] around the screen's center. */
    private fun tilted(l: Int, t: Int, r: Int, b: Int, sw: Int, sh: Int, deg: Double): IntArray {
        val c = cos(Math.toRadians(deg))
        val s = sin(Math.toRadians(deg))
        val xs = listOf(l, r).flatMap { x -> listOf(t, b).map { y -> (x - sw / 2.0) * c - (y - sh / 2.0) * s + sw / 2.0 } }
        val ys = listOf(l, r).flatMap { x -> listOf(t, b).map { y -> (x - sw / 2.0) * s + (y - sh / 2.0) * c + sh / 2.0 } }
        return intArrayOf(xs.min().roundToInt(), ys.min().roundToInt(), xs.max().roundToInt(), ys.max().roundToInt())
    }

    private fun isMenu(box: IntArray, sw: Int, sh: Int) = MenuRule.isMenu(box[0], box[2] - box[0], box[3] - box[1], sw, sh)

    // B39: a phone log had 2216x733 with top -295 in the middle of a turn. That is the status bar, tilted by 17 degrees.
    @Test fun aBarTiltedByTheTurnAnimationIsNotTheMenu() {
        val logged = tilted(0, 0, 2298, 63, 2424, 1080, -17.0)
        assertArrayEquals(intArrayOf(-105, -294, 2111, 438), logged)
        assertFalse("the logged window", isMenu(logged, 2424, 1080))
        for (d in 0..19) assertFalse("landscape, status bar at -$d", isMenu(tilted(0, 0, 2298, 63, 2424, 1080, -d.toDouble()), 2424, 1080))
        for (d in 0..19) assertFalse("turned the other way at $d", isMenu(tilted(126, 0, 2424, 63, 2424, 1080, d.toDouble()), 2424, 1080))
        for (d in -90..90) {
            assertFalse("portrait, status bar at $d", isMenu(tilted(0, 0, 1080, 152, 1080, 2424, d.toDouble()), 1080, 2424))
            assertFalse("portrait, nav bar at $d", isMenu(tilted(0, 2298, 1080, 2424, 1080, 2424, d.toDouble()), 1080, 2424))
        }
    }

    // Missing the real menu is worse than a short cut, so a turn with the menu open must still count.
    @Test fun theMenuIsStillTheMenuDuringATurn() {
        for (d in -90..90) assertTrue("portrait at $d", isMenu(tilted(0, 0, 1080, 2424, 1080, 2424, d.toDouble()), 1080, 2424))
        for (d in -50..50) {
            assertTrue("landscape at $d", isMenu(tilted(0, 0, 2424, 1080, 2424, 1080, d.toDouble()), 2424, 1080))
            assertTrue("cutout left at $d", isMenu(tilted(152, 0, 2424, 1080, 2424, 1080, d.toDouble()), 2424, 1080))
            assertTrue("cutout right at $d", isMenu(tilted(0, 0, 2272, 1080, 2424, 1080, d.toDouble()), 2424, 1080))
        }
    }

    // B40: windows and screen size are read one after the other, so a turn or unfolding can come in between.
    @Test fun aLandscapeMenuOnAScreenThatAlreadyReadsPortraitIsTheMenu() {
        for ((w, h) in listOf(2424 to 1080, 3120 to 1440, 2560 to 1600, 2208 to 1840, 2152 to 2076)) {
            assertTrue("${w}x$h menu, size already ${h}x$w", MenuRule.isMenu(0, w, h, h, w))
        }
        assertTrue("unfolded menu, size still folded", MenuRule.isMenu(0, 2152, 2076, 1080, 2424))
        // Folded and held sideways, then unfolded: this menu is lower than both sides of the inner screen.
        for ((sw, sh) in listOf(2076 to 2152, 2152 to 2076)) {
            assertTrue("folded landscape menu, size already ${sw}x$sh", MenuRule.isMenu(0, 2424, 1080, sw, sh))
        }
    }

    // The box of a tilted bubble is higher than a portrait screen is wide, but always square.
    @Test fun aBigBubbleTiltedInPortraitIsNotTheMenu() {
        for (d in 72..82) assertFalse("80% bubble at -$d", isMenu(tilted(0, 0, 864, 864, 1080, 2424, -d.toDouble()), 1080, 2424))
    }

    // Never seen in a log, but a window that slides in from above stays between the left and right edge.
    @Test fun aMenuSlidingInFromAboveIsTheMenu() {
        assertTrue(MenuRule.isMenu(0, 1080, 700, 1080, 2424))
        assertTrue(MenuRule.isMenu(0, 2424, 400, 2424, 1080))
        assertTrue(MenuRule.isMenu(152, 2272, 400, 2424, 1080))
    }
}
