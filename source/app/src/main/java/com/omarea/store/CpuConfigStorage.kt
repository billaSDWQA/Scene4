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

    // 应用CPU配置参数
    fun applyCpuConfig(context: Context, configFile: String? = null) {
        val name = if (configFile == null) defaultFile else configFile

        val cacheName = getCacheName(name)
        val isSamsungA55 = Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
                Build.MODEL.equals("SM-A5560", ignoreCase = true)

        if (isSamsungA55) {
            // Never replay legacy cached shell commands on A55. Rebuild through
            // the dedicated policy backend so old Qualcomm/HMP writes cannot run.
            if (exists(name)) {
                load(name)?.run {
                    val commands = CpuFrequencyUtils().buildShell(this).joinToString("\n")
                    if (commands.isNotBlank()) {
                        KeepShellPublic.doCmdSync(commands)
                    }
                    applyA55GpuConfig(this)
                }
            }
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
    private fun applyA55GpuConfig(status: CpuStatus) {
        if (!GpuUtils.isA55GPU()) return

        val targetMin = status.adrenoMinFreq.trim()
        val targetMax = status.adrenoMaxFreq.trim()
        val currentMin = GpuUtils.getMinFreq().trim()
        val currentMax = GpuUtils.getMaxFreq().trim()

        try {
            val oldMin = currentMin.toLong()
            val oldMax = currentMax.toLong()
            val newMin = if (targetMin.matches(Regex("[0-9]{1,12}"))) targetMin.toLong() else oldMin
            val newMax = if (targetMax.matches(Regex("[0-9]{1,12}"))) targetMax.toLong() else oldMax

            if (newMin < newMax) {
                when {
                    newMin >= oldMax -> {
                        if (targetMax.isNotEmpty() && GpuUtils.setA55MaxFreq(targetMax) &&
                            targetMin.isNotEmpty()) {
                            GpuUtils.setA55MinFreq(targetMin)
                        }
                    }
                    newMax <= oldMin -> {
                        if (targetMin.isNotEmpty() && GpuUtils.setA55MinFreq(targetMin) &&
                            targetMax.isNotEmpty()) {
                            GpuUtils.setA55MaxFreq(targetMax)
                        }
                    }
                    else -> {
                        if (targetMin.isNotEmpty()) GpuUtils.setA55MinFreq(targetMin)
                        if (targetMax.isNotEmpty()) GpuUtils.setA55MaxFreq(targetMax)
                    }
                }
            } else if (newMin == oldMin && targetMax.isNotEmpty() && newMax > oldMin) {
                GpuUtils.setA55MaxFreq(targetMax)
            } else if (newMax == oldMax && targetMin.isNotEmpty() && newMin < oldMax) {
                GpuUtils.setA55MinFreq(targetMin)
            }
        } catch (ignored: NumberFormatException) {
            // Missing live bounds: leave GPU frequency limits unchanged.
        }

        val governor = status.adrenoGovernor.trim()
        if (governor.isNotEmpty()) {
            GpuUtils.setA55Governor(governor)
        }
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
