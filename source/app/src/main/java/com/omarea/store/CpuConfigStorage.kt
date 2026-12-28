package com.omarea.store

import android.content.Context
import android.os.Build
import com.omarea.common.shared.ObjectStorage
import com.omarea.common.shell.KeepShellPublic
import com.omarea.library.shell.CpuFrequencyUtils
import com.omarea.library.shell.GpuUtils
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

        val cpuUtils = CpuFrequencyUtils()
        val commands = cpuUtils.buildShell(status)
        if (commands.isNotEmpty()) {
            val output = KeepShellPublic.doCmdSync(commands.joinToString("\n"))
            if (output == "error") return false
        }
        val cpuVerified = cpuUtils.verifyA55CpuProfile(status)
        val gpuVerified = applyA55GpuConfig(status)
        return cpuVerified && gpuVerified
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

        if (governor.isNotEmpty() && governor != GpuUtils.getGovernor()) {
            if (!GpuUtils.setA55Governor(governor)) return false
        }
        return (targetMin.isEmpty() || targetMin == GpuUtils.getMinFreq().trim()) &&
                (targetMax.isEmpty() || targetMax == GpuUtils.getMaxFreq().trim()) &&
                (governor.isEmpty() || governor == GpuUtils.getGovernor().trim())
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
