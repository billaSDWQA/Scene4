package com.omarea.store

import android.content.Context
import android.os.Build
import com.omarea.common.shared.ObjectStorage
import com.omarea.common.shell.KeepShellPublic
import com.omarea.library.shell.CpuFrequencyUtils
import com.omarea.library.shell.GpuUtils
import com.omarea.model.CpuClusterStatus
import com.omarea.model.CpuStatus
import java.io.File

/**
 * 存储和读取CPU配置，在开机自启动时用于修改CPU频率和调度
 * Created by Hello on 2018/08/04.
 */
class CpuConfigStorage(private val context: Context) : ObjectStorage<CpuStatus>(context) {
    private val defaultFile = "cpuconfig.dat"
    fun default(): String {
        return defaultFile
    }

    fun load(configFile: String? = null): CpuStatus? {
        return super.load(if (configFile == null) defaultFile else configFile)
    }

    fun saveCpuConfig(status: CpuStatus?, configFile: String? = null): Boolean {
        val name = if (configFile == null) defaultFile else configFile
        removeCache(name)
        return super.save(status, name)
    }

    /**
     * A55-specific application result. Success requires live read-back of
     * every requested CPU and GPU value; an empty command list is not treated
     * as success unless the requested values are already present.
     */
    fun applyCpuConfigVerified(context: Context, configFile: String? = null): Boolean {
        val isSamsungA55 = Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
                Build.MODEL.equals("SM-A5560", ignoreCase = true)
        if (!isSamsungA55) return false
        val name = configFile ?: defaultFile
        if (!exists(name)) return false
        val status = load(name) ?: return false

        // Reject unsupported GPU requests before touching CPU policies.
        if (!validateA55GpuConfig(status)) return false

        val cpuUtils = CpuFrequencyUtils()
        val previousCpu = captureA55CpuSnapshot(cpuUtils, status) ?: return false
        val commands = cpuUtils.buildShell(status)
        var shellTransportOk = true
        if (commands.isNotEmpty()) {
            val output = KeepShellPublic.doCmdSync(commands.joinToString("\n"))
            shellTransportOk = output != "error"
        }
        val cpuVerified = shellTransportOk && cpuUtils.verifyA55CpuProfile(status)
        if (!cpuVerified) {
            restoreA55CpuSnapshot(cpuUtils, previousCpu)
            return false
        }

        if (!applyA55GpuConfig(status)) {
            restoreA55CpuSnapshot(cpuUtils, previousCpu)
            return false
        }
        return true
    }

    private fun captureA55CpuSnapshot(
            cpuUtils: CpuFrequencyUtils,
            status: CpuStatus
    ): ArrayList<CpuClusterStatus>? {
        val requested = status.cpuClusterStatuses ?: return null
        if (requested.isEmpty()) return ArrayList()
        val liveClusters = cpuUtils.getClusterInfo()
        if (liveClusters.isEmpty() || requested.size != liveClusters.size) return null

        val snapshot = ArrayList<CpuClusterStatus>()
        for (index in requested.indices) {
            val saved = CpuClusterStatus()
            saved.min_freq = cpuUtils.getCurrentMinFrequency(index)
            saved.max_freq = cpuUtils.getCurrentMaxFrequency(index)
            saved.governor = cpuUtils.getCurrentScalingGovernor(index)
            if (saved.min_freq.isNullOrBlank() || saved.max_freq.isNullOrBlank() ||
                    saved.governor.isNullOrBlank()) return null
            snapshot.add(saved)
        }
        return snapshot
    }

    /**
     * Best-effort whole-profile rollback if any CPU cluster or GPU step fails.
     * Every restoration still passes through the A55 allowlist and read-back
     * checked setters; failure is not hidden.
     */
    private fun restoreA55CpuSnapshot(
            cpuUtils: CpuFrequencyUtils,
            snapshot: ArrayList<CpuClusterStatus>
    ): Boolean {
        var restored = true
        for (index in snapshot.indices) {
            val old = snapshot[index]
            try {
                val currentMin = cpuUtils.getCurrentMinFrequency(index).toLong()
                val currentMax = cpuUtils.getCurrentMaxFrequency(index).toLong()
                val oldMin = old.min_freq.toLong()
                val oldMax = old.max_freq.toLong()

                if (oldMin > currentMax) {
                    if (currentMax != oldMax) cpuUtils.setMaxFrequency(old.max_freq, index)
                    if (currentMin != oldMin) cpuUtils.setMinFrequency(old.min_freq, index)
                } else if (oldMax < currentMin) {
                    if (currentMin != oldMin) cpuUtils.setMinFrequency(old.min_freq, index)
                    if (currentMax != oldMax) cpuUtils.setMaxFrequency(old.max_freq, index)
                } else {
                    if (currentMin != oldMin) cpuUtils.setMinFrequency(old.min_freq, index)
                    if (currentMax != oldMax) cpuUtils.setMaxFrequency(old.max_freq, index)
                }
            } catch (ignored: NumberFormatException) {
                restored = false
            }
            if (old.governor.isNotEmpty() &&
                    old.governor != cpuUtils.getCurrentScalingGovernor(index)) {
                cpuUtils.setGovernor(old.governor, index)
            }
            restored = restored &&
                    old.min_freq == cpuUtils.getCurrentMinFrequency(index) &&
                    old.max_freq == cpuUtils.getCurrentMaxFrequency(index) &&
                    old.governor == cpuUtils.getCurrentScalingGovernor(index)
        }
        if (!restored) {
            android.util.Log.e("Scene4-A55", "CPU profile rollback could not be fully verified")
        }
        return restored
    }

    private fun validateA55GpuConfig(status: CpuStatus): Boolean {
        val targetMin = status.adrenoMinFreq?.trim() ?: ""
        val targetMax = status.adrenoMaxFreq?.trim() ?: ""
        val targetGovernor = status.adrenoGovernor?.trim() ?: ""
        if (targetMin.isEmpty() && targetMax.isEmpty() && targetGovernor.isEmpty()) return true
        if (!GpuUtils.isA55GPU()) return false

        val currentMin = GpuUtils.getMinFreq().trim()
        val currentMax = GpuUtils.getMaxFreq().trim()
        val currentGovernor = GpuUtils.getGovernor().trim()
        try {
            val oldMin = currentMin.toLong()
            val oldMax = currentMax.toLong()
            val newMin = if (targetMin.isEmpty()) oldMin else targetMin.toLong()
            val newMax = if (targetMax.isEmpty()) oldMax else targetMax.toLong()
            if ((targetMin.isNotEmpty() && !targetMin.matches(Regex("[0-9]{1,12}"))) ||
                    (targetMax.isNotEmpty() && !targetMax.matches(Regex("[0-9]{1,12}"))) ||
                    newMin >= newMax) return false

            val frequencies = GpuUtils.getAvailableFreqs()
            if ((targetMin.isNotEmpty() && targetMin != currentMin && !frequencies.contains(targetMin)) ||
                    (targetMax.isNotEmpty() && targetMax != currentMax && !frequencies.contains(targetMax))) return false
            val governors = GpuUtils.getGovernors()
            if (targetGovernor.isNotEmpty() && targetGovernor != GpuUtils.getGovernor() &&
                    !governors.contains(targetGovernor)) return false
            return true
        } catch (ignored: NumberFormatException) {
            return false
        }
    }

    // 应用CPU配置参数
    fun applyCpuConfig(context: Context, configFile: String? = null) {
        val name = if (configFile == null) defaultFile else configFile

        val cacheName = getCacheName(name)
        val isSamsungA55 = Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
                Build.MODEL.equals("SM-A5560", ignoreCase = true)

        if (isSamsungA55) {
            // Never replay legacy cached shell commands on A55. Use the
            // verified path so callers can distinguish a real read-back from
            // a skipped or denied write.
            applyCpuConfigVerified(context, name)
        } else if (File(cacheName).exists()) {
            KeepShellPublic.doCmdSync(cacheName)
        } else if (exists(name)) {
            load(name)?.run {
                val commands = CpuFrequencyUtils().buildShell(this).joinToString("\n")
                saveCache(commands, name)
                KeepShellPublic.doCmdSync(commands)
            }
        }
    }

    /**
     * Apply the A55 Xclipse limits through its allow-listed, read-back verified
     * setters. The stored legacy Adreno fields are reused as profile storage,
     * but no Adreno node or shell command is ever emitted on this device.
     */
    private fun applyA55GpuConfig(status: CpuStatus): Boolean {
        val targetMin = status.adrenoMinFreq?.trim() ?: ""
        val targetMax = status.adrenoMaxFreq?.trim() ?: ""
        val governor = status.adrenoGovernor?.trim() ?: ""
        if (targetMin.isEmpty() && targetMax.isEmpty() && governor.isEmpty()) return true
        if (!GpuUtils.isA55GPU()) return false

        val currentMin = GpuUtils.getMinFreq().trim()
        val currentMax = GpuUtils.getMaxFreq().trim()
        val currentGovernor = GpuUtils.getGovernor().trim()
        try {
            val oldMin = currentMin.toLong()
            val oldMax = currentMax.toLong()
            val minValid = targetMin.isEmpty() || targetMin.matches(Regex("[0-9]{1,12}"))
            val maxValid = targetMax.isEmpty() || targetMax.matches(Regex("[0-9]{1,12}"))
            if (!minValid || !maxValid) return false

            val newMin = if (targetMin.isNotEmpty()) targetMin.toLong() else oldMin
            val newMax = if (targetMax.isNotEmpty()) targetMax.toLong() else oldMax
            if (newMin >= newMax) return false

            if (targetMin.isNotEmpty() && targetMax.isNotEmpty()) {
                when {
                    newMin >= oldMax -> {
                        if (newMax != oldMax && !GpuUtils.setA55MaxFreq(targetMax)) return false
                        if (newMin != oldMin && !GpuUtils.setA55MinFreq(targetMin)) {
                            if (newMax != oldMax) GpuUtils.setA55MaxFreq(currentMax)
                            return false
                        }
                    }
                    newMax <= oldMin -> {
                        if (newMin != oldMin && !GpuUtils.setA55MinFreq(targetMin)) return false
                        if (newMax != oldMax && !GpuUtils.setA55MaxFreq(targetMax)) {
                            if (newMin != oldMin) GpuUtils.setA55MinFreq(currentMin)
                            return false
                        }
                    }
                    else -> {
                        if (newMin != oldMin && !GpuUtils.setA55MinFreq(targetMin)) return false
                        if (newMax != oldMax && !GpuUtils.setA55MaxFreq(targetMax)) {
                            if (newMin != oldMin) GpuUtils.setA55MinFreq(currentMin)
                            return false
                        }
                    }
                }
            } else if (targetMin.isNotEmpty() && newMin != oldMin) {
                if (!GpuUtils.setA55MinFreq(targetMin)) return false
            } else if (targetMax.isNotEmpty() && newMax != oldMax) {
                if (!GpuUtils.setA55MaxFreq(targetMax)) return false
            }
        } catch (ignored: NumberFormatException) {
            return false
        }

        if (governor.isNotEmpty() && governor != GpuUtils.getGovernor().trim()) {
            if (!GpuUtils.setA55Governor(governor)) {
                restoreA55GpuSnapshot(currentMin, currentMax, currentGovernor)
                return false
            }
        }
        val verified = (targetMin.isEmpty() || targetMin == GpuUtils.getMinFreq().trim()) &&
                (targetMax.isEmpty() || targetMax == GpuUtils.getMaxFreq().trim()) &&
                (governor.isEmpty() || governor == GpuUtils.getGovernor().trim())
        if (!verified) {
            restoreA55GpuSnapshot(currentMin, currentMax, currentGovernor)
            return false
        }
        return true
    }

    private fun restoreA55GpuSnapshot(oldMin: String, oldMax: String, oldGovernor: String): Boolean {
        var restored = true
        try {
            val currentMin = GpuUtils.getMinFreq().trim().toLong()
            val currentMax = GpuUtils.getMaxFreq().trim().toLong()
            val targetMin = oldMin.toLong()
            val targetMax = oldMax.toLong()
            if (targetMin > currentMax) {
                if (GpuUtils.getMaxFreq().trim() != oldMax) restored = GpuUtils.setA55MaxFreq(oldMax) && restored
                if (GpuUtils.getMinFreq().trim() != oldMin) restored = GpuUtils.setA55MinFreq(oldMin) && restored
            } else if (targetMax < currentMin) {
                if (GpuUtils.getMinFreq().trim() != oldMin) restored = GpuUtils.setA55MinFreq(oldMin) && restored
                if (GpuUtils.getMaxFreq().trim() != oldMax) restored = GpuUtils.setA55MaxFreq(oldMax) && restored
            } else {
                if (GpuUtils.getMinFreq().trim() != oldMin) restored = GpuUtils.setA55MinFreq(oldMin) && restored
                if (GpuUtils.getMaxFreq().trim() != oldMax) restored = GpuUtils.setA55MaxFreq(oldMax) && restored
            }
        } catch (ignored: NumberFormatException) {
            restored = false
        }
        if (oldGovernor.isNotEmpty() && GpuUtils.getGovernor().trim() != oldGovernor) {
            restored = GpuUtils.setA55Governor(oldGovernor) && restored
        }
        restored = restored &&
                oldMin == GpuUtils.getMinFreq().trim() &&
                oldMax == GpuUtils.getMaxFreq().trim() &&
                (oldGovernor.isEmpty() || oldGovernor == GpuUtils.getGovernor().trim())
        if (!restored) {
            android.util.Log.e("Scene4-A55", "GPU profile rollback could not be fully verified")
        }
        return restored
    }

    private fun removeCache(name: String) {
        remove("$name.sh")
    }

    private fun getCacheName(name: String): String {
        return getSaveDir("$name.sh")
    }

    private fun saveCache(shellContent: String, name: String) {
        val cacheConfig = getCacheName(name)
        val file = File(cacheConfig)
        file.writeText(shellContent, Charsets.UTF_8)
        file.setWritable(true)
        file.setExecutable(true, false)
        file.setReadable(true)
    }
}
