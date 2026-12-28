package com.nocturne.rec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** All pictures here are drawn by code, in the sizes measured on real recordings that are 1080 wide. */
class StartLineTest {
    /** One brightness plane. Positions are in 1080 x 2424 pixels, whatever the real size is. */
    private class Pic(val w: Int, val h: Int, val stride: Int, val pixel: Int, val offset: Int, back: Int) {
        val y: ByteBuffer = ByteBuffer.allocate(offset + stride * h)

        init {
            for (i in 0 until y.capacity()) y.put(i, back.toByte())
        }

        fun box(left: Float, top: Float, right: Float, bottom: Float, value: Int) = shape(left, top, right, bottom, value) { _, _ -> true }

        fun round(cx: Float, cy: Float, r: Float, value: Int) = shape(cx - r, cy - r, cx + r, cy + r, value) { x, y ->
            (x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r
        }

        private fun shape(l: Float, t: Float, r: Float, b: Float, value: Int, inside: (Float, Float) -> Boolean) {
            val s = w / 1080f
            val down = h * 0.8936f - LINE * s // the line keeps its place in the height
            for (row in (t * s + down).roundToInt() until (b * s + down).roundToInt()) for (x in (l * s).roundToInt() until (r * s).roundToInt()) {
                if (x in 0 until w && inside((x + 0.5f) / s, (row + 0.5f - down) / s)) y.put(offset + row * stride + x * pixel, value.toByte())
            }
        }
    }

    /** Plays a recording picture by picture, 50 a second. */
    private class Film(val w: Int = 1080, val h: Int = 2424, val strip: Boolean = false, val stride: Int = w, val pixel: Int = 1, val offset: Int = 0) {
        val line = StartLine(w, h)
        var ms = 0L
        var wantsMore = true

        fun show(forMs: Long, draw: Pic.() -> Unit) = apply {
            val p = Pic(w, h, stride, pixel, offset, 16)
            if (strip) p.box(0f, 2090f, 1080f, 2163f, 47)
            p.draw()
            val end = ms + forMs
            while (ms < end) {
                wantsMore = line.add(ms * 1000, p.y, stride, pixel, offset)
                ms += 20
            }
        }

        private fun Pic.track(top: Float, bottom: Float) = box(32f, top, 1048f, bottom, if (strip) 85 else 60)

        /** Playing: thin grey line, small grey knob. */
        fun playing(forMs: Long, x: Float) = show(forMs) {
            track(2164f, 2170f)
            box(32f, 2164f, x, 2170f, 147)
            round(x, LINE, 5f, 147)
        }

        /** Paused, or a finger just gone: thicker line, bright round knob. */
        fun bright(forMs: Long, x: Float) = show(forMs) {
            track(2161f, 2172f)
            box(32f, 2161f, x, 2172f, 235)
            round(x, LINE, 10.5f, 235)
        }

        /** Finger on the line: very thick line, tall white knob. */
        fun finger(forMs: Long, x: Float, more: Pic.() -> Unit = {}) = show(forMs) {
            track(2139f, 2171f)
            box(32f, 2139f, x, 2171f, 193)
            box(x - 12.5f, 2134f, x + 12.5f, 2174f, 235)
            more()
        }

        fun jump() = finger(80, 44.5f).bright(700, 42.5f)
        fun jumpMs() = line.jumpUs()?.div(1000)
    }

    @Test fun findsTheFirstPictureAtTheFarLeft() {
        assertEquals(1_500L, Film().playing(1_500, 90f).jump().playing(1_000, 60f).jumpMs())
        assertEquals(1_500L, Film(strip = true).playing(1_500, 39f).jump().playing(1_000, 43f).jumpMs())
    }

    @Test fun worksForSmallVideosAndPaddedPlanes() {
        assertEquals(800L, Film(720, 1616).playing(800, 90f).jump().jumpMs())
        assertEquals(800L, Film(720, 1616, strip = true, stride = 768, offset = 768 * 8 + 16).playing(800, 90f).jump().jumpMs())
        assertEquals(800L, Film(stride = 2 * 1088, pixel = 2).playing(800, 90f).jump().jumpMs())
    }

    @Test fun slowDragCountsFromReachingTheLeftEnd() {
        assertEquals(700L, Film().playing(500, 400f).finger(100, 300f).finger(100, 120f).finger(300, 44.5f).bright(500, 42.5f).jumpMs())
    }

    @Test fun pauseOrRestartIsNoJump() {
        assertNull(Film().playing(1_000, 900f).bright(2_000, 42.5f).playing(1_000, 50f).jumpMs())
        assertNull(Film().playing(1_000, 900f).playing(2_000, 34f).jumpMs())
        assertNull(Film().playing(1_000, 50f).bright(3_000, 50f).jumpMs())
    }

    @Test fun lettingGoSomewhereElseIsNoJump() {
        assertNull(Film().playing(500, 90f).finger(200, 300f).bright(500, 300f).jumpMs())
        assertNull(Film().playing(500, 90f).finger(200, 44.5f).finger(100, 200f).bright(500, 200f).jumpMs())
        assertNull(Film().playing(500, 90f).finger(200, 44.5f).show(1_000) {}.jumpMs())
        assertNull(Film().playing(500, 90f).finger(200, 44.5f).bright(100, 42.5f).bright(300, 300f).bright(700, 42.5f).jumpMs())
    }

    @Test fun bubbleOrVideoOverTheLeftEndIsNoJump() {
        assertNull(Film().playing(500, 90f).show(100) { box(0f, 2090f, 500f, 2240f, 100) }.bright(700, 42.5f).jumpMs())
        // White things as big as the knob, but no line next to them.
        assertNull(Film().show(100) { box(32f, 2134f, 57f, 2174f, 235) }.show(700) { round(42.5f, LINE, 10.5f, 235) }.jumpMs())
        // White that is no knob, next to a real line: too wide on the left, too narrow.
        assertNull(Film().finger(100, 44.5f) { box(0f, 2134f, 57f, 2174f, 235) }.bright(700, 42.5f).jumpMs())
        assertNull(Film().finger(100, -50f) { box(38f, 2134f, 44f, 2174f, 235) }.bright(700, 42.5f).jumpMs())
        // Something over the line right next to the knob.
        assertNull(Film().finger(100, 44.5f) { box(90f, 2100f, 100f, 2200f, 110) }.bright(700, 42.5f).jumpMs())
    }

    @Test fun bubbleOverTheRestOfTheLineIsFine() {
        val film = Film().playing(500, 90f)
        film.finger(80, 44.5f) { box(130f, 2000f, 1080f, 2300f, 180) }.bright(500, 42.5f)
        assertEquals(500L, film.jumpMs())
    }

    @Test fun aSecondJumpWithinThreeSecondsWins() {
        assertEquals(3_500L, Film().playing(1_000, 90f).jump().playing(1_720, 60f).jump().jumpMs())
        assertEquals(1_000L, Film().playing(1_000, 90f).jump().playing(3_000, 60f).jump().jumpMs())
    }

    @Test fun onlyTheFirstFifteenSecondsCount() {
        assertEquals(13_000L, Film().playing(13_000, 90f).jump().jumpMs())
        assertNull(Film().playing(15_020, 90f).jump().jumpMs())
        assertNull("ends before the knob was seen to stay", Film().playing(1_000, 90f).finger(80, 44.5f).bright(100, 42.5f).jumpMs())
    }

    @Test fun saysWhenItHasSeenEnough() {
        val film = Film().playing(1_000, 90f).jump()
        assertTrue(film.wantsMore)
        assertFalse(film.playing(3_000, 60f).wantsMore)
        assertFalse(Film(2424, 1080).show(20) {}.wantsMore)
        assertFalse(Film().playing(15_040, 90f).wantsMore)
    }

    private companion object {
        /** Middle of the line at 1080 x 2424. */
        const val LINE = 2166.5f
    }
}
