package com.nocturne.rec

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerRulesTest {
    // B10: a video the user paused stays paused when they come back.
    @Test fun pausedVideoStaysPausedOnResume() {
        assertFalse(PlayerRules.playOnResume(wasPlaying = false, positionMs = 5_000, before = true))
    }

    @Test fun playingVideoKeepsPlaying() {
        assertTrue(PlayerRules.playOnResume(wasPlaying = true, positionMs = 5_000, before = false))
    }

    @Test fun beforeTheVideoIsReadyTheOldChoiceStays() {
        assertTrue(PlayerRules.playOnResume(wasPlaying = false, positionMs = 0, before = true))
        assertFalse(PlayerRules.playOnResume(wasPlaying = false, positionMs = 0, before = false))
    }
}
