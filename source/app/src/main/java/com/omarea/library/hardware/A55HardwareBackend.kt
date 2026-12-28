package com.omarea.library.hardware

import android.os.Build
import com.omarea.common.shell.KeepShellPublic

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
        fun current() = DeviceBuildIdentity(
            manufacturer = Build.MANUFACTURER ?: "",
            model = Build.MODEL ?: "",
            product = Build.PRODUCT ?: "",
            device = Build.DEVICE ?: "",
            board = Build.BOARD ?: "",
            hardware = Build.HARDWARE ?: "",
            fingerprint = Build.FINGERPRINT ?: ""
        )
    }

    fun isSamsungA5560() =
        manufacturer.equals("samsung", ignoreCase = true) &&
                model.equals("SM-A5560", ignoreCase = true)
}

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

data class HardwareNodeReading(
    val path: String,
    val exists: Boolean,
    val readable: Boolean,
    val writable: Boolean,
    val value: String
)

data class CpuLoadReading(val core: String, val loadPercent: Double)

data class A55HardwareSnapshot(
    val status: HardwareProbeStatus,
    val identity: DeviceBuildIdentity,
    val nodes: List<HardwareNodeReading> = emptyList(),
    val cpuLoads: List<CpuLoadReading> = emptyList()
) {
    fun nodesUnder(prefix: String) = nodes.filter {
        val normalized = prefix.trimEnd('/')
        it.path == normalized || it.path.startsWith("$normalized/")
    }
}

class A55HardwareBackend : ReadOnlyHardwareBackend<A55HardwareSnapshot> {
    override fun discover(): A55HardwareSnapshot {
        val identity = DeviceBuildIdentity.current()
        if (!identity.isSamsungA5560()) {
            return A55HardwareSnapshot(HardwareProbeStatus.OTHER_DEVICE, identity)
        }
        // The UI cached root flag can become stale when the su process exits.
        // Check the persistent root shell immediately before discovery.
        val hasRoot = try {
            KeepShellPublic.checkRoot()
        } catch (ex: Exception) {
            false
        }
        if (!hasRoot) {
            return A55HardwareSnapshot(HardwareProbeStatus.ROOT_NOT_AVAILABLE, identity)
        }

        val output = try {
            KeepShellPublic.doCmdSync(READ_ONLY_DISCOVERY_SCRIPT)
        } catch (ex: Exception) {
            return A55HardwareSnapshot(HardwareProbeStatus.READ_FAILED, identity)
        }
        if (!hasProbeEnvelope(output)) {
            return A55HardwareSnapshot(HardwareProbeStatus.READ_FAILED, identity)
        }

        return A55HardwareSnapshot(
            status = HardwareProbeStatus.SUCCESS,
            identity = identity,
            nodes = parseNodeReadings(output),
            cpuLoads = parseCpuLoads(output)
        )
    }

    private fun hasProbeEnvelope(output: String): Boolean {
        var beginCount = 0
        var endCount = 0
        var sawBegin = false
        var sawEnd = false
        output.replace("\r", "").lineSequence().forEach { line ->
            when (line) {
                "__A55_PROBE_BEGIN__" -> {
                    beginCount++
                    if (sawBegin || sawEnd) return false
                    sawBegin = true
                }
                "__A55_PROBE_END__" -> {
                    endCount++
                    if (!sawBegin || sawEnd) return false
                    sawEnd = true
                }
            }
        }
        return beginCount == 1 && endCount == 1 && sawBegin && sawEnd
    }

    private fun parseCpuLoads(output: String): List<CpuLoadReading> {
        fun parseBlock(begin: String, end: String): Map<String, List<Long>> {
            val result = LinkedHashMap<String, List<Long>>()
            val invalidCores = HashSet<String>()
            var inBlock = false
            var invalid = false
            output.replace("\r", "").lineSequence().forEach { line ->
                when {
                    line == begin -> {
                        if (inBlock) invalid = true
                        inBlock = true
                    }
                    line == end -> {
                        if (!inBlock) invalid = true
                        inBlock = false
                    }
                    inBlock && line.startsWith("__CPU_STAT_DATA__") -> {
                        val statLine = line.removePrefix("__CPU_STAT_DATA__").trim()
                        val fields = statLine.split(Regex("\\s+"))
                        val core = fields.firstOrNull() ?: ""
                        val coreValid = core == "cpu" ||
                                (core.matches(Regex("cpu[0-9]{1,3}")) &&
                                        (core.removePrefix("cpu").toIntOrNull() ?: 256) <= 255)
                        if (!coreValid) {
                            // Ignore unrecognized rows; they cannot forge a valid core sample.
                        } else if (!invalidCores.contains(core)) {
                            if (fields.size !in 5..11) {
                                result.remove(core)
                                invalidCores.add(core)
                            } else {
                                val values = fields.drop(1).map { it.toLongOrNull() }
                                if (values.any { it == null || it < 0L }) {
                                    // Once a core row is malformed, a later duplicate
                                    // cannot make that same core trustworthy again.
                                    result.remove(core)
                                    invalidCores.add(core)
                                } else if (result.containsKey(core)) {
                                    result.remove(core)
                                    invalidCores.add(core)
                                } else {
                                    result[core] = values.filterNotNull()
                                }
                            }
                        }
                    }
                }
            }
            if (inBlock || invalid) return emptyMap()
            return result
        }

        val before = parseBlock("__CPU_STAT_FIRST_BEGIN__", "__CPU_STAT_FIRST_END__")
        val after = parseBlock("__CPU_STAT_SECOND_BEGIN__", "__CPU_STAT_SECOND_END__")
        if (before.isEmpty() || after.isEmpty()) return emptyList()
        val result = ArrayList<CpuLoadReading>()

        after.forEach { (core, end) ->
            val start = before[core] ?: return@forEach
            if (start.size != end.size || start.size < 4) return@forEach
            var totalDelta = 0L
            // Linux guest/guest_nice are already included in user/nice.
            // Sum only the first eight accounting fields to avoid double counting.
            for (index in 0 until minOf(start.size, 8)) {
                if (end[index] < start[index]) return@forEach
                val delta = end[index] - start[index]
                if (delta > Long.MAX_VALUE - totalDelta) return@forEach
                totalDelta += delta
            }
            val idleDelta = end[3] - start[3]
            val ioWaitDelta = if (start.size > 4) end[4] - start[4] else 0L
            if (ioWaitDelta > Long.MAX_VALUE - idleDelta) return@forEach
            val totalIdleDelta = idleDelta + ioWaitDelta
            if (totalDelta <= 0L || totalIdleDelta < 0L || totalIdleDelta > totalDelta) return@forEach
            val busy = totalDelta - totalIdleDelta
            result.add(CpuLoadReading(core, busy.toDouble() * 100.0 / totalDelta))
        }
        return result.sortedWith(compareBy<CpuLoadReading> {
            if (it.core == "cpu") -1 else it.core.removePrefix("cpu").toIntOrNull() ?: Int.MAX_VALUE
        })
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
                result.add(HardwareNodeReading(path, exists, readable, writable, value.toString().trim()))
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
                !inValue && line.startsWith("__NODE_BEGIN__") -> {
                    flush()
                    path = line.removePrefix("__NODE_BEGIN__")
                }
                !inValue && line == "__NODE_EXISTS__1" -> exists = true
                !inValue && line == "__NODE_READABLE__1" -> readable = true
                !inValue && line == "__NODE_WRITABLE__1" -> writable = true
                !inValue && line == "__NODE_VALUE_BEGIN__" -> inValue = true
                inValue && line == "__NODE_VALUE_END__" -> inValue = false
                !inValue && line == "__NODE_END__" -> flush()
                inValue && line.startsWith("__NODE_DATA__") -> {
                    if (value.isNotEmpty()) value.append('\n')
                    value.append(line.removePrefix("__NODE_DATA__"))
                }
            }
        }
        flush()
        return result
    }

    companion object {
        internal fun discoveryScriptForTesting(): String = READ_ONLY_DISCOVERY_SCRIPT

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
                    cat "${'$'}p" 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                    printf '\n__NODE_VALUE_END__\n'
                fi
                printf '__NODE_END__\n'
            }

            for policy in /sys/devices/system/cpu/cpufreq/policy*; do
                [ -d "${'$'}policy" ] || continue
                for key in related_cpus affected_cpus scaling_available_governors scaling_governor scaling_available_frequencies scaling_min_freq scaling_max_freq scaling_cur_freq cpuinfo_min_freq cpuinfo_max_freq; do
                    probe_node "${'$'}policy/${'$'}key"
                done
            done

            for p in /sys/kernel/gpu/gpu_available_governor /sys/kernel/gpu/gpu_governor /sys/kernel/gpu/gpu_freq_table /sys/kernel/gpu/gpu_clock /sys/kernel/gpu/gpu_min_clock /sys/kernel/gpu/gpu_max_clock /sys/kernel/gpu/gpu_busy /sys/kernel/gpu/gpu_utilization; do
                probe_node "${'$'}p"
            done

            for devfreq in /sys/class/devfreq/*gpu* /sys/class/devfreq/*mali* /sys/class/devfreq/*g3d*; do
                [ -d "${'$'}devfreq" ] || continue
                for key in cur_freq available_frequencies governor available_governors min_freq max_freq gpu_load load utilization utilisation busy; do
                    probe_node "${'$'}devfreq/${'$'}key"
                done
            done

            for zone in /sys/class/thermal/thermal_zone*; do
                [ -d "${'$'}zone" ] || continue
                probe_node "${'$'}zone/type"
                probe_node "${'$'}zone/temp"
                for trip_temp in "${'$'}zone"/trip_point_*_temp; do
                    [ -r "${'$'}trip_temp" ] || continue
                    probe_node "${'$'}trip_temp"
                    probe_node "${'$'}{trip_temp%_temp}_type"
                done
            done

            # Read cooling state for diagnostics; never write cooling-device nodes.
            for cooling in /sys/class/thermal/cooling_device*; do
                [ -d "${'$'}cooling" ] || continue
                probe_node "${'$'}cooling/type"
                probe_node "${'$'}cooling/cur_state"
                probe_node "${'$'}cooling/max_state"
            done

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/cpuinfo
            probe_node /proc/loadavg
            probe_node /proc/meminfo
            probe_node /proc/pressure/cpu
            probe_node /proc/pressure/memory
            probe_node /proc/pressure/io

            # Optional SoC identity properties; missing nodes are reported, never assumed.
            probe_node /sys/devices/soc0/machine
            probe_node /sys/devices/soc0/family
            probe_node /sys/devices/soc0/soc_id

            # Device-tree DDR type is binary; emit its hexadecimal value safely.
            printf '__NODE_BEGIN__/proc/device-tree/memory/ddr_device_type (hex)\n'
            if [ -e '/proc/device-tree/memory/ddr_device_type' ]; then
                printf '__NODE_EXISTS__1\n'
                [ -r '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_READABLE__1\n'
                [ -w '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_WRITABLE__1\n'
                printf '__NODE_VALUE_BEGIN__\n'
                od -An -tx '/proc/device-tree/memory/ddr_device_type' 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                printf '__NODE_VALUE_END__\n'
            fi
            printf '__NODE_END__\n'

            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}zone" ] || continue
                probe_node "${'

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/cpuinfo
            probe_node /proc/loadavg
            probe_node /proc/meminfo
            probe_node /proc/pressure/cpu
            probe_node /proc/pressure/memory
            probe_node /proc/pressure/io

            # Optional SoC identity properties; missing nodes are reported, never assumed.
            probe_node /sys/devices/soc0/machine
            probe_node /sys/devices/soc0/family
            probe_node /sys/devices/soc0/soc_id

            # Device-tree DDR type is binary; emit its hexadecimal value safely.
            printf '__NODE_BEGIN__/proc/device-tree/memory/ddr_device_type (hex)\n'
            if [ -e '/proc/device-tree/memory/ddr_device_type' ]; then
                printf '__NODE_EXISTS__1\n'
                [ -r '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_READABLE__1\n'
                [ -w '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_WRITABLE__1\n'
                printf '__NODE_VALUE_BEGIN__\n'
                od -An -tx '/proc/device-tree/memory/ddr_device_type' 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                printf '__NODE_VALUE_END__\n'
            fi
            printf '__NODE_END__\n'

            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}zone/type"
                probe_node "${'

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/cpuinfo
            probe_node /proc/loadavg
            probe_node /proc/meminfo
            probe_node /proc/pressure/cpu
            probe_node /proc/pressure/memory
            probe_node /proc/pressure/io

            # Optional SoC identity properties; missing nodes are reported, never assumed.
            probe_node /sys/devices/soc0/machine
            probe_node /sys/devices/soc0/family
            probe_node /sys/devices/soc0/soc_id

            # Device-tree DDR type is binary; emit its hexadecimal value safely.
            printf '__NODE_BEGIN__/proc/device-tree/memory/ddr_device_type (hex)\n'
            if [ -e '/proc/device-tree/memory/ddr_device_type' ]; then
                printf '__NODE_EXISTS__1\n'
                [ -r '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_READABLE__1\n'
                [ -w '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_WRITABLE__1\n'
                printf '__NODE_VALUE_BEGIN__\n'
                od -An -tx '/proc/device-tree/memory/ddr_device_type' 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                printf '__NODE_VALUE_END__\n'
            fi
            printf '__NODE_END__\n'

            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}zone/temp"
                for trip_temp in "${'

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/cpuinfo
            probe_node /proc/loadavg
            probe_node /proc/meminfo
            probe_node /proc/pressure/cpu
            probe_node /proc/pressure/memory
            probe_node /proc/pressure/io

            # Optional SoC identity properties; missing nodes are reported, never assumed.
            probe_node /sys/devices/soc0/machine
            probe_node /sys/devices/soc0/family
            probe_node /sys/devices/soc0/soc_id

            # Device-tree DDR type is binary; emit its hexadecimal value safely.
            printf '__NODE_BEGIN__/proc/device-tree/memory/ddr_device_type (hex)\n'
            if [ -e '/proc/device-tree/memory/ddr_device_type' ]; then
                printf '__NODE_EXISTS__1\n'
                [ -r '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_READABLE__1\n'
                [ -w '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_WRITABLE__1\n'
                printf '__NODE_VALUE_BEGIN__\n'
                od -An -tx '/proc/device-tree/memory/ddr_device_type' 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                printf '__NODE_VALUE_END__\n'
            fi
            printf '__NODE_END__\n'

            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}zone"/trip_point_*_temp; do
                    [ -r "${'

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/cpuinfo
            probe_node /proc/loadavg
            probe_node /proc/meminfo
            probe_node /proc/pressure/cpu
            probe_node /proc/pressure/memory
            probe_node /proc/pressure/io

            # Optional SoC identity properties; missing nodes are reported, never assumed.
            probe_node /sys/devices/soc0/machine
            probe_node /sys/devices/soc0/family
            probe_node /sys/devices/soc0/soc_id

            # Device-tree DDR type is binary; emit its hexadecimal value safely.
            printf '__NODE_BEGIN__/proc/device-tree/memory/ddr_device_type (hex)\n'
            if [ -e '/proc/device-tree/memory/ddr_device_type' ]; then
                printf '__NODE_EXISTS__1\n'
                [ -r '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_READABLE__1\n'
                [ -w '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_WRITABLE__1\n'
                printf '__NODE_VALUE_BEGIN__\n'
                od -An -tx '/proc/device-tree/memory/ddr_device_type' 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                printf '__NODE_VALUE_END__\n'
            fi
            printf '__NODE_END__\n'

            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}trip_temp" ] || continue
                    probe_node "${'

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/cpuinfo
            probe_node /proc/loadavg
            probe_node /proc/meminfo
            probe_node /proc/pressure/cpu
            probe_node /proc/pressure/memory
            probe_node /proc/pressure/io

            # Optional SoC identity properties; missing nodes are reported, never assumed.
            probe_node /sys/devices/soc0/machine
            probe_node /sys/devices/soc0/family
            probe_node /sys/devices/soc0/soc_id

            # Device-tree DDR type is binary; emit its hexadecimal value safely.
            printf '__NODE_BEGIN__/proc/device-tree/memory/ddr_device_type (hex)\n'
            if [ -e '/proc/device-tree/memory/ddr_device_type' ]; then
                printf '__NODE_EXISTS__1\n'
                [ -r '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_READABLE__1\n'
                [ -w '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_WRITABLE__1\n'
                printf '__NODE_VALUE_BEGIN__\n'
                od -An -tx '/proc/device-tree/memory/ddr_device_type' 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                printf '__NODE_VALUE_END__\n'
            fi
            printf '__NODE_END__\n'

            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}trip_temp"
                    probe_node "${'

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/cpuinfo
            probe_node /proc/loadavg
            probe_node /proc/meminfo
            probe_node /proc/pressure/cpu
            probe_node /proc/pressure/memory
            probe_node /proc/pressure/io

            # Optional SoC identity properties; missing nodes are reported, never assumed.
            probe_node /sys/devices/soc0/machine
            probe_node /sys/devices/soc0/family
            probe_node /sys/devices/soc0/soc_id

            # Device-tree DDR type is binary; emit its hexadecimal value safely.
            printf '__NODE_BEGIN__/proc/device-tree/memory/ddr_device_type (hex)\n'
            if [ -e '/proc/device-tree/memory/ddr_device_type' ]; then
                printf '__NODE_EXISTS__1\n'
                [ -r '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_READABLE__1\n'
                [ -w '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_WRITABLE__1\n'
                printf '__NODE_VALUE_BEGIN__\n'
                od -An -tx '/proc/device-tree/memory/ddr_device_type' 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                printf '__NODE_VALUE_END__\n'
            fi
            printf '__NODE_END__\n'

            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}{trip_temp%_temp}_type"
                done
            done

            # Read cooling state for diagnostics; never write cooling-device nodes.
            for cooling in /sys/class/thermal/cooling_device*; do
                [ -d "${'

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/cpuinfo
            probe_node /proc/loadavg
            probe_node /proc/meminfo
            probe_node /proc/pressure/cpu
            probe_node /proc/pressure/memory
            probe_node /proc/pressure/io

            # Optional SoC identity properties; missing nodes are reported, never assumed.
            probe_node /sys/devices/soc0/machine
            probe_node /sys/devices/soc0/family
            probe_node /sys/devices/soc0/soc_id

            # Device-tree DDR type is binary; emit its hexadecimal value safely.
            printf '__NODE_BEGIN__/proc/device-tree/memory/ddr_device_type (hex)\n'
            if [ -e '/proc/device-tree/memory/ddr_device_type' ]; then
                printf '__NODE_EXISTS__1\n'
                [ -r '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_READABLE__1\n'
                [ -w '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_WRITABLE__1\n'
                printf '__NODE_VALUE_BEGIN__\n'
                od -An -tx '/proc/device-tree/memory/ddr_device_type' 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                printf '__NODE_VALUE_END__\n'
            fi
            printf '__NODE_END__\n'

            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}cooling" ] || continue
                probe_node "${'

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/cpuinfo
            probe_node /proc/loadavg
            probe_node /proc/meminfo
            probe_node /proc/pressure/cpu
            probe_node /proc/pressure/memory
            probe_node /proc/pressure/io

            # Optional SoC identity properties; missing nodes are reported, never assumed.
            probe_node /sys/devices/soc0/machine
            probe_node /sys/devices/soc0/family
            probe_node /sys/devices/soc0/soc_id

            # Device-tree DDR type is binary; emit its hexadecimal value safely.
            printf '__NODE_BEGIN__/proc/device-tree/memory/ddr_device_type (hex)\n'
            if [ -e '/proc/device-tree/memory/ddr_device_type' ]; then
                printf '__NODE_EXISTS__1\n'
                [ -r '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_READABLE__1\n'
                [ -w '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_WRITABLE__1\n'
                printf '__NODE_VALUE_BEGIN__\n'
                od -An -tx '/proc/device-tree/memory/ddr_device_type' 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                printf '__NODE_VALUE_END__\n'
            fi
            printf '__NODE_END__\n'

            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}cooling/type"
                probe_node "${'

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/cpuinfo
            probe_node /proc/loadavg
            probe_node /proc/meminfo
            probe_node /proc/pressure/cpu
            probe_node /proc/pressure/memory
            probe_node /proc/pressure/io

            # Optional SoC identity properties; missing nodes are reported, never assumed.
            probe_node /sys/devices/soc0/machine
            probe_node /sys/devices/soc0/family
            probe_node /sys/devices/soc0/soc_id

            # Device-tree DDR type is binary; emit its hexadecimal value safely.
            printf '__NODE_BEGIN__/proc/device-tree/memory/ddr_device_type (hex)\n'
            if [ -e '/proc/device-tree/memory/ddr_device_type' ]; then
                printf '__NODE_EXISTS__1\n'
                [ -r '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_READABLE__1\n'
                [ -w '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_WRITABLE__1\n'
                printf '__NODE_VALUE_BEGIN__\n'
                od -An -tx '/proc/device-tree/memory/ddr_device_type' 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                printf '__NODE_VALUE_END__\n'
            fi
            printf '__NODE_END__\n'

            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}cooling/cur_state"
                probe_node "${'

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/cpuinfo
            probe_node /proc/loadavg
            probe_node /proc/meminfo
            probe_node /proc/pressure/cpu
            probe_node /proc/pressure/memory
            probe_node /proc/pressure/io

            # Optional SoC identity properties; missing nodes are reported, never assumed.
            probe_node /sys/devices/soc0/machine
            probe_node /sys/devices/soc0/family
            probe_node /sys/devices/soc0/soc_id

            # Device-tree DDR type is binary; emit its hexadecimal value safely.
            printf '__NODE_BEGIN__/proc/device-tree/memory/ddr_device_type (hex)\n'
            if [ -e '/proc/device-tree/memory/ddr_device_type' ]; then
                printf '__NODE_EXISTS__1\n'
                [ -r '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_READABLE__1\n'
                [ -w '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_WRITABLE__1\n'
                printf '__NODE_VALUE_BEGIN__\n'
                od -An -tx '/proc/device-tree/memory/ddr_device_type' 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                printf '__NODE_VALUE_END__\n'
            fi
            printf '__NODE_END__\n'

            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
}cooling/max_state"
            done

            probe_node /sys/devices/system/cpu/online
            probe_node /sys/devices/system/cpu/present
            probe_node /proc/cpuinfo
            probe_node /proc/loadavg
            probe_node /proc/meminfo
            probe_node /proc/pressure/cpu
            probe_node /proc/pressure/memory
            probe_node /proc/pressure/io

            # Optional SoC identity properties; missing nodes are reported, never assumed.
            probe_node /sys/devices/soc0/machine
            probe_node /sys/devices/soc0/family
            probe_node /sys/devices/soc0/soc_id

            # Device-tree DDR type is binary; emit its hexadecimal value safely.
            printf '__NODE_BEGIN__/proc/device-tree/memory/ddr_device_type (hex)\n'
            if [ -e '/proc/device-tree/memory/ddr_device_type' ]; then
                printf '__NODE_EXISTS__1\n'
                [ -r '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_READABLE__1\n'
                [ -w '/proc/device-tree/memory/ddr_device_type' ] && printf '__NODE_WRITABLE__1\n'
                printf '__NODE_VALUE_BEGIN__\n'
                od -An -tx '/proc/device-tree/memory/ddr_device_type' 2>/dev/null | tr '|' '_' | sed 's/^/__NODE_DATA__/'
                printf '__NODE_VALUE_END__\n'
            fi
            printf '__NODE_END__\n'

            printf '__CPU_STAT_FIRST_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_FIRST_END__\n'
            sleep 0.25
            printf '__CPU_STAT_SECOND_BEGIN__\n'
            grep '^cpu' /proc/stat 2>/dev/null | tr '|' '_' | sed 's/^/__CPU_STAT_DATA__/'
            printf '__CPU_STAT_SECOND_END__\n'

            printf '__A55_PROBE_END__\n'
        """
    }
}
