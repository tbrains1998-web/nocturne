package com.nocturne.rec

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Finds the moment near the start of a recording where TikTok's progress line is dragged all the way to the left.
 *
 * Feed the decoded pictures in order with [add] until it returns false (or the video ends), then read [jumpUs].
 *
 * Only a finger makes the line this thick, so a jump is: a thick line with its big white knob at the far left
 * ([Look.HELD]), and right after it the round knob, still at the far left ([Look.LEFT]). A pause, a clip that
 * starts over by itself and a scroll to the next clip never show the thick line. When in doubt there is no jump.
 *
 * Sizes are in pixels of a picture that is 1080 wide; [px] turns them into pixels of this video.
 */
class StartLine(private val width: Int, private val height: Int) {
    private enum class Look { HELD, LEFT, OTHER }

    private var found: Long? = null

    /** First picture of the finger at the far left that is not confirmed yet, and the last such picture. */
    private var heldFrom = -1L
    private var heldTo = -1L

    /** First picture of the round knob after [heldTo]. */
    private var leftFrom = -1L

    /** Bottom of the knob in the picture looked at last, and while the finger was down. */
    private var bottom = 0
    private var heldBottom = 0

    /** Time of the jump: the first picture with the knob at the far left. Null: no clear jump, cut nothing. */
    fun jumpUs(): Long? = found

    /**
     * Looks at one picture. [y] is its brightness plane (0 black to 255 white, video range is fine), read with
     * absolute positions only. The pixel (0, 0) of the visible picture is at [offset].
     * Returns false when no more pictures are needed.
     */
    fun add(timeUs: Long, y: ByteBuffer, rowStride: Int, pixelStride: Int = 1, offset: Int = 0): Boolean {
        if (width >= height || timeUs > SEARCH_US) return false
        found?.let { if (heldFrom < 0 && timeUs > it + AGAIN_US) return false }
        when (look(y, rowStride, pixelStride, offset)) {
            Look.HELD -> {
                if (heldFrom < 0 || leftFrom >= 0 || timeUs - heldTo > GAP_US) heldFrom = timeUs
                heldTo = timeUs
                heldBottom = bottom
                leftFrom = -1
            }
            Look.LEFT -> if (heldFrom >= 0) {
                if (abs(bottom - heldBottom) > px(8) || leftFrom < 0 && timeUs - heldTo > GAP_US) {
                    forget()
                } else if (leftFrom < 0) {
                    leftFrom = timeUs
                } else if (timeUs - leftFrom >= STAY_US) {
                    found = heldFrom
                    forget()
                }
            }
            // The knob changes shape for a picture or two when the finger lifts.
            Look.OTHER -> if (leftFrom >= 0 || timeUs - heldTo > GAP_US) forget()
        }
        return true
    }

    private fun forget() {
        heldFrom = -1
        leftFrom = -1
    }

    private fun look(y: ByteBuffer, rowStride: Int, pixelStride: Int, offset: Int): Look {
        fun at(x: Int, row: Int) = y.get(offset + row * rowStride + x * pixelStride).toInt() and 255

        val x = px(KNOB_X)
        val end = (height * BAND_END).toInt()
        var row = (height * BAND_START).toInt()
        while (row < end) {
            if (at(x, row) < WHITE) {
                row++
                continue
            }
            val top = row
            while (row < end && at(x, row) >= WHITE) row++
            val tall = row - top
            if (tall < px(15) || tall > px(46)) continue
            val mid = top + tall / 2

            // The knob ends where the line begins on the left, and a little further on the right.
            if (at(px(25), mid) > DARK) continue
            var right = x
            while (right < px(64) && at(right, mid) >= WHITE) right++
            if (right < px(46) || right >= px(64)) continue

            // Next to it: the even grey line, as far as a bubble leaves it free.
            val grey = at(px(80), mid)
            if (grey !in 35..DARK) continue
            if ((px(68)..px(120) step 2).any { abs(at(it, mid) - grey) > EVEN }) continue
            val thick = thickness(px(80), mid, ::at)
            if (abs(thickness(px(110), mid, ::at) - thick) > px(3)) continue

            bottom = row
            if (tall >= px(20) && thick in px(15)..px(38)) return Look.HELD
            if (tall <= px(25) && thick in px(4)..px(14)) return Look.LEFT
        }
        return Look.OTHER
    }

    /** How many pixels above and below ([x], [mid]) look like the line. */
    private inline fun thickness(x: Int, mid: Int, at: (Int, Int) -> Int): Int {
        val grey = at(x, mid)
        var up = mid
        while (mid - up < px(40) && abs(at(x, up - 1) - grey) <= EVEN) up--
        var down = mid
        while (down - mid < px(40) && abs(at(x, down + 1) - grey) <= EVEN) down++
        return down - up + 1
    }

    private fun px(at1080: Int) = (at1080 * width / 1080f).roundToInt()

    companion object {
        /** Only this first part of the video is searched. */
        const val SEARCH_US = 15_000_000L

        /** A second jump this soon after the first one wins. */
        const val AGAIN_US = 3_000_000L

        /** Longest wait between two pictures that belong together. */
        private const val GAP_US = 250_000L

        /** The knob has to stay at the far left this long after the finger is gone. */
        private const val STAY_US = 150_000L

        /** Part of the height that holds the line (its middle is at 0.894). */
        const val BAND_START = 0.865f
        const val BAND_END = 0.915f

        private const val KNOB_X = 42
        private const val WHITE = 190
        private const val DARK = 130
        private const val EVEN = 12
    }
}
