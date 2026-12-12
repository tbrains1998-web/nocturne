package com.nocturne.rec

import android.provider.MediaStore.Video.Media

/** Plain rules for the recordings list, kept free of Android objects so JVM tests can check them. */
object RecordingsQuery {
    // Android stores RELATIVE_PATH with a trailing slash ("Movies/Nocturne/"). Pending files are still being written.
    const val SELECTION = "${Media.RELATIVE_PATH} LIKE ? AND ${Media.IS_PENDING} = 0"
    val ARGS = arrayOf("Movies/Nocturne/%")
    const val SORT = "${Media.DATE_ADDED} DESC"

    /** DATE_TAKEN is in ms but may be missing (cursor gives 0); DATE_ADDED is in seconds. */
    fun takenMs(dateTaken: Long, dateAddedSec: Long): Long = if (dateTaken > 0) dateTaken else dateAddedSec * 1000

    enum class DeleteRoute { REQUEST, RECOVER, FAIL }

    /** What to do when Android refuses a delete: its own delete prompt (11+), the 10-only grant prompt, or give up. */
    fun deleteRoute(sdk: Int, recoverable: Boolean): DeleteRoute = when {
        sdk >= 30 -> DeleteRoute.REQUEST
        recoverable -> DeleteRoute.RECOVER
        else -> DeleteRoute.FAIL
    }

    enum class AfterPrompt { DONE, DELETE_NOW, NOTHING }

    /** What to do when Android's delete prompt answers. Android 11+ deleted the file itself; 10 only granted access. */
    fun afterDeletePrompt(sdk: Int, resultOk: Boolean, haveUri: Boolean): AfterPrompt = when {
        !resultOk -> AfterPrompt.NOTHING
        sdk >= 30 -> AfterPrompt.DONE
        haveUri -> AfterPrompt.DELETE_NOW
        else -> AfterPrompt.NOTHING
    }

    /** A recording just ended while the list is on screen: its file is final now, so list it. */
    fun refreshOnStateChange(wasRecording: Boolean, recording: Boolean, showingList: Boolean): Boolean =
        showingList && wasRecording && !recording
}
