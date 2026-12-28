package com.omarea.library.hardware

import android.os.Build
import com.omarea.common.shell.KeepShellPublic
import com.omarea.permissions.CheckRootStatus

/**
 * Runtime identity collected from Android's read-only Build fields.
 * A model match is not, by itself, proof of the installed SoC/GPU.
 */
data class DeviceBuildIdentity(
    val manufacturer: String,
    val model: String,
    val product: String,
    val device: String,
    val board: String,
    val hardware: String,
    val fingerprint: String
) {
    companion object {
        fun current(): DeviceBuildIdentity {
            return DeviceBuildIdentity(
                manufacturer = Build.MANUFACTURER ?: "",
                model = Build.MODEL ?: "",
                product = Build.PRODUCT ?: "",
                device = Build.DEVICE ?: "",
                board = Build.BOARD ?: "",
                hardware = Build.HARDWARE ?: "",
                fingerprint = Build.FINGERPRINT ?: ""
            )
        }
    }

    fun isSamsungA5560(): Boolean {
        return manufacturer.equals("samsung", ignoreCase = true) &&
                model.equals("SM-A5560", ignoreCase = true)
    }
}

/**
 * Generic read-only contract for hardware discovery backends.
 * Device-specific implementations can be added without changing callers.
 */
interface ReadOnlyHardwareBackend<T> {
    fun discover(): T
}

enum class HardwareProbeStatus {
    TARGET_MODEL_MATCH,
    OTHER_DEVICE,
    ROOT_NOT_AVAILABLE,
    READ_FAILED,
    SUCCESS
}

/**
 * A single read-only sysfs/procfs probe result.
 * writable indicates the access check result only; no write is attempted.
 */
data class HardwareNodeReading(
    val path: String,
    val exists: Boolean,
    val readable: Boolean,
    val writable: Boolean,
    val value: String
)

data class CpuLoadReading(
    val core: String,
    val loadPercent: Double
)

data class A55HardwareSnapshot(
    val status: HardwareProbeStatus,
    val identity: DeviceBuildIdentity,
    val nodes: List<HardwareNodeReading> = emptyList(),
    val cpuLoads: List<CpuLoadReading> = emptyList()
) {
    fun nodesUnder(prefix: String): List<HardwareNodeReading> {
        return nodes.filter { it.path.startsWith(prefix) }
    }
}

/**
 * A55-specific hardware discovery only.
 *
 * This backend deliberately has no write API. It discovers current CPU
 * cpufreq policy nodes, historical GPU candidate nodes, thermal zones and
 * memory pressure interfaces. Every value and permission is read at runtime.
 */
class A55HardwareBackend : ReadOnlyHardwareBackend<A55HardwareSnapshot> {
    override fun discover(): A55HardwareSnapshot {
        val identity = DeviceBuildIdentity.current()
        if (!identity.isSamsungA5560()) {
            return A55HardwareSnapshot(
                status = HardwareProbeStatus.OTHER_DEVICE,
                identity = identity
            )
        }

        if (!CheckRootStatus.lastCheckResult) {
            return A55HardwareSnapshot(
                status = HardwareProbeStatus.ROOT_NOT_AVAILABLE,
                identity = identity
            )
        }

        val output = try {
            KeepShellPublic.doCmdSync(READ_ONLY_DISCOVERY_SCRIPT)
        } catch (ex: Exception) {
            return A55HardwareSnapshot(
                status = HardwareProbeStatus.READ_FAILED,
                identity = identity
            )
        }

        if (!output.contains("__A55_PROBE_BEGIN__") ||
            !output.contains("__A55_PROBE_END__")) {
            return A55HardwareSnapshot(
                status = HardwareProbeStatus.READ_FAILED,
                identity = identity
            )
        }

        return A55HardwareSnapshot(
            status = HardwareProbeStatus.SUCCESS,
            identity = identity,
            nodes = parseNodeReadings(output),
            cpuLoads = parseCpuLoads(output)
        )
    }

    private fun parseCpuLoads(output: String): List<CpuLoadReading> {
        fun parseBlock(begin: String, end: String): Map<String, List<Long>> {
            val lines = ArrayList<String>()
            var inBlock = false
            output.replace("\r", "").lineSequence().forEach { line ->
                when {
                    line == begin -> inBlock = true
                    line == end -> inBlock = false
                    inBlock && line.startsWith("cpu") -> lines.add(line)
                }
            }
            val result = LinkedHashMap<String, List<Long>>()
            lines.forEach { line ->
                val fields = line.trim().split(Regex("\\s+"))
                if (fields.size >= 5) {
                    val values = fields.drop(1).mapNotNull { it.toLongOrNull() }
                    if (values.size >= 4) result[fields[0]] = values
                }
            }
            return result
        }

        val first = parseBlock("__CPU_STAT_FIRST_BEGIN__", "__CPU_STAT_FIRST_END__")
        val second = parseBlock("__CPU_STAT_SECOND_BEGIN__", "__CPU_STAT_SECOND_END__")
        val result = ArrayList<CpuLoadReading>()

        second.forEach { (core, after) ->
            val before = first[core] ?: return@forEach
            val count = minOf(before.size, after.size, 8)
            if (count < 4) return@forEach

            val totalBefore = before.take(count).sum()
            val totalAfter = after.take(count).sum()
            val idleBefore = before[3] + (before.getOrNull(4) ?: 0L)
            val idleAfter = after[3] + (after.getOrNull(4) ?: 0L)
            val totalDelta = totalAfter - totalBefore
            val idleDelta = idleAfter - idleBefore

            if (totalDelta > 0L && idleDelta >= 0L) {
                val busyDelta = (totalDelta - idleDelta).coerceIn(0L, totalDelta)
                val percent = busyDelta.toDouble() * 100.0 / totalDelta.toDouble()
                result.add(CpuLoadReading(core, percent.coerceIn(0.0, 100.0)))
            }
        }
        return result.sortedWith(compareBy<CpuLoadReading> { if (it.core == "cpu") -1 else it.core.removePrefix("cpu").toIntOrNull() ?: Int.MAX_VALUE })
    }

    private fun parseNodeReadings(output: String): List<HardwareNodeReading> {
        val result = ArrayList<HardwareNodeReading>()
        var path = ""
        var exists = false
        var readable = false
        var writable = false
        var inValue = false
        val value = StringBuilder()

        fun flush() {
            if (path.isNotEmpty()) {
                result.add(
                    HardwareNodeReading(
                        path = path,
                        exists = exists,
                        readable = readable,
                        writable = writable,
                        value = value.toString().trim()
                    )
                )
            }
            path = ""
            exists = false
            readable = false
            writable = false
            inValue = false
            value.setLength(0)
        }

        output.replace("\r", "").lineSequence().forEach { line ->
            when {
                line.startsWith("__NODE_BEGIN__") -> {
                    flush()
                    path = line.removePrefix("__NODE_BEGIN__")
                }
                line == "__NODE_EXISTS__1" -> exists = true
                line == "__NODE_READABLE__1" -> readable = true
                line == "__NODE_WRITABLE__1" -> writable = true
                line == "__NODE_VALUE_BEGIN__" -> inValue = true
                line == "__NODE_VALUE_END__" -> inValue = false
                line == "__NODE_END__" -> flush()
                inValue -> {
                    if (value.isNotEmpty()) value.append('\n')
                    value.append(line)
                }
            }
        }
        flush()
        return result
    }

    companion object {
        private val READ_ONLY_DISCOVERY_SCRIPT = """
            printf '__A55_PROBE_BEGIN__\n'

            probe_node() {
                p="${'$'}1"
                printf '__NODE_BEGIN__%s\n' "${'$'}p"
                if [ -e "${'$'}p" ]; then
                    printf '__NODE_EXISTS__1\n'
                    [ -r "${'$'}p" ] && printf '__NODE_READABLE__1\n'
                    [ -w "${'$'}p" ] && printf '__NODE_WRITABLE__1\n'
                    printf '__NODE_VALUE_BEGIN__\n'
                    cat "${'$'}p" 2>/dev/null
                    printf '\n__NODE_VALUE_END__\n'
                fi
                printf '__NODE_END__\n'
            }

            # CPU policy topology is discovered dynamically; no policy index is assumed.
            for policy in /sys/devices/system/cpu/cpufreq/policy*; do
                [ -d "${'$'}policy" ] || continue
                for key in related_cpus affected_cpus scaling_available_governors scaling_governor scaling_available_frequencies scaling_min_freq scaling_max_freq scaling_cur_freq cpuinfo_min_freq cpuinfo_max_freq; do
                    probe_node "${'$'}policy/${'$'}key"
                done
            done

            # GPU entries are candidates observed in an earlier session; existence and
            # permissions are rechecked every time. No frequency or governor is changed.
            for p in /sys/kernel/gpu/gpu_available_governor /sys/kernel/gpu/gpu_governor /sys/kernel/gpu/gpu_freq_table /sys/kernel/gpu/gpu_clock /sys/kernel/gpu/gpu_min_clock /sys/kernel/gpu/gpu_max_clock /sys/kernel/gpu/gpu_busy /sys/kernel/gpu/gpu_utilization; do
                probe_node "${'
            for zone in /sys/class/thermal/thermal_zone*; do
                [ -d "${'$'}zone" ] || continue
                probe_node "${'$'}zone/type"
                probe_node "${'$'}zone/temp"
            done

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/meminfo
            probe_node /proc/pressure/memory

            # Two read-only /proc/stat samples provide a 250 ms CPU load estimate.
            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}p"
            done

            # Search available GPU/devfreq classes without assuming the driver name.
            for devfreq in /sys/class/devfreq/*gpu* /sys/class/devfreq/*mali* /sys/class/devfreq/*g3d*; do
                [ -d "${'
            for zone in /sys/class/thermal/thermal_zone*; do
                [ -d "${'$'}zone" ] || continue
                probe_node "${'$'}zone/type"
                probe_node "${'$'}zone/temp"
            done

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/meminfo
            probe_node /proc/pressure/memory

            # Two read-only /proc/stat samples provide a 250 ms CPU load estimate.
            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}devfreq" ] || continue
                for key in cur_freq available_frequencies governor available_governors min_freq max_freq gpu_load load utilization utilisation busy; do
                    probe_node "${'
            for zone in /sys/class/thermal/thermal_zone*; do
                [ -d "${'$'}zone" ] || continue
                probe_node "${'$'}zone/type"
                probe_node "${'$'}zone/temp"
            done

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/meminfo
            probe_node /proc/pressure/memory

            # Two read-only /proc/stat samples provide a 250 ms CPU load estimate.
            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}devfreq/${'
            for zone in /sys/class/thermal/thermal_zone*; do
                [ -d "${'$'}zone" ] || continue
                probe_node "${'$'}zone/type"
                probe_node "${'$'}zone/temp"
            done

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/meminfo
            probe_node /proc/pressure/memory

            # Two read-only /proc/stat samples provide a 250 ms CPU load estimate.
            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}key"
                done
            done

            # Thermal zones are enumerated dynamically and remain labelled by their own type.
            for zone in /sys/class/thermal/thermal_zone*; do
                [ -d "${'$'}zone" ] || continue
                probe_node "${'$'}zone/type"
                probe_node "${'$'}zone/temp"
            done

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/meminfo
            probe_node /proc/pressure/memory

            # Two read-only /proc/stat samples provide a 250 ms CPU load estimate.
            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
