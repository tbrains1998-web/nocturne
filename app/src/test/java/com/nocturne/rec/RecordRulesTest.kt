package com.nocturne.rec

import com.nocturne.rec.RecordRules.Action
import com.nocturne.rec.RecordRules.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordRulesTest {
    private fun check(phase: Phase, event: Event, want: Action, canFloat: Boolean = true) =
        assertEquals("$event while $phase", want, RecordRules.next(phase, event, canFloat))

    @Test fun beginRecordsAtOnce() = check(Phase.IDLE, Event.BEGIN, Action.RECORD)

    @Test fun beginRecordsAtOnceWhenNoButtonCanFloat() = check(Phase.IDLE, Event.BEGIN, Action.RECORD, canFloat = false)

    @Test fun tileRecordsAtOnce() {
        check(Phase.IDLE, Event.BEGIN_NOW, Action.RECORD)
        check(Phase.IDLE, Event.BEGIN_NOW, Action.RECORD, canFloat = false)
    }

    @Test fun tapRecords() = check(Phase.READY, Event.TAP, Action.RECORD)

    @Test fun recordInTheNotificationRecords() {
        check(Phase.READY, Event.MENU_RECORD, Action.RECORD)
        for (p in Phase.entries - Phase.READY) check(p, Event.MENU_RECORD, Action.NOTHING)
    }

    // B25: the consent dialog is long gone when the button is tapped, so hardly anything of the start may be lost.
    @Test fun buttonTapLosesAlmostNothing() {
        for (watched in listOf(true, false)) assertEquals(200_000L, RecordRules.startSkipUs(Event.TAP, watched))
    }

    // B24: the menu is still open then. Without the watcher nobody sees it close, so cut as much as after Resume.
    @Test fun recordFromTheMenuWithoutTheWatcherCutsLonger() {
        assertEquals(RecordRules.BLIND_TAIL_US, RecordRules.startSkipUs(Event.MENU_RECORD, watched = false))
        assertEquals(600_000L, RecordRules.startSkipUs(Event.MENU_RECORD, watched = true))
    }

    // Right after the consent dialog (tile, or BEGIN without the float permission): it must fade away first.
    @Test fun startsAfterTheDialogKeepTheirSkip() {
        for (e in listOf(Event.BEGIN, Event.BEGIN_NOW)) for (watched in listOf(true, false)) {
            assertEquals(600_000L, RecordRules.startSkipUs(e, watched))
        }
    }

    // The second tap of a double tap arrives when the first one already started the recording.
    @Test fun doubleTapStartsOnlyOneRecording() = check(Phase.RECORDING, Event.TAP, Action.NOTHING)

    @Test fun everythingThatEndsTheWaitCancels() {
        for (e in listOf(Event.STOP, Event.SHARE_ENDED, Event.EXPIRED)) check(Phase.READY, e, Action.CANCEL)
    }

    // The overlay permission can be taken away while the button is showing; cancel and record must still work.
    @Test fun readyDoesNotDependOnTheFloatPermission() {
        check(Phase.READY, Event.TAP, Action.RECORD, canFloat = false)
        check(Phase.READY, Event.STOP, Action.CANCEL, canFloat = false)
    }

    @Test fun aRecordingIsFinishedNotCancelled() {
        check(Phase.RECORDING, Event.STOP, Action.FINISH)
        check(Phase.RECORDING, Event.SHARE_ENDED, Action.FINISH)
    }

    // A full phone: stop while the file can still be finished. Later the whole recording would be lost.
    @Test fun aRecordingEndsBeforeTheStorageIsFull() {
        assertTrue(RecordRules.storageFull(49_999_999))
        assertFalse(RecordRules.storageFull(50_000_000))
        check(Phase.RECORDING, Event.STORAGE_FULL, Action.FINISH)
        for (p in Phase.entries - Phase.RECORDING) check(p, Event.STORAGE_FULL, Action.NOTHING)
    }

    @Test fun aSecondBeginChangesNothing() {
        for (p in Phase.entries - Phase.IDLE) for (e in listOf(Event.BEGIN, Event.BEGIN_NOW)) check(p, e, Action.NOTHING)
    }

    // The bar is not in the video, so nothing has to be hidden before the press or after Resume.
    @Test fun theBarCutsNothingAroundThePress() {
        for (watched in listOf(true, false)) {
            assertEquals(0L, RecordRules.rewindUs(fromBar = true, watched))
            assertEquals(0L, RecordRules.tailUs(fromBar = true, watched))
        }
    }

    @Test fun theMenuKeepsItsCuts() {
        assertEquals(350_000L, RecordRules.rewindUs(fromBar = false, watched = true))
        assertEquals(1_500_000L, RecordRules.rewindUs(fromBar = false, watched = false))
        assertEquals(250_000L, RecordRules.tailUs(fromBar = false, watched = true))
        assertEquals(RecordRules.BLIND_TAIL_US, RecordRules.tailUs(fromBar = false, watched = false))
    }

    // B38: Android repeats a still picture 10 times (kRepeatLastFrameCount). The repeats must reach past the longest
    // stretch that is thrown away, with one picture to spare in case the first request for a key frame is lost.
    @Test fun aStillScreenStillGivesAPictureAfterTheCut() {
        val skips = Event.entries.flatMap { e -> listOf(true, false).map { RecordRules.startSkipUs(e, it) } }
        val tails = listOf(true, false).flatMap { b -> listOf(true, false).map { RecordRules.tailUs(b, it) } }
        val longest = (skips + tails).max()
        assertTrue("repeats end after ${10 * RecordRules.REPEAT_US} us, cut lasts $longest us", 9 * RecordRules.REPEAT_US >= longest)
    }

    @Test fun stopOnTheBarFinishesOnce() {
        check(Phase.RECORDING, Event.BAR_STOP, Action.FINISH)
        for (p in Phase.entries - Phase.RECORDING) check(p, Event.BAR_STOP, Action.NOTHING)
    }

    // Late events: a tap or a "share ended" that arrives after a cancel, or while the file is being finished.
    @Test fun lateEventsDoNothing() {
        for (e in listOf(Event.TAP, Event.STOP, Event.SHARE_ENDED, Event.EXPIRED)) check(Phase.IDLE, e, Action.NOTHING)
        for (e in Event.entries) check(Phase.STOPPING, e, Action.NOTHING)
        check(Phase.RECORDING, Event.EXPIRED, Action.NOTHING)
    }
}
