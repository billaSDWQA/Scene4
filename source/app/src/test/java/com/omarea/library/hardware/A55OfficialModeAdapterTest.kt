package com.omarea.library.hardware

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class A55OfficialModeAdapterTest {
    @Test
    fun parsesCpuMasksAndRejectsMalformedTokens() {
        assertArrayEquals(arrayOf("0", "1", "2", "3", "4", "5", "6", "7"),
            A55PolicySafety.parseCpuList("0-7"))
        assertArrayEquals(arrayOf("0", "2", "4", "6"),
            A55PolicySafety.parseCpuList("0,2,4,6"))
        assertArrayEquals(arrayOf("0", "1", "2", "3", "4", "5", "6", "7", "8"),
            A55PolicySafety.parseCpuList("0-8"))
        assertEquals(0, A55PolicySafety.parseCpuList("0,,2").size)
    }
}
