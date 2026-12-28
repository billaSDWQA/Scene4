package com.omarea.library.hardware

/** Pure thermal envelope derived from the live passive trip points. */
internal data class A55ThermalEnvelope(
    val stage1EnterC: Double,
    val stage2EnterC: Double,
    val stage3EnterC: Double,
    val stage1ExitC: Double,
    val stage2ExitC: Double,
    val stage3ExitC: Double
)

internal object A55ThermalPolicy {
    /**
     * Start backing off 20/15/10 C before the lowest valid silicon passive trip.
     * If the driver exposes no passive trip, retain a conservative 60/65/70 C
     * fallback. This is a software limit only; Samsung thermal protections stay on.
     */
    fun envelopeFromPassiveTrips(passiveTripTempsC: List<Double>): A55ThermalEnvelope {
        val passive = passiveTripTempsC
            .filter { it in 70.0..130.0 }
            .minOrNull() ?: 80.0
        val stage1 = maxOf(45.0, passive - 20.0)
        val stage2 = maxOf(stage1 + 3.0, passive - 15.0)
        val stage3 = maxOf(stage2 + 3.0, passive - 10.0)
        return A55ThermalEnvelope(
            stage1EnterC = stage1,
            stage2EnterC = stage2,
            stage3EnterC = stage3,
            stage1ExitC = stage1 - 3.0,
            stage2ExitC = stage2 - 3.0,
            stage3ExitC = stage3 - 3.0
        )
    }

    /** One-stage-at-a-time release prevents oscillation around a trip boundary. */
    fun nextStage(currentStage: Int, temperatureC: Double?, envelope: A55ThermalEnvelope): Int {
        if (temperatureC == null || temperatureC !in 0.0..150.0) return currentStage.coerceIn(0, 3)
        var stage = currentStage.coerceIn(0, 3)
        when {
            temperatureC >= envelope.stage3EnterC -> stage = 3
            temperatureC >= envelope.stage2EnterC -> stage = maxOf(stage, 2)
            temperatureC >= envelope.stage1EnterC -> stage = maxOf(stage, 1)
        }
        if (stage == 3 && temperatureC < envelope.stage3ExitC) stage = 2
        if (stage == 2 && temperatureC < envelope.stage2ExitC) stage = 1
        if (stage == 1 && temperatureC < envelope.stage1ExitC) stage = 0
        return stage
    }
}
