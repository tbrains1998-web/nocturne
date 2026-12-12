package com.nocturne.rec

import kotlin.math.min
import kotlin.math.roundToInt

/** Bubble sizes as fractions of the screen's short side. "Small" is your size, "big" is the react size. */
object BubbleSize {
    const val SMALL_MIN = 0.15f
    const val SMALL_MAX = 0.60f
    const val SMALL_DEFAULT = 0.30f
    const val BIG_MAX = 0.95f
    const val BIG_DEFAULT = 0.70f
    /** The react size is always at least this much bigger than your size. */
    const val BIG_GAP = 0.15f

    fun clampSmall(f: Float): Float = f.coerceIn(SMALL_MIN, SMALL_MAX)

    fun clampBig(big: Float, small: Float): Float = big.coerceIn(min(small + BIG_GAP, BIG_MAX), BIG_MAX)

    fun px(fraction: Float, side: Int): Int = (side * fraction).roundToInt()
}
