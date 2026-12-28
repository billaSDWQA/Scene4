package com.omarea.library.hardware

import android.util.Log
import com.omarea.Scene
import com.omarea.common.shell.KeepShellPublic
import com.omarea.library.shell.CpuFrequencyUtils
import com.omarea.library.shell.GpuUtils
import com.omarea.vtools.services.A55PerformanceService

/**
 * Routes Scene's original four mode identifiers into the A55 adaptive controller.
 * No legacy shell profile or static frequency writer runs alongside the service.
 */
object A55OfficialModeAdapter {
    internal fun controllerMode(mode: String): A55PerformanceController.Mode? = when (mode) {
        "powersave" -> A55PerformanceController.Mode.POWER_SAVE
        "balance" -> A55PerformanceController.Mode.BALANCED
        "performance" -> A55PerformanceController.Mode.PERFORMANCE
        "fast" -> A55PerformanceController.Mode.AGGRESSIVE
        else -> null
    }

    fun isSupported(): Boolean {
        if (!DeviceBuildIdentity.current().isSamsungA5560()) return false
        if (!KeepShellPublic.checkRoot()) return false
        val cpu = CpuFrequencyUtils()
        if (cpu.getClusterInfo().size != 2) return false
        for (cluster in 0..1) {
            if (cpu.getAvailableFrequencies(cluster).size < 2 ||
                cpu.getAvailableGovernors(cluster).isEmpty()) return false
        }
        return GpuUtils.isA55GPU() && GpuUtils.getAvailableFreqs().size >= 2 &&
            GpuUtils.getGovernors().isNotEmpty()
    }

    fun apply(mode: String): Boolean {
        val selected = controllerMode(mode) ?: return false
        if (!isSupported()) return false
        val context = Scene.context.applicationContext
        val controller = A55PerformanceController(context)
        val initial = try {
            controller.applyMode(selected)
        } catch (ex: Exception) {
            Log.e("Scene4-A55", "Initial adaptive policy failed: $mode", ex)
            return false
        }
        if (!initial.ok) {
            Log.w("Scene4-A55", "Initial adaptive policy rejected: " + initial.message)
            return false
        }
        return try {
            // The first tick saved the original baseline; the foreground service
            // reuses it and continuously adapts the same selected Scene mode.
            A55PerformanceService.start(context, selected)
            true
        } catch (ex: Exception) {
            val restored = controller.restoreBaseline()
            Log.e("Scene4-A55", "Unable to start adaptive service; restored=$restored", ex)
            false
        }
    }
}
