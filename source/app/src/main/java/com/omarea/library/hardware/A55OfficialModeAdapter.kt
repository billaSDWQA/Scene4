package com.omarea.library.hardware

import android.util.Log
import com.omarea.Scene
import com.omarea.vtools.services.A55PerformanceService
import com.omarea.common.shell.KeepShellPublic
import com.omarea.library.shell.CpuFrequencyUtils
import com.omarea.library.shell.GpuUtils
import com.omarea.model.CpuClusterStatus
import com.omarea.model.CpuStatus
import com.omarea.scene_mode.ModeSwitcher

/**
 * Translates Scene 4.7.3's original active/conservative mode profiles to the
 * live SM-A5560 policy, cpuset, CPU-online and Xclipse interfaces.
 * It does not run the legacy Exynos5 shell script or a second scheduler.
 */
object A55OfficialModeAdapter {
    internal data class ModeTuning(
        val littleMin: Int,
        val littleMax: Int,
        val bigMin: Int,
        val bigMax: Int
    )

    private val cpusetGroups = listOf(
        "system-background", "background", "foreground", "top-app", "dexopt"
    )

    internal fun tuning(mode: String, source: String): ModeTuning? {
        val conservative = source == ModeSwitcher.SOURCE_SCENE_CONSERVATIVE
        return when (mode) {
            "powersave" -> ModeTuning(0, 93, 0, 38)
            "balance" -> if (conservative) ModeTuning(0, 93, 0, 53)
                else ModeTuning(0, 83, 0, 68)
            "performance" -> ModeTuning(0, 93, 0, 87)
            "fast" -> if (conservative) ModeTuning(0, 100, 34, 100)
                else ModeTuning(0, 100, 45, 100)
            else -> null
        }
    }

    private fun choose(values: Array<String>, percent: Int, roundUp: Boolean): String? {
        val sorted = values.mapNotNull { it.trim().toLongOrNull() }
            .filter { it > 0L }.distinct().sorted()
        if (sorted.isEmpty()) return null
        val target = sorted.last() * percent / 100L
        return (if (roundUp) sorted.firstOrNull { it >= target } else sorted.lastOrNull { it <= target })
            ?.toString() ?: sorted.last().toString()
    }

    private fun chooseGovernor(values: Array<String>): String? {
        val preference = listOf("energy_aware", "schedutil", "conservative", "powersave", "performance")
        return preference.firstOrNull { candidate -> values.any { it.trim() == candidate } }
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
        for (group in cpusetGroups) if (cpu.getA55CpuSet(group).isBlank()) return false
        for (core in listOf(1, 2, 3, 5, 6, 7)) {
            if (!cpu.isA55CoreOnlineNodeWritable(core)) return false
        }
        return GpuUtils.isA55GPU() && GpuUtils.getAvailableFreqs().size >= 2 &&
            GpuUtils.getGovernors().isNotEmpty()
    }

    fun apply(mode: String, source: String): Boolean {
        val plan = tuning(mode, source) ?: return false
        // Stop any legacy adaptive service even if a later capability check fails;
        // otherwise its sticky writer could keep fighting the official profile.
        if (!A55PerformanceService.stopAndRestore(Scene.context.applicationContext)) {
            Log.e("Scene4-A55", "Adaptive baseline restore failed; refusing overlapping writers")
            return false
        }
        if (!isSupported()) return false
        val cpu = CpuFrequencyUtils()

        val targetCpu = CpuStatus()
        val oldCpu = CpuStatus()
        for (cluster in 0..1) {
            val frequencies = cpu.getAvailableFrequencies(cluster)
            val minPercent = if (cluster == 0) plan.littleMin else plan.bigMin
            val maxPercent = if (cluster == 0) plan.littleMax else plan.bigMax
            val min = choose(frequencies, minPercent, true) ?: return false
            val max = choose(frequencies, maxPercent, false) ?: return false
            val governor = chooseGovernor(cpu.getAvailableGovernors(cluster)) ?: return false
            if (min.toLong() > max.toLong()) return false
            targetCpu.cpuClusterStatuses.add(CpuClusterStatus().apply {
                min_freq = min
                max_freq = max
                this.governor = governor
            })
            val old = CpuClusterStatus().apply {
                min_freq = cpu.getCurrentMinFrequency(cluster)
                max_freq = cpu.getCurrentMaxFrequency(cluster)
                this.governor = cpu.getCurrentScalingGovernor(cluster)
            }
            if (old.min_freq.isNullOrBlank() || old.max_freq.isNullOrBlank() ||
                old.governor.isNullOrBlank()) return false
            oldCpu.cpuClusterStatuses.add(old)
        }

        val oldCpuSets = linkedMapOf<String, String>()
        for (group in cpusetGroups) {
            val value = cpu.getA55CpuSet(group)
            if (value.isBlank()) return false
            oldCpuSets[group] = value
        }
        val oldOnline = (0..7).map { cpu.getCoreOnlineState(it) }
        val oldGpuMin = GpuUtils.getMinFreq().trim()
        val oldGpuMax = GpuUtils.getMaxFreq().trim()
        val oldGpuGovernor = GpuUtils.getGovernor().trim()
        if (oldGpuMin.isEmpty() || oldGpuMax.isEmpty() || oldGpuGovernor.isEmpty()) return false

        // These masks are the common cpuset() values in Scene's original
        // Exynos5 base profiles. A55's dexopt group replaces the old dex2oat group.
        val targetCpuSets = linkedMapOf(
            "system-background" to "0-3",
            "background" to "0-1",
            "foreground" to "0-7",
            "top-app" to "0-7",
            "dexopt" to "0-6"
        )
        val targetOnline = (0..7).map { core ->
            if (mode == "powersave") core !in listOf(6, 7) else true
        }

        fun rollbackCpuAndPlatform(): Boolean {
            var ok = true
            val rollbackCommands = cpu.buildShell(oldCpu)
            if (rollbackCommands.isNotEmpty()) {
                KeepShellPublic.doCmdSync(rollbackCommands.joinToString("\n"))
            }
            ok = cpu.verifyA55CpuProfile(oldCpu) && ok
            for (group in cpusetGroups) {
                if (!cpu.setA55CpuSet(group, oldCpuSets[group] ?: "")) ok = false
            }
            // Bring previously-online cores up before attempting to offline others.
            for (core in 0..7) if (oldOnline[core] && !cpu.getCoreOnlineState(core)) {
                if (!cpu.setA55CoreOnlineState(core, true)) ok = false
            }
            for (core in 0..7) if (!oldOnline[core] && cpu.getCoreOnlineState(core)) {
                if (!cpu.setA55CoreOnlineState(core, false)) ok = false
            }
            return ok
        }

        // First establish the requested online set; CPU0 and CPU4 remain online.
        for (core in 0..7) {
            if (targetOnline[core] && !cpu.getCoreOnlineState(core) &&
                !cpu.setA55CoreOnlineState(core, true)) {
                Log.e("Scene4-A55", "Unable to online cpu" + core)
                rollbackCpuAndPlatform()
                return false
            }
        }
        for (core in 0..7) {
            if (!targetOnline[core] && cpu.getCoreOnlineState(core) &&
                !cpu.setA55CoreOnlineState(core, false)) {
                Log.e("Scene4-A55", "Unable to offline cpu" + core)
                rollbackCpuAndPlatform()
                return false
            }
        }

        for ((group, mask) in targetCpuSets) {
            if (!cpu.setA55CpuSet(group, mask)) {
                Log.e("Scene4-A55", "cpuset read-back failed: " + group)
                rollbackCpuAndPlatform()
                return false
            }
        }

        val cpuCommands = cpu.buildShell(targetCpu)
        if (cpuCommands.isEmpty()) {
            rollbackCpuAndPlatform()
            return false
        }
        val cpuOutput = KeepShellPublic.doCmdSync(cpuCommands.joinToString("\n"))
        if (cpuOutput == "error" || !cpu.verifyA55CpuProfile(targetCpu)) {
            val restored = rollbackCpuAndPlatform()
            Log.e("Scene4-A55", "CPU mode failed read-back; rollback=$restored")
            return false
        }

        val gpuMin = choose(GpuUtils.getAvailableFreqs(), 0, true) ?: run {
            rollbackCpuAndPlatform()
            return false
        }
        val gpuMax = choose(GpuUtils.getAvailableFreqs(), 100, false) ?: run {
            rollbackCpuAndPlatform()
            return false
        }
        val gpuGovernor = if (source == ModeSwitcher.SOURCE_SCENE_CONSERVATIVE) "conservative" else "interactive"
        val allowedGpuGovernor = GpuUtils.getGovernors().firstOrNull { it == gpuGovernor }
            ?: GpuUtils.getGovernors().firstOrNull { it == "conservative" }
            ?: GpuUtils.getGovernors().firstOrNull { it == "static" }
            ?: run {
                rollbackCpuAndPlatform()
                return false
            }

        if (!applyGpu(gpuMin, gpuMax, allowedGpuGovernor)) {
            val restoredCpu = rollbackCpuAndPlatform()
            restoreGpu(oldGpuMin, oldGpuMax, oldGpuGovernor)
            Log.e("Scene4-A55", "GPU mode failed; CPU/platform rollback=$restoredCpu")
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
