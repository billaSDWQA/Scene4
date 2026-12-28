package com.omarea.library.hardware

import android.util.Log
import com.omarea.common.shell.KeepShellPublic
import com.omarea.library.shell.CpuFrequencyUtils
import com.omarea.library.shell.GpuUtils
import com.omarea.model.CpuClusterStatus
import com.omarea.model.CpuStatus
import com.omarea.scene_mode.ModeSwitcher

/**
 * Translates the original Scene 4.7.3 Exynos5 profile values to SM-A5560.
 * The four official modes and UI remain unchanged; unsupported legacy HMP,
 * interactive governor tunables, Mali voltage tables and charge-current nodes
 * are not written on Exynos 1480.
 */
object A55OfficialModeAdapter {
    @Volatile private var lastApplyReport: String = "尚未套用 A55 模式"
    fun getLastApplyReport(): String = lastApplyReport

    private data class ModeTuning(val littleMin: Long, val littleMax: Long,
                                  val bigMin: Long, val bigMax: Long)

    private fun tuning(mode: String, source: String): ModeTuning? {
        val conservative = source == ModeSwitcher.SOURCE_SCENE_CONSERVATIVE
        return when (mode) {
            "powersave" -> ModeTuning(50000, 1900000, 50000, 1040000)
            "balance" -> if (conservative) ModeTuning(100000, 1900000, 100000, 1456000)
                else ModeTuning(100000, 1690000, 100000, 1872000)
            "performance" -> ModeTuning(100000, 1900000, 100000, 2392000)
            "fast" -> if (conservative) ModeTuning(100000, 3000000, 936000, 2900000)
                else ModeTuning(100000, 3000000, 1248000, 2900000)
            else -> null
        }
    }

    private fun chooseFrequency(values: Array<String>, requested: Long, minimum: Boolean): String? {
        val sorted = values.mapNotNull { it.trim().toLongOrNull() }
            .filter { it > 0L }.distinct().sorted()
        if (sorted.isEmpty()) return null
        return if (minimum) sorted.firstOrNull { it >= requested }?.toString() ?: sorted.last().toString()
        else sorted.lastOrNull { it <= requested }?.toString() ?: sorted.first().toString()
    }

    private fun chooseCpuGovernor(values: Array<String>): String? {
        // Scene's original "interactive" CPU governor is not present on this kernel.
        return listOf("schedutil", "energy_aware", "conservative", "powersave", "performance")
            .firstOrNull { candidate -> values.any { it.trim() == candidate } }
    }

    private fun chooseGpuGovernor(values: Array<String>, mode: String, source: String): String? {
        // Power-save/conservative modes use the lower-power governor; higher
        // Scene modes use Xclipse interactive scaling when the driver exposes it.
        val preference = if (mode == "powersave" || source == ModeSwitcher.SOURCE_SCENE_CONSERVATIVE) {
            listOf("conservative", "interactive", "profiler", "static")
        } else {
            listOf("interactive", "conservative", "profiler", "static")
        }
        return preference.firstOrNull { candidate -> values.any { it.trim() == candidate } }
    }

    fun isSupported(): Boolean {
        if (!DeviceBuildIdentity.current().isSamsungA5560() || !KeepShellPublic.checkRoot()) return false
        val cpu = CpuFrequencyUtils()
        if (cpu.getClusterInfo().size != 2) return false
        for (cluster in 0..1) {
            if (cpu.getAvailableFrequencies(cluster).size < 2 ||
                cpu.getAvailableGovernors(cluster).isEmpty()) return false
        }
        return GpuUtils.isA55GPU() && GpuUtils.getAvailableFreqs().size >= 2 &&
            GpuUtils.getGovernors().isNotEmpty()
    }

    @Synchronized
    fun apply(mode: String, source: String): Boolean {
        val plan = tuning(mode, source) ?: run { lastApplyReport = "FAIL mode=$mode source=$source; unknown mode"; return false }
        if (!isSupported()) { lastApplyReport = "FAIL mode=$mode source=$source; device/Root preflight failed"; return false }
        lastApplyReport = "RUNNING mode=$mode source=$source"
        val cpu = CpuFrequencyUtils()
        val targetCpu = CpuStatus()
        val oldCpu = CpuStatus()

        for (cluster in 0..1) {
            val frequencies = cpu.getAvailableFrequencies(cluster)
            val minTarget = if (cluster == 0) plan.littleMin else plan.bigMin
            val maxTarget = if (cluster == 0) plan.littleMax else plan.bigMax
            val min = chooseFrequency(frequencies, minTarget, true) ?: run {
                lastApplyReport = "FAIL mode=$mode source=$source; CPU policy$cluster minimum target unavailable"
                return false
            }
            val max = chooseFrequency(frequencies, maxTarget, false) ?: run {
                lastApplyReport = "FAIL mode=$mode source=$source; CPU policy$cluster maximum target unavailable"
                return false
            }
            val governor = chooseCpuGovernor(cpu.getAvailableGovernors(cluster)) ?: run {
                lastApplyReport = "FAIL mode=$mode source=$source; CPU policy$cluster governor unavailable"
                return false
            }
            if (min.toLong() > max.toLong()) {
                lastApplyReport = "FAIL mode=$mode source=$source; CPU policy$cluster invalid frequency window"
                return false
            }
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
                old.governor.isNullOrBlank()) {
                lastApplyReport = "FAIL mode=$mode source=$source; CPU policy$cluster baseline read failed; no writes attempted"
                return false
            }
            oldCpu.cpuClusterStatuses.add(old)
        }

        val oldGpuMin = GpuUtils.getMinFreq().trim()
        val oldGpuMax = GpuUtils.getMaxFreq().trim()
        val oldGpuGovernor = GpuUtils.getGovernor().trim()
        if (oldGpuMin.isEmpty() || oldGpuMax.isEmpty() || oldGpuGovernor.isEmpty()) {
            lastApplyReport = "FAIL mode=$mode source=$source; GPU baseline read failed; no writes attempted"
            return false
        }

        fun rollbackCpu(): Boolean {
            val rollbackCommands = cpu.buildShell(oldCpu)
            if (rollbackCommands.isNotEmpty()) KeepShellPublic.doCmdSync(rollbackCommands.joinToString("\n"))
            return cpu.verifyA55CpuProfile(oldCpu)
        }
        val commands = cpu.buildShell(targetCpu)
        if (commands.isNotEmpty()) {
            val output = KeepShellPublic.doCmdSync(commands.joinToString("\n"))
            Log.d("Scene4-A55", "CPU command completed; live read-back is authoritative: " + output)
        }
        if (!cpu.verifyA55CpuProfile(targetCpu)) {
            val restored = rollbackCpu()
            lastApplyReport = "FAIL mode=$mode source=$source; CPU read-back failed; rollback=$restored"
            Log.e("Scene4-A55", lastApplyReport)
            return false
        }
        // Convert the original Mali ceiling into four progressively higher
        // Xclipse operating envelopes; fast reaches the live 1.3GHz top point.
        val gpuMaxTarget = when (mode) {
            "powersave" -> 806000L
            "balance" -> if (source == ModeSwitcher.SOURCE_SCENE_CONSERVATIVE) 900000L else 1000000L
            "performance" -> 1152000L
            "fast" -> 1300000L
            else -> 806000L
        }
        val gpuFreqs = GpuUtils.getAvailableFreqs()
        val gpuMin = chooseFrequency(gpuFreqs, 100000L, true)
        val gpuMax = chooseFrequency(gpuFreqs, gpuMaxTarget, false)
        val gpuGovernor = chooseGpuGovernor(GpuUtils.getGovernors(), mode, source)
        if (gpuMin == null || gpuMax == null || gpuGovernor == null ||
            (gpuMin != null && gpuMax != null && gpuMin.toLong() > gpuMax.toLong())) {
            val restored = rollbackCpu()
            lastApplyReport = "FAIL mode=$mode source=$source; GPU target preflight failed; CPU rollback=$restored"
            return false
        }
        if (!applyGpu(gpuMin, gpuMax, gpuGovernor)) {
            val cpuRestored = rollbackCpu()
            restoreGpu(oldGpuMin, oldGpuMax, oldGpuGovernor)
            val gpuRestored = GpuUtils.getMinFreq().trim() == oldGpuMin &&
                GpuUtils.getMaxFreq().trim() == oldGpuMax &&
                GpuUtils.getGovernor().trim() == oldGpuGovernor
            lastApplyReport = "FAIL mode=$mode source=$source; GPU read-back failed; CPU rollback=$cpuRestored GPU rollback=$gpuRestored"
            Log.e("Scene4-A55", lastApplyReport)
            return false
        }
        val readback = (0..1).joinToString(" | ") { cluster ->
            val minMHz = cpu.getCurrentMinFrequency(cluster).toLongOrNull()?.div(1000) ?: -1
            val maxMHz = cpu.getCurrentMaxFrequency(cluster).toLongOrNull()?.div(1000) ?: -1
            "CPU$cluster $minMHz-$maxMHz MHz " + cpu.getCurrentScalingGovernor(cluster)
        } + " | GPU " + GpuUtils.getMinFreq() + "-" + GpuUtils.getMaxFreq() + " kHz " + GpuUtils.getGovernor()
        lastApplyReport = "PASS mode=$mode source=$source; $readback"
        Log.i("Scene4-A55", lastApplyReport)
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
