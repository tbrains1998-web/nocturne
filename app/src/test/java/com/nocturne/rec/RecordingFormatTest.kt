package com.nocturne.rec

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingFormatTest {
    @Test fun durationUnderAnHour() {
        assertEquals("0:00", RecordingFormat.duration(0))
        assertEquals("0:00", RecordingFormat.duration(999))
        assertEquals("0:07", RecordingFormat.duration(7_000))
        assertEquals("1:05", RecordingFormat.duration(65_000))
    }

    @Test fun durationFromAnHour() {
        assertEquals("1:02:03", RecordingFormat.duration(3_723_000))
    }

    @Test fun negativeDurationIsZero() {
        assertEquals("0:00", RecordingFormat.duration(-5))
    }

    @Test fun secondsHaveOneDigit() {
        assertEquals("2.3", RecordingFormat.seconds(2334))
        assertEquals("14.0", RecordingFormat.seconds(14_010))
    }
}
