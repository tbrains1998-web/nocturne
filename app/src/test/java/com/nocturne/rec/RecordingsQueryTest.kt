package com.nocturne.rec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingsQueryTest {
    @Test fun takenUsesDateTakenWhenSet() {
        assertEquals(1_700_000_000_123L, RecordingsQuery.takenMs(1_700_000_000_123L, 1_600_000_000L))
    }

    @Test fun takenFallsBackToDateAddedInSeconds() {
        // DATE_TAKEN is null (cursor gives 0) for some files; DATE_ADDED is in seconds.
        assertEquals(1_600_000_000_000L, RecordingsQuery.takenMs(0L, 1_600_000_000L))
        assertEquals(1_600_000_000_000L, RecordingsQuery.takenMs(-1L, 1_600_000_000L))
    }

    @Test fun deleteFallbackPicksTheRightAndroidPrompt() {
        assertEquals(RecordingsQuery.DeleteRoute.REQUEST, RecordingsQuery.deleteRoute(30, recoverable = true))
        assertEquals(RecordingsQuery.DeleteRoute.REQUEST, RecordingsQuery.deleteRoute(36, recoverable = false))
        assertEquals(RecordingsQuery.DeleteRoute.RECOVER, RecordingsQuery.deleteRoute(29, recoverable = true))
        assertEquals(RecordingsQuery.DeleteRoute.FAIL, RecordingsQuery.deleteRoute(29, recoverable = false))
    }

    @Test fun selectionMatchesOnlyTheNocturneFolder() {
        assertEquals(arrayOf("Movies/Nocturne/%").toList(), RecordingsQuery.ARGS.toList())
    }

    // B7: after a recreate pendingDelete is gone, but Android 11+ already deleted the file: still say so.
    @Test fun android11DeleteIsDoneEvenWithoutTheSavedUri() {
        assertEquals(RecordingsQuery.AfterPrompt.DONE, RecordingsQuery.afterDeletePrompt(30, resultOk = true, haveUri = false))
        assertEquals(RecordingsQuery.AfterPrompt.DONE, RecordingsQuery.afterDeletePrompt(36, resultOk = true, haveUri = true))
        assertEquals(RecordingsQuery.AfterPrompt.DELETE_NOW, RecordingsQuery.afterDeletePrompt(29, resultOk = true, haveUri = true))
        assertEquals(RecordingsQuery.AfterPrompt.NOTHING, RecordingsQuery.afterDeletePrompt(29, resultOk = true, haveUri = false))
        assertEquals(RecordingsQuery.AfterPrompt.NOTHING, RecordingsQuery.afterDeletePrompt(36, resultOk = false, haveUri = true))
    }

    // B2: the stop finishes the file before RecState says "not recording", so that moment must refresh the list.
    @Test fun listRefreshesWhenARecordingEndsWhileShown() {
        assertTrue(RecordingsQuery.refreshOnStateChange(wasRecording = true, recording = false, showingList = true))
        assertFalse(RecordingsQuery.refreshOnStateChange(wasRecording = true, recording = false, showingList = false))
        assertFalse(RecordingsQuery.refreshOnStateChange(wasRecording = false, recording = true, showingList = true))
        assertFalse(RecordingsQuery.refreshOnStateChange(wasRecording = true, recording = true, showingList = true))
        assertFalse(RecordingsQuery.refreshOnStateChange(wasRecording = false, recording = false, showingList = true))
    }
}
