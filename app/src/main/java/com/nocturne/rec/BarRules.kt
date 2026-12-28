package com.nocturne.rec

import kotlin.math.roundToInt

/** Rules for [ControlBar], free of Android types so JVM tests can check them. Sizes in dp, positions in screen pixels. */
object BarRules {
    // The bar is kept out of the video with an unofficial Android trick, so only versions tried on a phone are in here.
    // Add one only after recording a test video on it and checking every frame: a trick that quietly fails shows the bar.
    // 34 to 36 should work, going by Android's source, but were not tried. Never 31 to 33 (Android 12 to 13): when the
    // screen turns, they show a picture of the whole display that ignores the trick, so the bar would be in the video.
    private val ANDROID_VERSIONS = 37..37

    /** Pause above Stop, each takes half the height. */
    const val BAR_W = 64
    const val BAR_H = 128

    /** Not with a [screenReader]: Android draws its focus frame into the bar's window, and that window is in the video. */
    fun canShow(sdk: Int, canFloat: Boolean, screenReader: Boolean): Boolean =
        canFloat && !screenReader && sdk in ANDROID_VERSIONS

    /** The bar can appear right where the record button was, so the second tap of a double tap there is not a press. */
    fun acceptsPress(downAt: Long, shownAt: Long, doubleTapMs: Int): Boolean = downAt - shownAt >= doubleTapMs

    /** Which edge the bar belongs to while the finger is at [x]. */
    fun onRight(x: Float, a: Area): Boolean = x > (a.left + a.right) / 2f

    /** Top-left corner of a bar of [w] x [h] at its edge of [a], centered on [centerY] as far as it fits. */
    fun place(right: Boolean, centerY: Int, w: Int, h: Int, a: Area): Pair<Int, Int> =
        Pair(if (right) a.right - w else a.left, PinchMath.clamp(centerY - h / 2, h, a.top, a.bottom))

    /**
     * Edge (true: right) and center height at the start of a recording. [saved]: the remembered ones, the height as a
     * fraction of the screen height [sh]. Without a usable one: a quarter down the right edge, or right above or below
     * the [bubble] if that is in the way, or at the left edge if there is no room for that. [w] x [h]: size of the bar.
     */
    fun start(saved: Pair<Boolean, Float>?, sh: Int, w: Int, h: Int, a: Area, bubble: Area?): Pair<Boolean, Int> {
        // `in 0f..1f` is false for NaN too.
        if (saved != null && saved.second in 0f..1f) return saved.first to (saved.second * sh).roundToInt()
        val top = PinchMath.clamp(a.top + (a.bottom - a.top) / 4 - h / 2, h, a.top, a.bottom)
        val (right, free) = when {
            bubble == null || bubble.right <= a.right - w || bubble.bottom <= top || bubble.top >= top + h -> true to top
            bubble.top - h >= a.top -> true to bubble.top - h
            bubble.bottom + h <= a.bottom -> true to bubble.bottom
            bubble.left >= a.left + w -> false to top
            else -> true to a.bottom - h // the bubble is in the way at both edges
        }
        return right to free + h / 2
    }
}
