package com.livetranslate.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayRefreshRateTest {
    @Test
    fun selectsHighestRefreshRateAtActiveResolution() {
        val modes = listOf(
            DisplayRefreshRate.ModeSpec(modeId = 1, width = 1080, height = 2400, refreshRate = 60f),
            DisplayRefreshRate.ModeSpec(modeId = 2, width = 1080, height = 2400, refreshRate = 120f),
            DisplayRefreshRate.ModeSpec(modeId = 3, width = 1080, height = 2400, refreshRate = 144f),
            DisplayRefreshRate.ModeSpec(modeId = 4, width = 1440, height = 3200, refreshRate = 165f),
        )
        val picked = DisplayRefreshRate.pickHighestRefreshMode(
            modes = modes,
            activeWidth = 1080,
            activeHeight = 2400,
        )
        assertEquals(3, picked?.modeId)
        assertEquals(144f, picked?.refreshRate)
    }

    @Test
    fun fallsBackToGlobalFastestWhenActiveResolutionUnmatched() {
        val modes = listOf(
            DisplayRefreshRate.ModeSpec(modeId = 1, width = 1080, height = 2400, refreshRate = 60f),
            DisplayRefreshRate.ModeSpec(modeId = 2, width = 1080, height = 2400, refreshRate = 120f),
        )
        val picked = DisplayRefreshRate.pickHighestRefreshMode(
            modes = modes,
            activeWidth = 720,
            activeHeight = 1600,
        )
        assertEquals(2, picked?.modeId)
        assertNull(DisplayRefreshRate.pickHighestRefreshMode(emptyList(), 1080, 2400))
    }
}
