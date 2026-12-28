package com.omarea.library.hardware;

import org.junit.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;

import static org.junit.Assert.*;

/**
 * Adversarial tests for the pure A55 safety boundary.
 * Reflection lets this test compile and fail as an assertion before the
 * production helper exists, making the RED phase explicit.
 */
public class A55PolicySafetyTest {
    private Object call(String name, Class<?>[] parameterTypes, Object... args) throws Exception {
        Class<?> type;
        try {
            type = Class.forName("com.omarea.library.hardware.A55PolicySafety");
        } catch (ClassNotFoundException missing) {
            fail("A55PolicySafety is not implemented yet");
            return null;
        }

        Method method;
        try {
            method = type.getMethod(name, parameterTypes);
        } catch (NoSuchMethodException missingMethod) {
            fail("A55PolicySafety." + name + " is not implemented yet");
            return null;
        }
        try {
            return method.invoke(null, args);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw new AssertionError(cause);
        }
    }

    private String[] parse(String raw) throws Exception {
        return (String[]) call("parseCpuList", new Class<?>[]{String.class}, raw);
    }

    private boolean validFrequency(String value) throws Exception {
        return (Boolean) call("isValidFrequency", new Class<?>[]{String.class}, value);
    }

    private boolean validGovernor(String value) throws Exception {
        return (Boolean) call("isValidGovernor", new Class<?>[]{String.class}, value);
    }

    private boolean allowed(String value, String list) throws Exception {
        return (Boolean) call("isAllowedValue",
                new Class<?>[]{String.class, String.class}, value, list);
    }

    private String[] plan(long min, long max, String requestedMin, String requestedMax) throws Exception {
        return (String[]) call("planFrequencyWrites",
                new Class<?>[]{long.class, long.class, String.class, String.class},
                min, max, requestedMin, requestedMax);
    }

    private String command(String path, String node, String value, String allowNode) throws Exception {
        return (String) call("buildCpuWriteCommand",
                new Class<?>[]{String.class, String.class, String.class, String.class},
                path, node, value, allowNode);
    }

    @Test
    public void parsesWhitespaceSeparatedCpuIds() throws Exception {
        assertArrayEquals(new String[]{"0", "1", "2", "3"}, parse("0 1 2 3"));
    }

    @Test
    public void expandsCommaSeparatedRangesAndSortsIds() throws Exception {
        assertArrayEquals(new String[]{"0", "1", "2", "3", "7", "8"},
                parse("0-3,8,7"));
    }

    @Test
    public void normalizesDuplicateCpuIds() throws Exception {
        assertArrayEquals(new String[]{"0", "1", "2"}, parse("2 1 1 0"));
    }

    @Test
    public void rejectsMalformedCpuLists() throws Exception {
        assertEquals(0, parse("").length);
        assertEquals(0, parse("0--2").length);
        assertEquals(0, parse("-1 0").length);
        assertEquals(0, parse("1-3-5").length);
        assertEquals(0, parse("0,,1").length);
        assertEquals(0, parse("0-999999").length);
        assertEquals(0, parse("0 1\n__NODE_END__").length);
    }

    @Test
    public void acceptsOnlyPositiveBoundedFrequencyNumbers() throws Exception {
        assertTrue(validFrequency("450000"));
        assertTrue(validFrequency("1300000"));
        assertFalse(validFrequency("0"));
        assertFalse(validFrequency("-1"));
        assertFalse(validFrequency("1.2"));
        assertFalse(validFrequency("1000000;id"));
        assertFalse(validFrequency("9999999999999"));
        assertFalse(validFrequency(" 900000"));
        assertFalse(validFrequency(null));
    }

    @Test
    public void validatesRequestedFrequencyWindowAsOneProfileUnit() throws Exception {
        assertTrue((Boolean) call("isValidFrequencyWindow",
                new Class<?>[]{long.class, long.class, String.class, String.class},
                300000L, 900000L, "450000", "850000"));
        assertTrue((Boolean) call("isValidFrequencyWindow",
                new Class<?>[]{long.class, long.class, String.class, String.class},
                300000L, 900000L, "300000", ""));
        assertFalse((Boolean) call("isValidFrequencyWindow",
                new Class<?>[]{long.class, long.class, String.class, String.class},
                300000L, 900000L, "950000", ""));
        assertFalse((Boolean) call("isValidFrequencyWindow",
                new Class<?>[]{long.class, long.class, String.class, String.class},
                300000L, 900000L, "800000", "700000"));
        assertFalse((Boolean) call("isValidFrequencyWindow",
                new Class<?>[]{long.class, long.class, String.class, String.class},
                0L, 900000L, "450000", ""));
    }

    @Test
    public void acceptsOnlySimpleGovernorTokens() throws Exception {
        assertTrue(validGovernor("schedutil"));
        assertTrue(validGovernor("performance"));
        assertFalse(validGovernor(""));
        assertFalse(validGovernor("schedutil;id"));
        assertFalse(validGovernor("sched util"));
        assertFalse(validGovernor("governor\nreboot"));
        assertFalse(validGovernor(null));
    }

    @Test
    public void allowlistUsesExactTokensNotSubstrings() throws Exception {
        assertTrue(allowed("schedutil", "performance schedutil powersave"));
        assertFalse(allowed("sched", "performance schedutil powersave"));
        assertFalse(allowed("schedutil;id", "performance schedutil powersave"));
        assertFalse(allowed("schedutil", ""));
        assertFalse(allowed("schedutil", "permission denied"));
    }

    @Test
    public void plansSafeOrderWhenRaisingBothFrequencyLimits() throws Exception {
        assertArrayEquals(new String[]{"scaling_max_freq=1200000", "scaling_min_freq=1000000"},
                plan(300000L, 900000L, "1000000", "1200000"));
    }

    @Test
    public void plansSafeOrderWhenLoweringBothFrequencyLimits() throws Exception {
        assertArrayEquals(new String[]{"scaling_min_freq=200000", "scaling_max_freq=400000"},
                plan(500000L, 1300000L, "200000", "400000"));
    }

    @Test
    public void plansNormalWindowUpdatesWithoutCrossingCurrentBounds() throws Exception {
        assertArrayEquals(new String[]{"scaling_min_freq=600000", "scaling_max_freq=1100000"},
                plan(300000L, 900000L, "600000", "1100000"));
    }

    @Test
    public void rejectsCrossedOrInvalidFrequencyWindows() throws Exception {
        assertEquals(0, plan(300000L, 900000L, "800000", "700000").length);
        assertEquals(0, plan(900000L, 300000L, "200000", "1000000").length);
        assertEquals(0, plan(0L, 900000L, "200000", "800000").length);
        assertEquals(0, plan(300000L, 900000L, "1;id", "800000").length);
    }

    @Test
    public void emitsCommandOnlyForFixedPolicyPathsAndNodes() throws Exception {
        String valid = command("/sys/devices/system/cpu/cpufreq/policy0",
                "scaling_min_freq", "450000", "scaling_available_frequencies");
        assertFalse(valid.isEmpty());
        assertTrue(valid.contains("/sys/devices/system/cpu/cpufreq/policy0"));
        assertTrue(valid.contains("scaling_max_freq"));
        assertTrue(valid.contains("A55_WRITE_ROLLED_BACK"));

        assertEquals("", command("/tmp/policy0", "scaling_min_freq",
                "450000", "scaling_available_frequencies"));
        assertEquals("", command("/sys/devices/system/cpu/cpufreq/policy0/../../cpu0",
                "scaling_min_freq", "450000", "scaling_available_frequencies"));
        assertEquals("", command("/sys/devices/system/cpu/cpufreq/policy0",
                "online", "1", "scaling_available_frequencies"));
        assertEquals("", command("/sys/devices/system/cpu/cpufreq/policy0",
                "scaling_min_freq", "450000;id", "scaling_available_frequencies"));
        assertEquals("", command("/sys/devices/system/cpu/cpufreq/policy0",
                "scaling_min_freq", "450000", "scaling_governor"));
    }

    @Test
    public void generatedFrequencyCommandRechecksBoundsAtWriteTime() throws Exception {
        String generated = command("/sys/devices/system/cpu/cpufreq/policy1",
                "scaling_max_freq", "900000", "scaling_available_frequencies");
        assertTrue(generated.contains("scaling_min_freq"));
        assertTrue(generated.contains(" -ge "));
        assertTrue(generated.contains("A55_WRITE_UNSUPPORTED"));
        assertTrue(generated.contains("A55_WRITE_OK"));
    }

    @Test
    public void generatedGovernorCommandRejectsShellMetacharacters() throws Exception {
        String good = command("/sys/devices/system/cpu/cpufreq/policy2",
                "scaling_governor", "schedutil", "scaling_available_governors");
        assertFalse(good.isEmpty());
        assertEquals("", command("/sys/devices/system/cpu/cpufreq/policy2",
                "scaling_governor", "schedutil' ; id #", "scaling_available_governors"));
    }

    @Test
    public void generatedGpuMinCommandRechecksAllowlistAndMaximumBound() throws Exception {
        String generated = (String) call("buildGpuWriteCommand",
                new Class<?>[]{String.class, String.class}, "gpu_min_clock", "600000");
        assertFalse(generated.isEmpty());
        assertTrue(generated.contains("/sys/kernel/gpu/gpu_freq_table"));
        assertTrue(generated.contains("/sys/kernel/gpu/gpu_max_clock"));
        assertTrue(generated.contains(" -lt "));
        assertTrue(generated.contains("A55_GPU_WRITE_ROLLED_BACK"));
    }

    @Test
    public void generatedGpuMaxCommandRechecksMinimumBound() throws Exception {
        String generated = (String) call("buildGpuWriteCommand",
                new Class<?>[]{String.class, String.class}, "gpu_max_clock", "1000000");
        assertFalse(generated.isEmpty());
        assertTrue(generated.contains("/sys/kernel/gpu/gpu_min_clock"));
        assertTrue(generated.contains(" -gt "));
    }

    @Test
    public void generatedGpuGovernorCommandUsesGovernorAllowlist() throws Exception {
        String generated = (String) call("buildGpuWriteCommand",
                new Class<?>[]{String.class, String.class}, "gpu_governor", "simple_ondemand");
        assertFalse(generated.isEmpty());
        assertTrue(generated.contains("/sys/kernel/gpu/gpu_available_governor"));
        assertEquals("", call("buildGpuWriteCommand",
                new Class<?>[]{String.class, String.class}, "gpu_governor", "simple_ondemand;id"));
    }

    @Test
    public void gpuCommandBuilderRejectsUnknownNodesAndPayloads() throws Exception {
        assertEquals("", call("buildGpuWriteCommand",
                new Class<?>[]{String.class, String.class}, "gpu_busy", "1"));
        assertEquals("", call("buildGpuWriteCommand",
                new Class<?>[]{String.class, String.class}, "gpu_min_clock", "600000' ; id #"));
        assertEquals("", call("buildGpuWriteCommand",
                new Class<?>[]{String.class, String.class}, "gpu_max_clock", "0"));
    }
    private void assertPosixShellSyntax(String script) throws Exception {
        if (!new File("/bin/sh").exists()) {
            // GitHub Actions uses Ubuntu; skip on host systems without POSIX sh.
            return;
        }
        Process process = new ProcessBuilder("/bin/sh", "-n").start();
        OutputStream input = process.getOutputStream();
        input.write(script.getBytes(Charset.forName("UTF-8")));
        input.close();

        int exitCode = process.waitFor();
        ByteArrayOutputStream error = new ByteArrayOutputStream();
        InputStream stream = process.getErrorStream();
        byte[] buffer = new byte[1024];
        int count;
        while ((count = stream.read(buffer)) >= 0) {
            error.write(buffer, 0, count);
        }
        stream.close();
        assertEquals("Invalid POSIX shell: " + error.toString("UTF-8"), 0, exitCode);
    }

    @Test
    public void generatedCpuAndGpuTransactionsParseAsPosixShell() throws Exception {
        assertPosixShellSyntax(command("/sys/devices/system/cpu/cpufreq/policy0",
                "scaling_min_freq", "450000", "scaling_available_frequencies"));
        assertPosixShellSyntax(command("/sys/devices/system/cpu/cpufreq/policy0",
                "scaling_max_freq", "1300000", "scaling_available_frequencies"));
        assertPosixShellSyntax(command("/sys/devices/system/cpu/cpufreq/policy0",
                "scaling_governor", "schedutil", "scaling_available_governors"));

        assertPosixShellSyntax((String) call("buildGpuWriteCommand",
                new Class<?>[]{String.class, String.class}, "gpu_min_clock", "450000"));
        assertPosixShellSyntax((String) call("buildGpuWriteCommand",
                new Class<?>[]{String.class, String.class}, "gpu_max_clock", "1300000"));
        assertPosixShellSyntax((String) call("buildGpuWriteCommand",
                new Class<?>[]{String.class, String.class}, "gpu_governor", "simple_ondemand"));
    }


    @Test
    public void blocksRawLegacyPowerProfilesOnlyOnA55() throws Exception {
        assertTrue((Boolean) call("isLegacyPowerConfigBlocked",
                new Class<?>[]{boolean.class, boolean.class}, true, false));
        assertFalse((Boolean) call("isLegacyPowerConfigBlocked",
                new Class<?>[]{boolean.class, boolean.class}, true, true));
        assertFalse((Boolean) call("isLegacyPowerConfigBlocked",
                new Class<?>[]{boolean.class, boolean.class}, false, false));
    }
}
