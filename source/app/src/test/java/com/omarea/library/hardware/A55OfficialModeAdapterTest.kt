package com.omarea.library.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class A55OfficialModeAdapterTest {
    @Test
    fun mapsAllFourSceneModesToDistinctAdaptivePolicies() {
        assertEquals(A55PerformanceController.Mode.POWER_SAVE,
            A55OfficialModeAdapter.controllerMode("powersave"))
        assertEquals(A55PerformanceController.Mode.BALANCED,
            A55OfficialModeAdapter.controllerMode("balance"))
        assertEquals(A55PerformanceController.Mode.PERFORMANCE,
            A55OfficialModeAdapter.controllerMode("performance"))
        assertEquals(A55PerformanceController.Mode.AGGRESSIVE,
            A55OfficialModeAdapter.controllerMode("fast"))
    }

    @Test
    fun rejectsUnknownSceneMode() {
        assertNull(A55OfficialModeAdapter.controllerMode("unknown"))
    }
}
