package com.omarea.library.hardware

import android.util.Log
import com.omarea.common.shell.KeepShellPublic
import com.omarea.library.shell.CpuFrequencyUtils
import com.omarea.library.shell.GpuUtils
import com.omarea.model.CpuClusterStatus
import com.omarea.model.CpuStatus

/** A55 adapter for Scene's existing four mode identifiers. */
object A55OfficialModeAdapter {
    private data class Tuning(
        val cpuMin: Int, val cpuMax: Int, val gpuMin: Int, val gpuMax: Int,
        val cpuGovernors: List<String>, val gpuGovernors: List<String>
    )

    private fun tuning(mode: String): Tuning? = when (mode) {
        "powersave" -> Tuning(0, 65, 0, 65,
            listOf("schedutil", "energy_aware", "conservative", "powersave"),
            listOf("conservative", "interactive", "static"))
        "balance" -> Tuning(5, 78, 0, 80,
            listOf("schedutil", "energy_aware", "conservative"),
            listOf("interactive", "conservative", "static"))
        "performance" -> Tuning(10, 92, 0, 95,
            listOf("schedutil", "energy_aware", "performance"),
            listOf("interactive", "static", "conservative"))
        "fast" -> Tuning(15, 100, 0, 100,
            listOf("schedutil", "performance", "energy_aware"),
            listOf("interactive", "static", "conservative"))
        else -> null
    }

    private fun choose(values: Array<String>, percent: Int): String? {
        val sorted = values.mapNotNull { it.trim().toLongOrNull() }
            .filter { it > 0L }.distinct().sorted()
        if (sorted.isEmpty()) return null
        return sorted[((sorted.size - 1) * percent / 100.0).toInt()].toString()
    }

    private fun governor(values: Array<String>, preference: List<String>): String? =
        preference.firstOrNull { candidate -> values.any { it.trim() == candidate } }

    fun isSupported(): Boolean {
        if (!DeviceBuildIdentity.current().isSamsungA5560()) return false
        if (!KeepShellPublic.checkRoot()) return false
        val cpu = CpuFrequencyUtils()
        if (cpu.getClusterInfo().size != 2) return false
        for (cluster in 0..1) {
            if (cpu.getAvailableFrequencies(cluster).isEmpty() ||
                cpu.getAvailableGovernors(cluster).isEmpty()) return false
        }
        return GpuUtils.isA55GPU() && GpuUtils.getAvailableFreqs().isNotEmpty() &&
            GpuUtils.getGovernors().isNotEmpty()
    }

    fun apply(mode: String): Boolean {
        val plan = tuning(mode) ?: return false
        if (!isSupported()) return false
        val cpu = CpuFrequencyUtils()
        val target = CpuStatus()
        val oldCpu = CpuStatus()
        for (cluster in 0..1) {
            val frequencies = cpu.getAvailableFrequencies(cluster)
            val min = choose(frequencies, plan.cpuMin) ?: return false
            val max = choose(frequencies, plan.cpuMax) ?: return false
            val gov = governor(cpu.getAvailableGovernors(cluster), plan.cpuGovernors) ?: return false
            if (min.toLong() > max.toLong()) return false
            target.cpuClusterStatuses.add(CpuClusterStatus().apply {
                min_freq = min
                max_freq = max
                governor = gov
            })
            val old = CpuClusterStatus().apply {
                min_freq = cpu.getCurrentMinFrequency(cluster)
                max_freq = cpu.getCurrentMaxFrequency(cluster)
                governor = cpu.getCurrentScalingGovernor(cluster)
            }
            if (old.min_freq.isNullOrBlank() || old.max_freq.isNullOrBlank() ||
                old.governor.isNullOrBlank()) return false
            oldCpu.cpuClusterStatuses.add(old)
        }

        val oldGpuMin = GpuUtils.getMinFreq().trim()
        val oldGpuMax = GpuUtils.getMaxFreq().trim()
        val oldGpuGovernor = GpuUtils.getGovernor().trim()
        val gpuMin = choose(GpuUtils.getAvailableFreqs(), plan.gpuMin) ?: return false
        val gpuMax = choose(GpuUtils.getAvailableFreqs(), plan.gpuMax) ?: return false
        val gpuGovernor = governor(GpuUtils.getGovernors(), plan.gpuGovernors) ?: return false
        if (gpuMin.toLong() >= gpuMax.toLong()) return false

        val cpuCommands = cpu.buildShell(target)
        if (cpuCommands.isEmpty()) return false
        val cpuOutput = KeepShellPublic.doCmdSync(cpuCommands.joinToString("\n"))
        if (cpuOutput == "error" || !cpu.verifyA55CpuProfile(target)) {
            Log.e("Scene4-A55", "CPU profile write/read-back failed: " + mode)
            return false
        }

        if (!applyGpu(gpuMin, gpuMax, gpuGovernor)) {
            val rollbackCommands = cpu.buildShell(oldCpu)
            if (rollbackCommands.isNotEmpty()) KeepShellPublic.doCmdSync(rollbackCommands.joinToString("\n"))
            Log.e("Scene4-A55", "GPU apply failed; CPU rollback verified=" + cpu.verifyA55CpuProfile(oldCpu))
            restoreGpu(oldGpuMin, oldGpuMax, oldGpuGovernor)
            return false
        }
        return true
    }

    private fun applyGpu(min: String, max: String, governor: String): Boolean {
        val oldMin = GpuUtils.getMinFreq().trim()
        val oldMax = GpuUtils.getMaxFreq().trim()
        val oldGovernor = GpuUtils.getGovernor().trim()
        try {
            val currentMin = oldMin.toLong()
            val currentMax = oldMax.toLong()
            val targetMin = min.toLong()
            val targetMax = max.toLong()
            val limitsOk = when {
                targetMax < currentMin -> GpuUtils.setA55MinFreq(min) && GpuUtils.setA55MaxFreq(max)
                targetMin > currentMax -> GpuUtils.setA55MaxFreq(max) && GpuUtils.setA55MinFreq(min)
                else -> GpuUtils.setA55MinFreq(min) && GpuUtils.setA55MaxFreq(max)
            }
            if (!limitsOk || !GpuUtils.setA55Governor(governor)) {
                restoreGpu(oldMin, oldMax, oldGovernor)
                return false
            }
            val verified = GpuUtils.getMinFreq().trim() == min &&
                GpuUtils.getMaxFreq().trim() == max &&
                GpuUtils.getGovernor().trim() == governor
            if (!verified) restoreGpu(oldMin, oldMax, oldGovernor)
            return verified
        } catch (ex: Exception) {
            restoreGpu(oldMin, oldMax, oldGovernor)
            return false
        }
    }

    private fun restoreGpu(min: String, max: String, governor: String) {
        try {
            val currentMin = GpuUtils.getMinFreq().trim().toLong()
            val currentMax = GpuUtils.getMaxFreq().trim().toLong()
            val oldMin = min.toLong()
            val oldMax = max.toLong()
            when {
                oldMax < currentMin -> {
                    GpuUtils.setA55MinFreq(min)
                    GpuUtils.setA55MaxFreq(max)
                }
                oldMin > currentMax -> {
                    GpuUtils.setA55MaxFreq(max)
                    GpuUtils.setA55MinFreq(min)
                }
                else -> {
                    GpuUtils.setA55MinFreq(min)
                    GpuUtils.setA55MaxFreq(max)
                }
            }
            if (governor.isNotEmpty()) GpuUtils.setA55Governor(governor)
        } catch (ignored: Exception) {
            Log.e("Scene4-A55", "GPU rollback failed")
        }
    }
}
