package com.omarea.library.hardware

import org.junit.Assert.assertEquals
import org.junit.Test

class A55ThermalPolicyTest {
    @Test
    fun derivesStagesFromLowestPassiveCpuGpuTrip() {
        val envelope = A55ThermalPolicy.envelopeFromPassiveTrips(listOf(88.0, 85.0, 90.0))
        assertEquals(65.0, envelope.stage1EnterC, 0.001)
        assertEquals(70.0, envelope.stage2EnterC, 0.001)
        assertEquals(75.0, envelope.stage3EnterC, 0.001)
    }

    @Test
    fun fallsBackConservativelyWhenNoPassiveTripIsReadable() {
        val envelope = A55ThermalPolicy.envelopeFromPassiveTrips(emptyList())
        assertEquals(60.0, envelope.stage1EnterC, 0.001)
        assertEquals(65.0, envelope.stage2EnterC, 0.001)
        assertEquals(70.0, envelope.stage3EnterC, 0.001)
    }

    @Test
    fun ignoresInvalidOrNonSiliconTripValues() {
        val envelope = A55ThermalPolicy.envelopeFromPassiveTrips(listOf(-1.0, 30.0, 500.0, 88.0))
        assertEquals(68.0, envelope.stage1EnterC, 0.001)
    }

    @Test
    fun raisesStageAtDerivedBoundaries() {
        val envelope = A55ThermalPolicy.envelopeFromPassiveTrips(listOf(85.0))
        assertEquals(1, A55ThermalPolicy.nextStage(0, 65.0, envelope))
        assertEquals(2, A55ThermalPolicy.nextStage(0, 70.0, envelope))
        assertEquals(3, A55ThermalPolicy.nextStage(0, 75.0, envelope))
    }

    @Test
    fun releasesOneStageAtATimeOnlyAfterHysteresisCools() {
        val envelope = A55ThermalPolicy.envelopeFromPassiveTrips(listOf(85.0))
        assertEquals(3, A55ThermalPolicy.nextStage(3, 73.0, envelope))
        assertEquals(2, A55ThermalPolicy.nextStage(3, 71.0, envelope))
        assertEquals(1, A55ThermalPolicy.nextStage(2, 66.0, envelope))
        assertEquals(0, A55ThermalPolicy.nextStage(1, 61.0, envelope))
    }

    @Test
    fun missingTemperatureKeepsCurrentStage() {
        val envelope = A55ThermalPolicy.envelopeFromPassiveTrips(listOf(85.0))
        assertEquals(2, A55ThermalPolicy.nextStage(2, null, envelope))
    }
}
