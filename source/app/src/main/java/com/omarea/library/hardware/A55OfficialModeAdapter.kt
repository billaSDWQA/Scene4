package com.omarea.library.hardware

import android.util.Log
import com.omarea.Scene
import com.omarea.vtools.services.A55PerformanceService

/**
 * Bridges Scene's original four mode identifiers to the A55's two adaptive
 * policies. The original Scene screens and profile IDs remain intact.
 */
object A55OfficialModeAdapter {
    fun isSupported(): Boolean {
        if (!DeviceBuildIdentity.current().isSamsungA5560()) return false
        if (!com.omarea.common.shell.KeepShellPublic.checkRoot()) return false
        val cpu = com.omarea.library.shell.CpuFrequencyUtils()
        if (cpu.getClusterInfo().size != 2) return false
        for (cluster in 0..1) {
            if (cpu.getAvailableFrequencies(cluster).size < 2 ||
                cpu.getAvailableGovernors(cluster).isEmpty()) return false
        }
        return com.omarea.library.shell.GpuUtils.isA55GPU() &&
            com.omarea.library.shell.GpuUtils.getAvailableFreqs().size >= 2 &&
            com.omarea.library.shell.GpuUtils.getGovernors().isNotEmpty()
    }

    /**
     * Scene powersave maps to POWER_SAVE. The remaining legacy identifiers
     * map to the single AGGRESSIVE adaptive policy; no static profile fights
     * the background controller after the first verified application.
     */
    fun apply(mode: String): Boolean {
        val aggressive = when (mode) {
            "powersave" -> false
            "balance", "performance", "fast" -> true
            else -> return false
        }
        if (!isSupported()) return false

        val context = Scene.context.applicationContext
        val controller = A55PerformanceController(context)
        val selected = if (aggressive) A55PerformanceController.Mode.AGGRESSIVE
            else A55PerformanceController.Mode.POWER_SAVE
        val firstTick = try {
            controller.applyMode(selected)
        } catch (ex: Exception) {
            Log.e("Scene4-A55", "Initial adaptive policy failed", ex)
            return false
        }
        if (!firstTick.ok) {
            Log.w("Scene4-A55", "Initial adaptive policy rejected: " + firstTick.message)
            return false
        }

        return try {
            // Baseline was persisted by the first tick; the foreground service
            // reuses it and continues the same adaptive policy every 2.5 seconds.
            A55PerformanceService.start(context, aggressive)
            true
        } catch (ex: Exception) {
            val restored = controller.restoreBaseline()
            Log.e("Scene4-A55", "Unable to start controller service; baseline restored=$restored", ex)
            false
        }
    }
}
