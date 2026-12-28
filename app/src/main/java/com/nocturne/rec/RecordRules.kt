package com.nocturne.rec

/** What [RecorderService] is doing. READY: the record button floats on screen and nothing is recorded yet. */
enum class Phase { IDLE, READY, RECORDING, STOPPING }

/** Plain start / stop rules, kept free of Android objects so JVM tests can check them. */
object RecordRules {
    enum class Event {
        /** BEGIN in the app, after Android allowed the screen share. */
        BEGIN,
        /** The Record tile, after Android allowed the screen share. */
        BEGIN_NOW,
        /** The floating button. */
        TAP,
        /** Record in the notification, so the pull-down menu is open. */
        MENU_RECORD,
        /** The app's big button, the Record tile, or Stop / Cancel in the notification. */
        STOP,
        /** Stop on the hidden bar ([ControlBar]). */
        BAR_STOP,
        /** Android ended the screen share. */
        SHARE_ENDED,
        /** The screen share waited so long that Android would refuse to use it. */
        EXPIRED,
        /** Hardly any space is left on the phone, or the video file takes no more. */
        STORAGE_FULL,
    }

    // How far back to cut when the menu opens, and how long to keep cutting after it closes (microseconds).
    // With the menu watcher on we know the moment it opens; without it we can only guess from button presses.
    private const val WATCHED_REWIND_US = 350_000L
    private const val WATCHED_TAIL_US = 250_000L
    private const val BLIND_REWIND_US = 1_500_000L
    const val BLIND_TAIL_US = 900_000L

    enum class Action { NOTHING, GET_READY, RECORD, CANCEL, FINISH }

    /** shortcut: nothing leads to [Phase.READY] and its red button any more; take them out at the next clean-up. */
    fun next(phase: Phase, event: Event, canFloat: Boolean): Action = when (phase) {
        Phase.IDLE -> when (event) {
            Event.BEGIN -> Action.RECORD // never wait for a second tap: it is easy to miss, and then nothing is recorded (B60)
            Event.BEGIN_NOW -> Action.RECORD
            else -> Action.NOTHING
        }
        Phase.READY -> when (event) {
            Event.TAP, Event.MENU_RECORD -> Action.RECORD
            Event.STOP, Event.SHARE_ENDED, Event.EXPIRED -> Action.CANCEL
            Event.BEGIN, Event.BEGIN_NOW, Event.BAR_STOP, Event.STORAGE_FULL -> Action.NOTHING
        }
        Phase.RECORDING -> when (event) {
            Event.STOP, Event.BAR_STOP, Event.SHARE_ENDED, Event.STORAGE_FULL -> Action.FINISH
            else -> Action.NOTHING
        }
        Phase.STOPPING -> Action.NOTHING
    }

    /** With less than this left no recording starts, and a running one ends: finishing the file also needs space. */
    private const val MIN_FREE_BYTES = 50_000_000L

    fun storageFull(freeBytes: Long) = freeBytes < MIN_FREE_BYTES

    /** How far back a cut reaches when it starts. The bar is not in the video, so its Pause and Stop cut nothing before the press. */
    fun rewindUs(fromBar: Boolean, watched: Boolean): Long = if (fromBar) 0 else if (watched) WATCHED_REWIND_US else BLIND_REWIND_US

    /** How long a cut goes on after it ends: the menu slides away, the bar has nothing to hide. */
    fun tailUs(fromBar: Boolean, watched: Boolean): Long = if (fromBar) 0 else if (watched) WATCHED_TAIL_US else BLIND_TAIL_US

    /**
     * How long the picture must stand still before Android gives it to the encoder again. Android does that only 10 times
     * in a row, so this is also how long a still screen keeps giving pictures: 1 s, longer than anything that is thrown
     * away below or in [tailUs]. With a shorter time a still screen could give no picture at all after a cut.
     */
    const val REPEAT_US = 100_000L

    /**
     * How much of the start of a recording that [event] started is thrown away, in microseconds.
     * [watched]: [ShadeWatcher] is on, so an open menu is cut exactly and needs no guess here.
     */
    fun startSkipUs(event: Event, watched: Boolean): Long = when {
        event == Event.TAP -> 200_000L // only a last frame that may still show the button
        event == Event.MENU_RECORD && !watched -> BLIND_TAIL_US
        else -> 600_000L // the consent dialog fading away
    }
}
