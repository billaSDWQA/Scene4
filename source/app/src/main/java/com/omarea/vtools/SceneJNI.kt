package com.omarea.vtools

import java.io.File

/**
 * Reads numeric sysfs/procfs values without a JNI dependency.
 * This is behavior-compatible with the former fscanf("%ld") native helper.
 */
class SceneJNI {
    fun getKernelPropLong(path: String): Long {
        return try {
            parseKernelLong(File(path).readText(Charsets.US_ASCII))
        } catch (_: Exception) {
            -1L
        }
    }

    companion object {
        internal fun parseKernelLong(value: String): Long {
            val token = Regex("""^\s*([+-]?\d+)""").find(value)
                ?.groupValues?.getOrNull(1)
            return token?.toLongOrNull() ?: -1L
        }
    }
}
