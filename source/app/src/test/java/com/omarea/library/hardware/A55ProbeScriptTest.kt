package com.omarea.library.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class A55ProbeScriptTest {
    @Test
    fun readOnlyProbeScriptParsesAsPosixShell() {
        val script = A55HardwareBackend.discoveryScriptForTesting()
        val process = ProcessBuilder("/bin/sh", "-n").start()
        process.outputStream.use { it.write(script.toByteArray(Charsets.UTF_8)) }

        val error = ByteArrayOutputStream()
        process.errorStream.use { it.copyTo(error) }
        val exitCode = process.waitFor()

        assertEquals("Probe shell syntax error: ${error.toString("UTF-8")}", 0, exitCode)
    }

    @Test
    fun probeScriptContainsNoWriteOrPermissionMutationCommands() {
        val script = A55HardwareBackend.discoveryScriptForTesting()

        assertTrue(script.contains("probe_node()"))
        assertTrue(script.contains("cat \"\$p\""))
        assertTrue(script.contains("tr '|' '_'"))
        assertTrue(script.contains("printf '__NODE_DATA__'") || script.contains("sed 's/^/__NODE_DATA__/'"))
        assertTrue(script.contains("grep '^cpu' /proc/stat"))
        assertTrue(script.contains("trip_point_*_temp"))
        assertTrue(script.contains("cooling_device"))
        assertTrue(script.contains("/cur_state"))
        assertTrue(script.contains("/max_state"))

        assertFalse(script.contains("chmod "))
        assertFalse(script.contains("chown "))
        assertFalse(script.contains("tee "))
        assertFalse(Regex("(?m)^\\s*(echo|printf|cat|od|grep|sed|tr) .* > /(?:sys|proc)/").containsMatchIn(script))
        assertFalse(script.contains("rm -"))
    }
}
