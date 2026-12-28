package com.omarea.library.hardware;

import org.junit.Test;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.Assert.*;

public class A55HardwareBackendTest {
    private Object backend() throws Exception {
        Class<?> type = Class.forName("com.omarea.library.hardware.A55HardwareBackend");
        return type.getDeclaredConstructor().newInstance();
    }

    private Method backendMethod(String name) throws Exception {
        try {
            Method method = backend().getClass().getDeclaredMethod(name, String.class);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException missing) {
            fail("A55HardwareBackend." + name + " is not implemented yet");
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private List<?> parseNodes(String output) throws Exception {
        Object instance = backend();
        Method method = instance.getClass().getDeclaredMethod("parseNodeReadings", String.class);
        method.setAccessible(true);
        return (List<?>) method.invoke(instance, output);
    }

    @SuppressWarnings("unchecked")
    private List<?> parseCpuLoads(String output) throws Exception {
        Object instance = backend();
        Method method = instance.getClass().getDeclaredMethod("parseCpuLoads", String.class);
        method.setAccessible(true);
        return (List<?>) method.invoke(instance, output);
    }

    private String getter(Object target, String name) throws Exception {
        return String.valueOf(target.getClass().getMethod(name).invoke(target));
    }

    @Test
    public void nodeValueCannotForgeProbeControlMarkers() throws Exception {
        String output =
                "__NODE_BEGIN__/sys/kernel/gpu/gpu_clock\n" +
                "__NODE_EXISTS__1\n" +
                "__NODE_READABLE__1\n" +
                "__NODE_VALUE_BEGIN__\n" +
                "__NODE_DATA__450000\n" +
                "__NODE_DATA____NODE_BEGIN__/sys/fake/forged\n" +
                "__NODE_DATA____NODE_END__\n" +
                "__NODE_DATA____NODE_VALUE_END__\n" +
                "__NODE_VALUE_END__\n" +
                "__NODE_END__\n";

        List<?> nodes = parseNodes(output);
        assertEquals(1, nodes.size());
        assertEquals("/sys/kernel/gpu/gpu_clock", getter(nodes.get(0), "getPath"));
        assertEquals("450000\n__NODE_BEGIN__/sys/fake/forged\n__NODE_END__\n__NODE_VALUE_END__",
                getter(nodes.get(0), "getValue"));
    }

    @Test
    public void probeEnvelopeRequiresStandaloneMarkers() throws Exception {
        Object instance = backend();
        Method method = backendMethod("hasProbeEnvelope");

        assertFalse((Boolean) method.invoke(instance,
                "__NODE_DATA____A55_PROBE_BEGIN__\n__NODE_DATA____A55_PROBE_END__"));
        assertTrue((Boolean) method.invoke(instance,
                "__A55_PROBE_BEGIN__\n__A55_PROBE_END__"));
    }

    @Test
    public void nodesUnderRequiresPathBoundary() {
        DeviceBuildIdentity identity = new DeviceBuildIdentity(
                "samsung", "SM-A5560", "a55xzh", "a55x", "exynos", "exynos1480", "test");
        A55HardwareSnapshot snapshot = new A55HardwareSnapshot(
                HardwareProbeStatus.SUCCESS,
                identity,
                java.util.Arrays.asList(
                        new HardwareNodeReading("/sys/kernel/gpu/gpu_clock", true, true, false, "450000"),
                        new HardwareNodeReading("/sys/kernel/gpuEvil/fake", true, true, false, "forged")
                ),
                java.util.Collections.<CpuLoadReading>emptyList()
        );
        assertEquals(1, snapshot.nodesUnder("/sys/kernel/gpu").size());
    }

    @Test
    public void cpuStatPayloadCannotForgeSectionBoundaries() throws Exception {
        String output =
                "__CPU_STAT_FIRST_BEGIN__\n" +
                "__CPU_STAT_DATA__cpu 100 0 50 850 0 0 0 0\n" +
                "__CPU_STAT_DATA__cpu0 20 0 10 170 0 0 0 0\n" +
                "__CPU_STAT_DATA____CPU_STAT_SECOND_BEGIN__\n" +
                "__CPU_STAT_DATA__cpu1 20 0 10 170 0 0 0 0\n" +
                "__CPU_STAT_FIRST_END__\n" +
                "__CPU_STAT_SECOND_BEGIN__\n" +
                "__CPU_STAT_DATA__cpu 120 0 60 920 0 0 0 0\n" +
                "__CPU_STAT_DATA__cpu0 25 0 15 190 0 0 0 0\n" +
                "__CPU_STAT_SECOND_END__\n";

        List<?> loads = parseCpuLoads(output);
        assertEquals(2, loads.size());
        assertEquals("cpu", getter(loads.get(0), "getCore"));
        assertEquals("30.0", getter(loads.get(0), "getLoadPercent"));
        assertEquals("cpu0", getter(loads.get(1), "getCore"));
    }

    @Test
    public void probeEnvelopeRejectsDuplicateOrReorderedMarkers() throws Exception {
        Object instance = backend();
        Method method = backendMethod("hasProbeEnvelope");
        assertFalse((Boolean) method.invoke(instance,
                "__A55_PROBE_END__\n__A55_PROBE_BEGIN__"));
        assertFalse((Boolean) method.invoke(instance,
                "__A55_PROBE_BEGIN__\n__A55_PROBE_BEGIN__\n__A55_PROBE_END__"));
        assertFalse((Boolean) method.invoke(instance,
                "__A55_PROBE_BEGIN__\n__A55_PROBE_END__\n__A55_PROBE_END__"));
    }

    @Test
    public void malformedCpuRowsAreIgnoredAndCounterResetsAreRejected() throws Exception {
        String output =
                "__CPU_STAT_FIRST_BEGIN__\n" +
                "__CPU_STAT_DATA__cpu 100 0 50 850 0 0 0 0\n" +
                "__CPU_STAT_DATA__cpu0 20 0 10 170 0 0 0 0\n" +
                "__CPU_STAT_DATA__cpu1 10 bad 5 85 0 0 0 0\n" +
                "__CPU_STAT_DATA__cpu1 11 0 5 85 0 0 0 0\n" +
                "__CPU_STAT_FIRST_END__\n" +
                "__CPU_STAT_SECOND_BEGIN__\n" +
                "__CPU_STAT_DATA__cpu 120 0 60 920 0 0 0 0\n" +
                "__CPU_STAT_DATA__cpu0 15 0 15 190 0 0 0 0\n" +
                "__CPU_STAT_SECOND_END__\n";
        List<?> loads = parseCpuLoads(output);
        assertEquals(1, loads.size());
        assertEquals("cpu", getter(loads.get(0), "getCore"));
        assertEquals("30.0", getter(loads.get(0), "getLoadPercent"));
    }

    @Test
    public void duplicateCpuRowsCannotProduceAmbiguousLoad() throws Exception {
        String output =
                "__CPU_STAT_FIRST_BEGIN__\n" +
                "__CPU_STAT_DATA__cpu0 20 0 10 170\n" +
                "__CPU_STAT_DATA__cpu0 21 0 10 170\n" +
                "__CPU_STAT_FIRST_END__\n" +
                "__CPU_STAT_SECOND_BEGIN__\n" +
                "__CPU_STAT_DATA__cpu0 25 0 15 190\n" +
                "__CPU_STAT_SECOND_END__\n";
        assertTrue(parseCpuLoads(output).isEmpty());
    }

    @Test
    public void cpuGuestCountersAreNotDoubleCounted() throws Exception {
        String output =
                "__CPU_STAT_FIRST_BEGIN__\n" +
                "__CPU_STAT_DATA__cpu 100 0 50 850 0 0 0 0 50 0\n" +
                "__CPU_STAT_FIRST_END__\n" +
                "__CPU_STAT_SECOND_BEGIN__\n" +
                "__CPU_STAT_DATA__cpu 120 0 60 920 0 0 0 0 60 0\n" +
                "__CPU_STAT_SECOND_END__\n";
        List<?> loads = parseCpuLoads(output);
        assertEquals(1, loads.size());
        assertEquals("30.0", getter(loads.get(0), "getLoadPercent"));
    }
}
