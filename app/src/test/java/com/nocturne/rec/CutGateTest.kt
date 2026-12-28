package com.nocturne.rec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CutGateTest {
    @Test fun noCutsKeepsTimes() {
        val g = CutGate()
        assertEquals(100L, g.map(100))
        assertEquals(200L, g.map(200))
    }

    @Test fun closedCutDropsInsideAndShiftsAfter() {
        val g = CutGate()
        g.open(1_000)
        g.close(3_000)
        assertEquals(999L, g.map(999))
        assertNull(g.map(1_000))
        assertNull(g.map(2_999))
        assertEquals(1_000L, g.map(3_000))
        assertEquals(5_000L, g.map(7_000))
    }

    @Test fun openCutDropsEverythingAfterStart() {
        val g = CutGate()
        g.open(1_000)
        assertTrue(g.isOpen)
        assertEquals(500L, g.map(500))
        assertNull(g.map(1_000_000))
    }

    @Test fun cutCannotReachBackPastWrittenSamples() {
        val g = CutGate()
        assertEquals(5_000L, g.map(5_000))
        g.open(1_000) // starts before an already-written sample: clamped to 5_001
        g.close(6_001)
        assertNull(g.map(5_500))
        assertEquals(5_001L, g.map(6_001)) // 6_001 - (6_001 - 5_001)
    }

    @Test fun overlappingCutsMerge() {
        val g = CutGate()
        g.cut(0, 1_000)       // skip the start
        g.open(500)           // overlaps the first cut
        g.close(2_000)
        assertFalse(g.isOpen)
        assertNull(g.map(1_500))
        assertEquals(0L, g.map(2_000))
        assertEquals(1_000L, g.map(3_000))
    }

    @Test fun closeBeforeStartRemovesCut() {
        val g = CutGate()
        g.open(1_000)
        g.close(900)
        assertFalse(g.isOpen)
        assertEquals(1_500L, g.map(1_500))
    }

    @Test fun reopenAfterFutureEndMerges() {
        val g = CutGate()
        g.open(1_000)
        g.close(2_000)   // tail in the "future"
        g.open(1_800)    // menu pulled again before the tail ended
        g.close(4_000)
        assertNull(g.map(1_900))
        assertNull(g.map(3_000))
        assertEquals(1_000L, g.map(4_000))
    }

    @Test fun shortOpenCutDoesNotShortenStartSkip() {
        val g = CutGate()
        g.cut(0, 600)
        g.open(100)
        g.close(450)
        assertNull(g.map(500))
        assertEquals(0L, g.map(600))
    }

    // B15: main screen -> player gives "show" then "hide" ~0.1 s apart (onPause, then the player's onResume).
    // Same calls as Recorder.setHidden with the tightest (watched) rewind/tail: no frame in between may leak.
    @Test fun quickShowThenHideLeavesNoGap() {
        val rewind = 350_000L
        val tail = 250_000L
        val g = CutGate()
        g.open(10_000_000 - rewind)       // main screen opened at 10 s
        g.close(12_000_000 + tail)        // main screen paused at 12 s
        g.open(12_100_000 - rewind)       // player resumed 0.1 s later
        g.close(14_000_000 + tail)        // Home at 14 s
        for (t in 9_650_000L until 14_250_000L step 10_000L) assertNull("frame at $t leaked", g.map(t))
        assertEquals(9_650_000L, g.map(14_250_000))
    }

    // Resume from the menu keeps hiding for a tail. Pause and Resume from the bar inside that tail (no rewind, no
    // tail of their own) must not end it early, or the menu that is still sliding away shows.
    @Test fun quickBarPauseDoesNotShortenTheMenuTail() {
        val g = CutGate()
        g.open(1_000)
        g.close(5_000)   // resumed from the menu, tail until 5_000
        g.open(2_000)    // bar: pause
        g.close(3_000)   // bar: resume
        assertNull(g.map(4_000))
        assertEquals(1_000L, g.map(5_000))
    }

    // B38: a start from the tile on a still screen, times as in the phone log: capture starts at 0, the thrown away start
    // ends at 573.5 ms, and the clock in the status bar changes once a second. Every change is repeated 10 times. The
    // encoder makes every 60th picture a key frame, and here it ignores the first request for one.
    @Test fun aLostKeyFrameRequestDoesNotDelayThePicture() {
        val end = 573_500L
        val g = CutGate()
        g.cut(0, end)
        val pictures = listOf(0L, 363_000L, 1_014_800L, 2_014_800L, 3_014_800L, 4_014_800L)
            .flatMap { start -> (0..10).map { start + it * 33_340L } }
        var sinceKey = 60
        var asked = false
        val first = pictures.first { pts ->
            val key = asked || sinceKey == 60
            sinceKey = if (key) 1 else sinceKey + 1
            asked = g.askForKey(pts, key, nowUs = pts + 30_000)
            key && g.map(pts) != null
        }
        assertTrue("first picture ${(first - end) / 1000} ms after the sound", first - end < 200_000)
    }

    @Test fun aKeyFrameFromBeforeTheEndOfTheCutDoesNotCount() {
        val g = CutGate()
        g.cut(0, 600)
        assertTrue("came out after the end, but shows a moment before it", g.askForKey(590, isKey = true, nowUs = 620))
        assertFalse(g.askForKey(610, isKey = true, nowUs = 640))
        assertFalse("found, no more asking", g.askForKey(620, isKey = false, nowUs = 650))
    }

    @Test fun noKeyFrameIsAskedForWhileHidden() {
        val g = CutGate()
        assertFalse("nothing was cut", g.askForKey(50, isKey = false, nowUs = 60))
        g.open(100)
        assertFalse("still hidden", g.askForKey(200, isKey = true, nowUs = 210))
        g.close(500)
        assertFalse("the tail is not over", g.askForKey(300, isKey = true, nowUs = 310))
        assertFalse("an old picture that came out late", g.askForKey(490, isKey = false, nowUs = 510))
        assertTrue("the first picture to keep is not a key frame", g.askForKey(505, isKey = false, nowUs = 520))
    }

    @Test fun twoSeparateCutsAddUp() {
        val g = CutGate()
        g.cut(1_000, 2_000)
        g.cut(3_000, 3_500)
        assertEquals(1_500L, g.map(2_500))
        assertEquals(2_500L, g.map(4_000))
    }
}
