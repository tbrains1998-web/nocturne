package com.nocturne.rec

/**
 * Decides which encoded samples reach the video file, and moves later samples back in time so cut parts
 * leave no gap.
 *
 * All times are microseconds on the System.nanoTime() / 1000 clock. The recorder holds every sample for a
 * while before it asks [map], so a cut that starts a little in the past (the pull-down menu was already sliding
 * in when we heard about it) still removes those frames. A cut can never reach back past [releasedUpTo]:
 * those samples are already in the file.
 *
 * Not thread safe: the recorder calls it under its own lock.
 */
class CutGate {
    /** Cut ranges, sorted, not overlapping: start inclusive, end exclusive. An open cut has end = Long.MAX_VALUE. */
    private val cuts = ArrayList<LongArray>()

    /** Highest sample time already written to the file. */
    var releasedUpTo = Long.MIN_VALUE
        private set

    val isOpen: Boolean get() = cuts.lastOrNull()?.get(1) == Long.MAX_VALUE

    /** Start hiding from [startUs] on, until [close] is called. Does nothing if a cut is already open. */
    fun open(startUs: Long) {
        if (isOpen) return
        add(startUs, Long.MAX_VALUE)
    }

    /** Stop hiding at [endUs]. [endUs] may lie in the future (a short tail while the menu slides away). */
    fun close(endUs: Long) {
        val last = cuts.lastOrNull() ?: return
        if (last[1] != Long.MAX_VALUE) return
        // An open cut may have swallowed a fixed cut (e.g. the start skip); never end before that one did.
        val end = if (fixedEnd > last[0]) maxOf(endUs, fixedEnd) else endUs
        fixedEnd = maxOf(fixedEnd, end) // a new cut that starts inside this tail may not end it early either
        waitsForKey = true
        if (end <= last[0]) cuts.removeAt(cuts.size - 1) else last[1] = end
        merge()
    }

    /** Latest end that was promised so far: of a fixed cut, or of a tail. */
    private var fixedEnd = Long.MIN_VALUE

    /** A cut ended at [fixedEnd], and no key frame from after it has come out of the encoder yet. */
    private var waitsForKey = false

    /** Hide the fixed range [startUs, endUs). */
    fun cut(startUs: Long, endUs: Long) {
        if (endUs <= startUs) return
        fixedEnd = maxOf(fixedEnd, endUs)
        waitsForKey = true
        add(startUs, endUs)
    }

    /**
     * Returns the time to write the sample at, or null if the sample falls in a cut and must be dropped.
     * Call it in time order for each track; it marks the time as written.
     */
    fun map(ptsUs: Long): Long? {
        var shift = 0L
        for (c in cuts) {
            if (ptsUs < c[0]) break
            if (ptsUs < c[1]) return null
            shift += c[1] - c[0]
        }
        if (ptsUs > releasedUpTo) releasedUpTo = ptsUs
        return ptsUs - shift
    }

    /**
     * Call it for every picture that comes out of the encoder. True: ask the encoder for a key frame (again). After a
     * cut the video can only go on with a key frame, and one request is not enough: it can get lost, or give a key
     * frame from just before the end of the cut. The next one that comes by itself can be seconds away.
     */
    fun askForKey(ptsUs: Long, isKey: Boolean, nowUs: Long): Boolean {
        if (!waitsForKey || isOpen || nowUs < fixedEnd) return false
        if (isKey && ptsUs >= fixedEnd) waitsForKey = false
        return waitsForKey && (isKey || ptsUs >= fixedEnd)
    }

    private fun add(startUs: Long, endUs: Long) {
        val s = maxOf(startUs, if (releasedUpTo == Long.MIN_VALUE) startUs else releasedUpTo + 1)
        if (endUs <= s) return
        cuts.add(longArrayOf(s, endUs))
        merge()
    }

    private fun merge() {
        cuts.sortBy { it[0] }
        var i = 0
        while (i < cuts.size - 1) {
            val a = cuts[i]
            val b = cuts[i + 1]
            if (b[0] <= a[1]) {
                a[1] = maxOf(a[1], b[1])
                cuts.removeAt(i + 1)
            } else {
                i++
            }
        }
    }
}
