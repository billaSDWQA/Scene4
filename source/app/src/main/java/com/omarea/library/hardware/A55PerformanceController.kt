package com.omarea.library.hardware

import android.content.Context
import android.util.Log
import com.omarea.common.shell.KeepShellPublic
import com.omarea.library.shell.CpuFrequencyUtils
import com.omarea.library.shell.GpuUtils
import java.util.Locale

/**
 * SM-A5560 adaptive controller.
 *
 * Only the verified cpufreq policy and Xclipse gpu_clock interfaces are used.
 * Samsung thermal policy remains enabled. Memory is monitored, never overclocked
 * or reconfigured by this controller.
 */
class A55PerformanceController(context: Context) {
    enum class Mode { POWER_SAVE, BALANCED, PERFORMANCE, AGGRESSIVE }

    data class TickResult(
        val ok: Boolean,
        val mode: Mode,
        val hottestC: Double?,
        val cpuLoad: Double?,
        val gpuFrequency: String,
        val memorySummary: String,
        val message: String,
        val gpuLoad: Int? = null
    )

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val cpu = CpuFrequencyUtils()
    private val backend = A55HardwareBackend()
    private var thermalStage = 0
    private var lastMode: Mode? = null

    private data class ModeProfile(
        val littleMinPercent: Int,
        val littleMaxPercent: Int,
        val bigMinPercent: Int,
        val bigMaxPercent: Int,
        val cpuGovernors: List<String>,
        val gpuMaxPercent: Int,
        val gpuGovernors: List<String>,
        val floorLevel: Int
    )

    // Preserve Scene's four original mode IDs and relative Exynos profile
    // ceilings, but resolve every percentage against the live A55 tables.
    private fun profileFor(mode: Mode): ModeProfile = when (mode) {
        Mode.POWER_SAVE -> ModeProfile(0, 93, 0, 38,
            listOf("schedutil", "energy_aware", "conservative", "powersave"),
            75, listOf("conservative", "interactive", "static"), 0)
        Mode.BALANCED -> ModeProfile(0, 83, 0, 69,
            listOf("schedutil", "energy_aware", "conservative"),
            85, listOf("interactive", "conservative", "static"), 1)
        Mode.PERFORMANCE -> ModeProfile(0, 93, 0, 87,
            listOf("schedutil", "energy_aware", "performance"),
            95, listOf("interactive", "static", "conservative"), 2)
        Mode.AGGRESSIVE -> ModeProfile(0, 100, 43, 100,
            listOf("schedutil", "performance", "energy_aware"),
            100, listOf("interactive", "static", "conservative"), 3)
    }

    private fun frequencyAtPercent(table: List<Long>, percent: Int, roundUp: Boolean): Long {
        val target = table.last() * percent / 100L
        return if (roundUp) table.firstOrNull { it >= target } ?: table.last()
        else table.lastOrNull { it <= target } ?: table.first()
    }

    private fun dynamicFloor(table: List<Long>, baseMin: Long, load: Double, level: Int): Long {
        val percent = when (level) {
            1 -> when {
                load >= 75.0 -> 40
                load >= 50.0 -> 25
                else -> 0
            }
            2 -> when {
                load >= 75.0 -> 60
                load >= 50.0 -> 40
                load >= 25.0 -> 20
                else -> 0
            }
            3 -> when {
                load >= 75.0 -> 75
                load >= 50.0 -> 50
                load >= 25.0 -> 33
                else -> 0
            }
            else -> 0
        }
        return maxOf(baseMin, frequencyAtPercent(table, percent, true))
    }

    @Deprecated("A55 mode writes are exclusively owned by Scene ModeSwitcher")
    fun applyMode(mode: Mode): TickResult = TickResult(
        false, mode, null, null, "?", "",
        "Legacy adaptive writer disabled; use Scene ModeSwitcher"
    )

    fun restoreBaseline(): Boolean {
        val raw = prefs.getString(KEY_BASELINE, null) ?: return true
        val savedBoot = prefs.getString(KEY_BASELINE_BOOT, null)
        val currentBoot = currentBootId()
        if (savedBoot.isNullOrBlank() || currentBoot.isNullOrBlank() || savedBoot != currentBoot) {
            // Sysfs settings reset on reboot; never replay a stale pre-reboot snapshot.
            prefs.edit().remove(KEY_BASELINE).remove(KEY_BASELINE_BOOT).apply()
            lastMode = null
            thermalStage = 0
            return true
        }
        var ok = true
        val lines = raw.split('\n')
        val cpuLines = lines.filter { it.startsWith("CPU|") }
        val gpuLine = lines.firstOrNull { it.startsWith("GPU|") }
        if (cpuLines.size != cpu.clusterInfo.size || gpuLine == null ||
            cpuLines.any { it.split('|').size != 5 } || gpuLine.split('|').size != 4) {
            // An incomplete snapshot must never be treated as a successful restore.
            return false
        }
        lines.forEach { line ->
            val p = line.split('|')
            if (p.size != 5 || p[0] != "CPU") return@forEach
            val index = p[1].toIntOrNull() ?: return@forEach
            cpu.setGovernor(p[4], index)
            val oldMin = p[2].toLongOrNull()
            val oldMax = p[3].toLongOrNull()
            if (oldMin == null || oldMax == null) {
                ok = false
                return@forEach
            }
            val nowMin = cpu.getCurrentMinFrequency(index).toLongOrNull()
            val nowMax = cpu.getCurrentMaxFrequency(index).toLongOrNull()
            if (nowMin == null || nowMax == null) {
                ok = false
                return@forEach
            }
            // Restore the original window without ever creating min > max.
            if (oldMax < nowMin) {
                cpu.setMinFrequency(oldMin.toString(), index)
                cpu.setMaxFrequency(oldMax.toString(), index)
            } else if (oldMin > nowMax) {
                cpu.setMaxFrequency(oldMax.toString(), index)
                cpu.setMinFrequency(oldMin.toString(), index)
            } else {
                if (oldMin < nowMin) cpu.setMinFrequency(oldMin.toString(), index)
                cpu.setMaxFrequency(oldMax.toString(), index)
                cpu.setMinFrequency(oldMin.toString(), index)
            }
            if (cpu.getCurrentMinFrequency(index).trim() != oldMin.toString() ||
                cpu.getCurrentMaxFrequency(index).trim() != oldMax.toString() ||
                cpu.getCurrentScalingGovernor(index).trim() != p[4]) ok = false
        }
        val gpu = lines.firstOrNull { it.startsWith("GPU|") }?.split('|')
        if (gpu != null && gpu.size == 4) {
            if (gpu[3].isNotBlank() && !GpuUtils.setA55Governor(gpu[3]) &&
                GpuUtils.getGovernor().trim() != gpu[3]) ok = false
            val oldMin = gpu[1].toLongOrNull()
            val oldMax = gpu[2].toLongOrNull()
            if (oldMin == null || oldMax == null) ok = false else {
                val currentMin = GpuUtils.getMinFreq().trim().toLongOrNull()
                val currentMax = GpuUtils.getMaxFreq().trim().toLongOrNull()
                if (currentMin == null || currentMax == null) {
                    ok = false
                } else if (oldMax < currentMin) {
                    if (!GpuUtils.setA55MinFreq(oldMin.toString()) && GpuUtils.getMinFreq().trim() != oldMin.toString()) ok = false
                    if (!GpuUtils.setA55MaxFreq(oldMax.toString()) && GpuUtils.getMaxFreq().trim() != oldMax.toString()) ok = false
                } else if (oldMin > currentMax) {
                    if (!GpuUtils.setA55MaxFreq(oldMax.toString()) && GpuUtils.getMaxFreq().trim() != oldMax.toString()) ok = false
                    if (!GpuUtils.setA55MinFreq(oldMin.toString()) && GpuUtils.getMinFreq().trim() != oldMin.toString()) ok = false
                } else {
                    if (oldMin < currentMin && !GpuUtils.setA55MinFreq(oldMin.toString()) && GpuUtils.getMinFreq().trim() != oldMin.toString()) ok = false
                    if (!GpuUtils.setA55MaxFreq(oldMax.toString()) && GpuUtils.getMaxFreq().trim() != oldMax.toString()) ok = false
                    if (!GpuUtils.setA55MinFreq(oldMin.toString()) && GpuUtils.getMinFreq().trim() != oldMin.toString()) ok = false
                }
                if (GpuUtils.getMinFreq().trim().toLongOrNull() != oldMin ||
                    GpuUtils.getMaxFreq().trim().toLongOrNull() != oldMax ||
                    GpuUtils.getGovernor().trim() != gpu[3]) ok = false
            }
        }
        if (ok) {
            prefs.edit().remove(KEY_BASELINE).remove(KEY_BASELINE_BOOT).apply()
            lastMode = null
            thermalStage = 0
        }
        return ok
    }

    private fun captureBaselineIfNeeded(): Boolean {
        val currentBoot = currentBootId()
        if (prefs.contains(KEY_BASELINE)) {
            if (!currentBoot.isNullOrBlank() && prefs.getString(KEY_BASELINE_BOOT, null) == currentBoot) return true
            prefs.edit().remove(KEY_BASELINE).remove(KEY_BASELINE_BOOT).apply()
        }
        if (currentBoot.isNullOrBlank()) return false
        val clusters = cpu.clusterInfo
        if (clusters.isEmpty()) return false
        val rows = ArrayList<String>()
        for (i in clusters.indices) {
            val min = cpu.getCurrentMinFrequency(i).trim()
            val max = cpu.getCurrentMaxFrequency(i).trim()
            val gov = cpu.getCurrentScalingGovernor(i).trim()
            if (min.toLongOrNull() == null || max.toLongOrNull() == null ||
                gov.isBlank() || gov.contains('|') || gov.contains('\n')) return false
            rows.add("CPU|$i|$min|$max|$gov")
        }
        val gpuMin = GpuUtils.getMinFreq().trim()
        val gpuMax = GpuUtils.getMaxFreq().trim()
        val gpuGov = GpuUtils.getGovernor().trim()
        if (gpuMin.toLongOrNull() == null || gpuMax.toLongOrNull() == null ||
            gpuGov.isBlank() || gpuGov.contains('|') || gpuGov.contains('\n')) return false
        rows.add("GPU|$gpuMin|$gpuMax|$gpuGov")
        // Save the boot ID together with the original snapshot. Without it,
        // the next sampling tick could mistake our own tuned values for baseline.
        prefs.edit()
            .putString(KEY_BASELINE, rows.joinToString("\n"))
            .putString(KEY_BASELINE_BOOT, currentBoot)
            .commit()
        return prefs.getString(KEY_BASELINE_BOOT, null) == currentBoot &&
            !prefs.getString(KEY_BASELINE, null).isNullOrBlank()
    }

    private fun thermalEnvelope(snapshot: A55HardwareSnapshot): A55ThermalEnvelope {
        val nodes = snapshot.nodes.associateBy { it.path }
        val passiveTrips = snapshot.nodes.asSequence()
            .filter { it.path.startsWith("/sys/class/thermal/thermal_zone") &&
                it.path.contains("/trip_point_") && it.path.endsWith("_type") &&
                it.value.trim().equals("passive", ignoreCase = true) }
            .mapNotNull { tripType ->
                val zone = tripType.path.substringBeforeLast('/')
                val sensorType = nodes["$zone/type"]?.value?.trim()?.toLowerCase(Locale.US)
                if (sensorType.isNullOrBlank() || sensorType == "battery" || sensorType == "ac") {
                    null
                } else {
                    nodes[tripType.path.removeSuffix("_type") + "_temp"]?.value
                        ?.trim()?.toDoubleOrNull()?.let { if (it > 1000.0) it / 1000.0 else it }
                }
            }
            .toList()
        return A55ThermalPolicy.envelopeFromPassiveTrips(passiveTrips)
    }

    private fun updateThermalStage(temp: Double?, envelope: A55ThermalEnvelope): Int {
        thermalStage = A55ThermalPolicy.nextStage(thermalStage, temp, envelope)
        return thermalStage
    }

    private fun <T : Comparable<T>> thermalCap(table: List<T>, maximum: T, stage: Int): T {
        val ceilingIndex = table.indexOf(maximum).takeIf { it >= 0 } ?: table.lastIndex
        val index = when (stage) {
            1 -> ceilingIndex * 3 / 4
            2 -> ceilingIndex / 2
            3 -> ceilingIndex / 3
            else -> ceilingIndex
        }
        return table[index.coerceIn(0, table.lastIndex)]
    }

    private fun hottestTemperature(snapshot: A55HardwareSnapshot): Double? {
        // Exclude ambient AC and battery zones; use the hottest silicon sensor.
        val nodes = snapshot.nodes.associateBy { it.path }
        val values = snapshot.nodes.asSequence()
            .filter { it.path.startsWith("/sys/class/thermal/thermal_zone") && it.path.endsWith("/temp") }
            .filter { reading ->
                val zone = reading.path.substringBeforeLast('/')
                val type = nodes["$zone/type"]?.value?.trim()?.toLowerCase(Locale.US)
                !type.isNullOrBlank() && type != "battery" && type != "ac"
            }
            .mapNotNull { it.value.trim().toDoubleOrNull() }
            .map { if (it > 1000.0) it / 1000.0 else it }
            .filter { it in 0.0..150.0 }
            .toList()
        return values.maxOrNull()
    }

    private fun averageCpuLoad(snapshot: A55HardwareSnapshot): Double? =
        snapshot.cpuLoads.map { it.loadPercent }.takeIf { it.isNotEmpty() }?.average()

    private fun clusterLoad(snapshot: A55HardwareSnapshot, cores: Array<String>): Double {
        val ids = cores.map { "cpu${it}" }.toSet()
        val loads = snapshot.cpuLoads.filter { it.core in ids }.map { it.loadPercent }
        return loads.takeIf { it.isNotEmpty() }?.average() ?: averageCpuLoad(snapshot) ?: 0.0
    }

    private fun memorySummary(snapshot: A55HardwareSnapshot): String {
        val mem = snapshot.nodes.firstOrNull { it.path == "/proc/meminfo" }?.value.orEmpty()
        val available = Regex("MemAvailable:\\s+(\\d+)").find(mem)?.groupValues?.getOrNull(1)
        val psi = snapshot.nodes.firstOrNull { it.path == "/proc/pressure/memory" }?.value.orEmpty()
            .lineSequence().filter { it.startsWith("some ") || it.startsWith("full ") }
            .joinToString(" | ")
        val zram = try { KeepShellPublic.doCmdSync("cat /sys/block/zram0/mm_stat 2>/dev/null").trim() } catch (_: Exception) { "" }
        return "MemAvailable=${available ?: "?"} kB; PSI=${psi.ifBlank { "unavailable" }}; ZRAM mm_stat=${zram.ifBlank { "unavailable" }}"
    }

    private fun currentBootId(): String? = try {
        KeepShellPublic.doCmdSync("cat /proc/sys/kernel/random/boot_id 2>/dev/null").trim()
            .takeIf { it.matches(Regex("[0-9a-fA-F-]{20,50}")) }
    } catch (_: Exception) { null }

    private fun result(ok: Boolean, mode: Mode, temp: Double?, load: Double?, gpu: String, memory: String, message: String, gpuLoad: Int? = null) =
        TickResult(ok, mode, temp, load, gpu, memory, message, gpuLoad)

    companion object {
        private const val PREFS = "a55_adaptive_controller"
        private const val KEY_BASELINE = "baseline_v1"
        private const val KEY_BASELINE_BOOT = "baseline_boot_id"
    }
}
