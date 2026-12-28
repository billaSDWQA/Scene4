package com.omarea.library.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class A55OfficialModeAdapterTest {
    @Test
    fun mapsAllFourSceneModesToDistinctA55FrequencyEnvelopes() {
        assertEquals(A55OfficialModeAdapter.ModeTuning(0, 93, 0, 38),
            A55OfficialModeAdapter.tuning("powersave", "SOURCE_SCENE_ACTIVE"))
        assertEquals(A55OfficialModeAdapter.ModeTuning(0, 83, 0, 68),
            A55OfficialModeAdapter.tuning("balance", "SOURCE_SCENE_ACTIVE"))
        assertEquals(A55OfficialModeAdapter.ModeTuning(0, 93, 0, 87),
            A55OfficialModeAdapter.tuning("performance", "SOURCE_SCENE_ACTIVE"))
        assertEquals(A55OfficialModeAdapter.ModeTuning(0, 100, 45, 100),
            A55OfficialModeAdapter.tuning("fast", "SOURCE_SCENE_ACTIVE"))
    }

    @Test
    fun conservativeSourceKeepsItsOriginalDistinctLimits() {
        assertEquals(A55OfficialModeAdapter.ModeTuning(0, 93, 0, 53),
            A55OfficialModeAdapter.tuning("balance", "SOURCE_SCENE_CONSERVATIVE"))
        assertEquals(A55OfficialModeAdapter.ModeTuning(0, 100, 34, 100),
            A55OfficialModeAdapter.tuning("fast", "SOURCE_SCENE_CONSERVATIVE"))
    }

    @Test
    fun rejectsUnknownSceneMode() {
        assertNull(A55OfficialModeAdapter.tuning("unknown", "SOURCE_SCENE_ACTIVE"))
    }
}
