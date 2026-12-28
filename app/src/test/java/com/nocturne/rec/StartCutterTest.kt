package com.nocturne.rec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class StartCutterTest {
    // ---- which key frame ----

    @Test fun cutsAtTheFirstKeyFrameFromTheJumpOn() {
        assertEquals(1_600_000L, StartCutter.keyFor(1_500_000, listOf(0, 1_480_000, 1_600_000, 1_720_000)))
        assertEquals(1_500_000L, StartCutter.keyFor(1_500_000, listOf(0, 1_380_000, 1_500_000, 1_620_000)))
        assertEquals("150 ms is still fine", 1_650_000L, StartCutter.keyFor(1_500_000, listOf(0, 1_400_000, 1_650_000)))
    }

    @Test fun takesTheOneBeforeTheJumpIfTheNextIsTooLate() {
        assertEquals(1_400_000L, StartCutter.keyFor(1_500_000, listOf(0, 1_200_000, 1_400_000, 1_650_001)))
        assertEquals("none after it", 1_400_000L, StartCutter.keyFor(1_500_000, listOf(0, 1_400_000)))
    }

    @Test fun cutsNothingAtTheFirstPicture() {
        assertNull(StartCutter.keyFor(1_500_000, listOf(0, 2_500_000)))
        assertNull(StartCutter.keyFor(20_000, listOf(20_000, 140_000)))
        assertNull(StartCutter.keyFor(1_500_000, listOf()))
    }

    // ---- when to ask for key frames ----

    /** Pictures from [fromMs] until [toMs], 60 a second. Returns the times at which it asked. */
    private fun StartKeys.play(fromMs: Long, toMs: Long, hidden: Boolean = false): List<Long> =
        (0..(toMs - fromMs) * 60 / 1000).map { fromMs * 1000 + it * 1_000_000 / 60 }.filter { ask(it, hidden) }

    @Test fun asksAboutEvery120MsInTheFirst15Seconds() {
        val asked = StartKeys().play(5_000, 30_000)
        assertEquals(5_000_000L, asked.first())
        val gaps = asked.zipWithNext { a, b -> b - a }
        assertTrue("$gaps", gaps.all { it in 120_000..134_000 })
        assertTrue("${asked.last()}", asked.last() in 19_860_000..20_000_000)
    }

    @Test fun pausedPartsDoNotCount() {
        val keys = StartKeys()
        assertTrue(keys.play(0, 600, hidden = true).isEmpty())
        keys.play(600, 5_600)
        assertTrue(keys.play(5_600, 65_600, hidden = true).isEmpty())
        val asked = keys.play(65_600, 90_000)
        assertEquals("right after the pause", 65_600_000L, asked.first())
        assertTrue("${asked.last()}", asked.last() in 75_400_000..75_650_000)
    }

    @Test fun whatAPauseCutsBackIsAskedForAgain() {
        val keys = StartKeys()
        keys.play(0, 5_000)
        keys.cutBack(1_500_000)
        keys.play(5_000, 6_000, hidden = true)
        assertTrue(keys.play(6_000, 30_000).last() in 17_300_000..17_550_000)

        val early = StartKeys()
        early.play(0, 100)
        early.cutBack(1_500_000)
        early.play(100, 200, hidden = true)
        assertTrue("never more than 15 s", early.play(200, 30_000).last() in 15_000_000..15_250_000)
    }

    // ---- order of the pictures ----

    @Test fun picturesWithTheSameTimeAreFineButNotARealStepBack() {
        assertTrue("the first one", StartCutter.inOrder(-1, 0))
        assertTrue(StartCutter.inOrder(65_710_000, 65_726_667))
        assertTrue("a few microseconds apart, rounded to the same time", StartCutter.inOrder(65_710_000, 65_710_000))
        assertTrue("Android's writer moved the one before 0.1 ms on", StartCutter.inOrder(65_710_000, 65_709_900))
        assertFalse(StartCutter.inOrder(65_710_000, 65_707_999))
    }

    // ---- is the cut video the rest of the full one ----

    private fun sample(timeUs: Long, key: Boolean = true, vararg bytes: Int = intArrayOf(1, 2, 3)) =
        StartCutter.Sample(0, timeUs, key, ByteBuffer.wrap(ByteArray(bytes.size) { bytes[it].toByte() }))

    private val full = listOf(sample(0), sample(20_000, false), sample(40_000, true, 7), sample(60_000, false, 8), sample(80_000, false, 9))
    private val cut = listOf(sample(0, true, 7), sample(20_000, false, 8), sample(40_000, false, 9))

    private fun same(cut: List<StartCutter.Sample>, full: List<StartCutter.Sample> = this.full, lastKeyUs: Long = 40_000) =
        StartCutter.isRest(full.asSequence(), cut.asSequence(), 40_000, lastKeyUs)

    @Test fun theRestOfTheFullVideoIsRight() {
        assertTrue(same(cut))
        assertTrue("times are rounded in the file", same(listOf(sample(0, true, 7), sample(20_090, false, 8), sample(39_910, false, 9))))
        // Sound does not begin exactly at the cut.
        assertTrue(same(listOf(sample(11_000, true, 5)), listOf(sample(30_000), sample(51_000, true, 5))))
    }

    // Android's writer can move a picture up to 0.1 ms on, so the next one is stored a little before it.
    @Test fun aPictureStoredJustBeforeTheKeyFrameItFollowsCounts() {
        val full = listOf(sample(0), sample(40_000, true, 7), sample(39_930, false, 8), sample(60_000, false, 9))
        val cut = listOf(sample(0, true, 7), sample(0, false, 8), sample(20_000, false, 9))
        assertTrue(same(cut, full))
        assertFalse("that picture is missing", same(listOf(cut[0], cut[2]), full))
        assertTrue("the last picture", same(cut.take(2), full.take(3)))
    }

    @Test fun anythingElseIsWrong() {
        assertFalse("end missing", same(cut.dropLast(1)))
        assertFalse("start missing", same(cut.drop(1)))
        assertFalse("middle missing", same(listOf(cut[0], cut[2])))
        assertFalse("empty", same(listOf()))
        assertFalse("too much", same(cut + sample(60_000)))
        assertFalse("other bytes", same(listOf(cut[0], sample(20_000, false, 0), cut[2])))
        assertFalse("shorter sample", same(listOf(cut[0], cut[1], sample(40_000, false))))
        assertFalse("out of step", same(cut.map { StartCutter.Sample(0, it.timeUs + 5_000, it.key, it.data) }))
        assertFalse("key frame flag lost", same(listOf(sample(0, false, 7), cut[1], cut[2])))
    }

    @Test fun aFullVideoThatStopsBeforeItsEndProvesNothing() {
        assertFalse("reading broke off before the last key frame", same(cut, lastKeyUs = 100_000))
        assertFalse("nothing to compare", same(listOf(), listOf(), lastKeyUs = -1))
        assertFalse("both broke off at the same place, last key frame not readable", same(cut.dropLast(1), full.dropLast(1), lastKeyUs = -1))
    }
}
