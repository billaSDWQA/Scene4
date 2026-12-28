package com.omarea.vtools

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class SceneJNITest {
    @Test
    fun parsesSysfsNumericPrefixLikeFscanf() {
        assertEquals(12345L, SceneJNI.parseKernelLong("  \n12345 678\n"))
        assertEquals(-42L, SceneJNI.parseKernelLong("-42\n"))
        assertEquals(123L, SceneJNI.parseKernelLong("123suffix"))
    }

    @Test
    fun invalidInputReturnsMinusOne() {
        assertEquals(-1L, SceneJNI.parseKernelLong("not-a-number"))
        assertEquals(-1L, SceneJNI.parseKernelLong(""))
    }

    @Test
    fun readsFileAndReturnsMinusOneForMissingPath() {
        val file = File.createTempFile("scene-jni", ".txt")
        try {
            file.writeText(" 987654\n")
            assertEquals(987654L, SceneJNI().getKernelPropLong(file.absolutePath))
        } finally {
            file.delete()
        }
        assertEquals(-1L, SceneJNI().getKernelPropLong("/path/that/does/not/exist"))
    }
}
