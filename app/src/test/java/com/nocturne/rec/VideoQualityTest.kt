package com.nocturne.rec

import com.nocturne.rec.VideoQuality.HIGH
import com.nocturne.rec.VideoQuality.MAX
import com.nocturne.rec.VideoQuality.MEDIUM
import com.nocturne.rec.VideoQuality.SMALL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoQualityTest {
    private fun plan(q: VideoQuality, w: Int = 1080, h: Int = 2424, limits: EncoderLimits = EncoderLimits()) =
        q.plan(w, h, limits)

    private fun size(p: VideoPlan) = p.width to p.height

    @Test fun maxIsFullSizeAndTheOldBitrate() {
        assertEquals(1080 to 2424, size(plan(MAX)))
        assertEquals(11_780_640, plan(MAX).bitrate)
    }

    @Test fun mediumAndHighKeepFullSizeWithLessData() {
        assertEquals(1080 to 2424, size(plan(MEDIUM)))
        assertEquals(4_950_000.0, plan(MEDIUM).bitrate.toDouble(), 10_000.0)
        assertEquals(1080 to 2424, size(plan(HIGH)))
        assertEquals(7_780_000.0, plan(HIGH).bitrate.toDouble(), 10_000.0)
    }

    @Test fun smallIs720pInTheSameShape() {
        assertEquals(720 to 1616, size(plan(SMALL)))
        assertEquals(3_000_000.0, plan(SMALL).bitrate.toDouble(), 50_000.0)
    }

    @Test fun mbPerMinute() {
        assertEquals(listOf(24, 39, 60, 90), VideoQuality.entries.map { VideoQuality.mbPerMinute(plan(it).bitrate) })
    }

    @Test fun landscapeIsTheSameAsPortrait() {
        for (q in VideoQuality.entries) {
            val p = plan(q)
            val l = plan(q, 2424, 1080)
            assertEquals(q.name, p.height to p.width, size(l))
            assertEquals(q.name, p.bitrate, l.bitrate)
        }
        assertEquals(1616 to 720, size(plan(SMALL, 2424, 1080)))
    }

    @Test fun smallNeverEnlarges() {
        assertEquals(540 to 1200, size(plan(SMALL, 540, 1200)))
        assertEquals(720 to 1600, size(plan(SMALL, 720, 1600)))
    }

    /** A screen that is already 720p or less keeps its size on Small, so only the bitrate can make it smaller. */
    @Test fun everyStepIsBiggerThanTheOneBeforeOnAnyScreen() {
        for ((w, h) in listOf(540 to 1200, 720 to 1600, 800 to 1280, 1080 to 2424, 1440 to 3120, 1840 to 2208)) {
            val rates = VideoQuality.entries.map { plan(it, w, h).bitrate }
            assertTrue("$w x $h: $rates", rates.zipWithNext().all { (a, b) -> a < b })
        }
    }

    @Test fun sizesStayAlignedForTheEncoder() {
        val by16 = EncoderLimits(widthAlign = 16, heightAlign = 16)
        assertEquals(1072 to 2416, size(plan(MAX, limits = by16)))
        assertEquals(720 to 1616, size(plan(SMALL, limits = by16)))
        assertEquals(720 to 1600, size(plan(SMALL, 1080, 2400, by16)))
        assertEquals(720 to 1552, size(plan(SMALL, 1440, 3120, by16)))
    }

    @Test fun tooBigForTheEncoderStepsDown() {
        val max1920 = EncoderLimits(isSizeSupported = { w, h -> maxOf(w, h) <= 1920 })
        assertEquals(808 to 1816, size(plan(MAX, limits = max1920))) // five steps of 5% down, rounded down to even
        assertEquals(720 to 1616, size(plan(SMALL, limits = max1920)))
    }

    @Test fun bitrateStaysInsideTheEncoderRange() {
        val limits = EncoderLimits(clampBitrate = { it.coerceIn(4_000_000, 8_000_000) })
        assertEquals(8_000_000, plan(MAX, limits = limits).bitrate)
        assertEquals(4_000_000, plan(SMALL, limits = limits).bitrate)
    }

    @Test fun noUsableSizeFallsBackTo720p() {
        val none = EncoderLimits(isSizeSupported = { _, _ -> false })
        for (q in VideoQuality.entries) assertEquals(720 to 1280, size(plan(q, limits = none)))
        assertEquals(listOf(1_560_000, 2_520_000, 3_960_000, 6_000_000), VideoQuality.entries.map { plan(it, limits = none).bitrate })
    }

    @Test fun badSavedStepIsClamped() {
        assertEquals(SMALL, VideoQuality.of(-3))
        assertEquals(MEDIUM, VideoQuality.of(1))
        assertEquals(MAX, VideoQuality.of(99))
    }
}