package com.nocturne.rec

import org.junit.Assert.assertEquals
import org.junit.Test

class BubbleSizeTest {
    @Test fun clampSmallKeepsRange() {
        assertEquals(0.15f, BubbleSize.clampSmall(0.05f), 0f)
        assertEquals(0.60f, BubbleSize.clampSmall(0.9f), 0f)
        assertEquals(0.3f, BubbleSize.clampSmall(0.3f), 0f)
    }

    @Test fun clampBigStaysAboveSmallPlusGap() {
        assertEquals(0.55f, BubbleSize.clampBig(0.5f, 0.4f), 1e-6f)
        assertEquals(0.95f, BubbleSize.clampBig(1.2f, 0.3f), 1e-6f)
        assertEquals(0.75f, BubbleSize.clampBig(0.5f, 0.6f), 1e-6f)
        assertEquals(0.8f, BubbleSize.clampBig(0.8f, 0.3f), 1e-6f)
    }

    @Test fun pxRounds() {
        assertEquals(324, BubbleSize.px(0.3f, 1080))
    }
}
