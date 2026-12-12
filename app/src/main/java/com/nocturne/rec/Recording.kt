package com.nocturne.rec

import android.net.Uri
import java.util.Locale

/** One saved video in Movies/Nocturne. */
data class Recording(val uri: Uri, val name: String, val takenMs: Long, val durationMs: Long)

object RecordingFormat {
    /** "m:ss", or "h:mm:ss" from one hour. Rounds down; negative counts as zero. */
    fun duration(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        val h = s / 3600
        val m = s / 60 % 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(Locale.ROOT, h, m, sec) else "%d:%02d".format(Locale.ROOT, m, sec)
    }
}
