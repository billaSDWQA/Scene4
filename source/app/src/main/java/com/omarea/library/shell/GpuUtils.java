package com.omarea.library.shell;

import android.os.Build;
import com.omarea.common.shell.KeepShellPublic;
import com.omarea.common.shell.KernelProrp;
import com.omarea.common.shell.RootFile;
import com.omarea.library.hardware.A55PolicySafety;
import com.omarea.model.CpuStatus;

import java.io.File;
import java.util.ArrayList;

public class GpuUtils {
    private static String GPU_LOAD_PATH = null;
    private static String GPU_FREQ_CMD = null;
    private static boolean GPU_FREQ_IS_A55_CLOCK = false;
    private static long A55_GPU_FREQ_DIVISOR = -1L;

    private static String GPU_MEMORY_CMD = null;
    private static String GPU_MEMORY_CMD1 = "cat /proc/mali/memory_usage | grep \"Total\" | cut -f2 -d \"(\" | cut -f1 -d \" \"";
    private static String GPU_MEMORY_CMD2 = null;

    private static String platform;
    private static boolean kgsGM = true;
    private static Boolean $isAdrenoGPU = null;
    private static Boolean $isMaliGPU = null;
    private static String gpuParamsDirAdreno = "/sys/class/kgsl/kgsl-3d0";
    private static String gpuParamsDirMali = "/sys/class/devfreq/gpufreq";
    private static String gpuParamsDir = null;

    private static boolean isMTK() {
        if (platform == null) {
            platform = new PlatformUtils().getCPUName();
        }
        return platform.startsWith("mt");
    }

    public static String getMemoryUsage() {
        // Xclipse exports a per-process allocation table and a byte-count total.
        // Parse only the explicit total row; never infer GPU memory from system RAM.
        if (isSamsungA55Model()) {
            String raw = KeepShellPublic.INSTANCE.doCmdSync("cat '/sys/kernel/gpu/mem_info'");
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("(?m)^\\s*total:\\s*([0-9]{1,20})\\s*$")
                    .matcher(raw == null ? "" : raw);
            if (matcher.find()) {
                try {
                    long bytes = Long.parseLong(matcher.group(1));
                    return (bytes / 1024L / 1024L) + "MB";
                } catch (NumberFormatException ignored) {
                }
            }
            return "?MB";
        }
        // MTK cat /proc/mali/memory_usage | grep "Total" | cut -f2 -d "(" | cut -f1 -d " "
        if (isMTK()) {
            String bytes = KeepShellPublic.INSTANCE.doCmdSync(GPU_MEMORY_CMD1);
            try {
                return (Long.parseLong(bytes) / 1024 / 1024) + "MB";
            } catch (Exception ex) {
                return "?MB";
            }
        } else if (kgsGM) {
            // /sys/devices/virtual/kgsl/kgsl/page_alloc
            String bytes = KeepShellPublic.INSTANCE.doCmdSync("cat /sys/devices/virtual/kgsl/kgsl/page_alloc");
            try {
                long b = (Long.parseLong(bytes));
                return (b / 1024 / 1024) + "MB";
            } catch (Exception ex) {
                kgsGM = false;
            }
        }
        return null;
    }

    public static String getGpuFreq() {
        // Xclipse's gpu_clock is a live sysfs node. Re-probe it on every read
        // instead of caching a stale path/permission result across service restarts.
        if (isSamsungA55Model()) {
            String path = "/sys/kernel/gpu/gpu_clock";
            if (!RootFile.INSTANCE.fileExists(path)) return "";
            String raw = KeepShellPublic.INSTANCE.doCmdSync("cat '" + path + "'");
            return formatA55GpuFrequencyValue(raw);
        }
        // A missing node may only mean root has not been granted yet. Retry discovery
        // instead of permanently caching an empty command on the first launch.
        if (GPU_FREQ_CMD == null || GPU_FREQ_CMD.isEmpty()) {
            if (isSamsungA55Model()) {
                // Xclipse A55 uses gpu_clock; do not accidentally select a
                // generic cur_freq node if a different driver exposes one.
                String a55Clock = "/sys/kernel/gpu/gpu_clock";
                if (RootFile.INSTANCE.fileExists(a55Clock)) {
                    GPU_FREQ_CMD = "cat " + a55Clock;
                    GPU_FREQ_IS_A55_CLOCK = true;
                } else {
                    GPU_FREQ_CMD = "";
                }
            } else {
                String path1 = getGpuParamsDir() + "/cur_freq"; // 骁龙
                String path2 = "/sys/kernel/gpu/gpu_clock";
                String path3 = "/sys/kernel/debug/ged/hal/current_freqency"; // 天玑820
                String path4 = "/sys/kernel/ged/hal/current_freqency"; // 天玑1200
                if (RootFile.INSTANCE.fileExists(path1)) {
                    GPU_FREQ_CMD = "cat " + path1;
                } else if (RootFile.INSTANCE.fileExists(path2)) {
                    GPU_FREQ_CMD = "cat " + path2;
                } else if (RootFile.INSTANCE.fileExists(path3)) {
                    // 天玑820
                    GPU_FREQ_CMD = "echo $((`cat /sys/kernel/debug/ged/hal/current_freqency | cut -f2 -d ' '` / 1000))";
                } else if (RootFile.INSTANCE.fileExists(path4)) {
                    // 天玑1200
                    GPU_FREQ_CMD = "echo $((`cat /sys/kernel/ged/hal/current_freqency | cut -f2 -d ' '` / 1000))";
                } else {
                    GPU_FREQ_CMD = "";
                }
            }
        }

        if (GPU_FREQ_CMD.isEmpty()) {
            return "";
        } else {
            String freq = KeepShellPublic.INSTANCE.doCmdSync(GPU_FREQ_CMD);
            if (GPU_FREQ_IS_A55_CLOCK) {
                return formatA55GpuFrequencyValue(freq);
            }
            if (freq.length() > 6) {
                return freq.substring(0, freq.length() - 6);
            }
            return freq;
        }
    }

    /**
     * SM-A5560 exposes gpu_clock in the same base unit as gpu_freq_table.
     * Convert only after reading the live table; do not assume kHz/Hz blindly.
     */
    public static String formatA55GpuFrequencyValue(String rawFrequency) {
        try {
            long current = Long.parseLong(rawFrequency.trim());
            long divisor = getA55GpuFrequencyDivisor();
            if (divisor > 0L) {
                return String.valueOf(current / divisor);
            }
        } catch (Exception ignored) {
        }
        // Unknown or unreadable units are shown as unknown instead of a false MHz value.
        return "?";
    }

    private static synchronized long getA55GpuFrequencyDivisor() {
        if (A55_GPU_FREQ_DIVISOR > 0L) {
            return A55_GPU_FREQ_DIVISOR;
        }
        String table = KeepShellPublic.INSTANCE.doCmdSync("cat '/sys/kernel/gpu/gpu_freq_table'");
        long maxTableValue = 0L;
        for (String value : table.trim().split("\\s+")) {
            try {
                maxTableValue = Math.max(maxTableValue, Long.parseLong(value));
            } catch (NumberFormatException ignored) {
            }
        }
        if (maxTableValue >= 100000000L) {
            A55_GPU_FREQ_DIVISOR = 1000000L;
        } else if (maxTableValue >= 100000L) {
            A55_GPU_FREQ_DIVISOR = 1000L;
        } else if (maxTableValue >= 1000L) {
            A55_GPU_FREQ_DIVISOR = 1L;
        }
        return A55_GPU_FREQ_DIVISOR;
    }

    public static int getGpuLoad() {
        // Xclipse exposes an explicit utilization interface under its sgpu
        // devfreq device. Accept only a declared source and a 0..100 result.
        // gpu_busy is a separate counter and is deliberately not parsed here.
        if (isSamsungA55Model()) {
            String base = "/sys/class/devfreq/10e00000.sgpu/interface/";
            String available = KeepShellPublic.INSTANCE.doCmdSync(
                    "cat '" + base + "available_utilization_sources'").trim();
            String source = KeepShellPublic.INSTANCE.doCmdSync(
                    "cat '" + base + "utilization_source'").trim();
            if (available.isEmpty() || source.isEmpty() ||
                    !java.util.Arrays.asList(available.split("\\s+")).contains(source) ||
                    !(source.equals("jiffies") || source.equals("hw_counter"))) {
                // random/swing/fake_hw_counter are test sources, not live load telemetry.
                return -1;
            }
            String raw = KeepShellPublic.INSTANCE.doCmdSync(
                    "cat '" + base + "current_utilization'").trim();
            try {
                int value = Integer.parseInt(raw);
                return value >= 0 && value <= 100 ? value : -1;
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        if (GPU_LOAD_PATH == null) {
            String[] paths = new String[]{
                    // 旧骁龙
                    "/sys/kernel/gpu/gpu_busy",
                    // 骁龙
                    "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load",
                    "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
                    "/sys/class/kgsl/kgsl-3d0/gpuload",

                    "/sys/class/devfreq/gpufreq/mali_ondemand/utilisation", // 麒麟
                    "/sys/kernel/debug/ged/hal/gpu_utilization", // 天玑820（cat /sys/kernel/debug/ged/hal/gpu_utilization | cut -f1 -d ' '）
                    "/sys/kernel/ged/hal/gpu_utilization", // 天玑1100 1200（cat /sys/kernel/ged/hal/gpu_utilization | cut -f1 -d ' '）
                    "/sys/module/ged/parameters/gpu_loading" // 天玑820 数值比较好看，但是值经常为0，莫名其妙
            };
            GPU_LOAD_PATH = "";
            for (String path : paths) {
                if (RootFile.INSTANCE.fileExists(path)) {
                    GPU_LOAD_PATH = path;
                    break;
                }
            }
        }

        if (GPU_LOAD_PATH.equals("")) {
            return -1;
        } else {
            String load = KernelProrp.INSTANCE.getProp(GPU_LOAD_PATH);
            try {
                return Integer.parseInt(load.replace("%", "").trim().split(" ")[0]);
            } catch (Exception ex) {
                return -1;
            }
        }
    }

    private static String[] splitA55List(String raw) {
        if (raw == null) {
            return new String[]{};
        }
        String cleaned = raw.trim();
        String lower = cleaned.toLowerCase(java.util.Locale.ROOT);
        if (cleaned.isEmpty() || "error".equals(lower) ||
                lower.contains("permission denied") || lower.startsWith("cat:") ||
                lower.startsWith("not found")) {
            return new String[]{};
        }
        return cleaned.split("\\s+");
    }

    public static String[] getAvailableFreqs() {
        if (isSamsungA55Model()) {
            return isA55GPU()
                    ? splitA55List(KeepShellPublic.INSTANCE.doCmdSync("cat '/sys/kernel/gpu/gpu_freq_table'"))
                    : new String[]{};
        }
        String freqs = KernelProrp.INSTANCE.getProp(getGpuParamsDir() + "/available_frequencies");
        return freqs.isEmpty() ? (new String[]{}) : freqs.split("[ ]+");
    }

    // Adreno /sys/class/kgsl/kgsl-3d0/freq_table_mhz
    public static String[] getFreqTableMhz() {
        if (isAdrenoGPU()) {
            String freqs = KernelProrp.INSTANCE.getProp(gpuParamsDirAdreno + "/freq_table_mhz");
            if (!freqs.isEmpty()) {
                return freqs.split("[ ]+");
            }
        }
        return new String[]{};
    }

    /**
     * Exact Samsung SM-A5560 adapter. Existence checks keep other A-series
     * devices from inheriting Xclipse control paths by model-name similarity.
     */
    private static boolean isSamsungA55Model() {
        return "samsung".equalsIgnoreCase(Build.MANUFACTURER) &&
                "SM-A5560".equalsIgnoreCase(Build.MODEL);
    }

    public static boolean isA55GPU() {
        // Do not cache probe results: root authorization and driver nodes can
        // change after startup. A supported GPU backend requires the complete
        // set of nodes consumed by Scene's existing GPU controls and telemetry.
        if (!isSamsungA55Model()) return false;
        String root = "/sys/kernel/gpu/";
        String[] required = new String[] {
                "gpu_freq_table",
                "gpu_available_governor",
                "gpu_governor",
                "gpu_min_clock",
                "gpu_max_clock",
                "gpu_clock"
        };
        for (String node : required) {
            if (!RootFile.INSTANCE.fileExists(root + node)) return false;
        }

        String[] frequencies = splitA55List(
                KeepShellPublic.INSTANCE.doCmdSync("cat '/sys/kernel/gpu/gpu_freq_table'"));
        String[] governors = splitA55List(
                KeepShellPublic.INSTANCE.doCmdSync("cat '/sys/kernel/gpu/gpu_available_governor'"));
        if (frequencies.length == 0 || governors.length == 0) return false;

        // Validate the live control window and selected governor against the
        // driver's own allowlists before exposing Scene's GPU controls.
        String min = KeepShellPublic.INSTANCE.doCmdSync(
                "cat '" + root + "gpu_min_clock'").trim();
        String max = KeepShellPublic.INSTANCE.doCmdSync(
                "cat '" + root + "gpu_max_clock'").trim();
        String current = KeepShellPublic.INSTANCE.doCmdSync(
                "cat '" + root + "gpu_clock'").trim();
        String selectedGovernor = KeepShellPublic.INSTANCE.doCmdSync(
                "cat '" + root + "gpu_governor'").trim();
        if (!min.matches("[0-9]{1,12}") || !max.matches("[0-9]{1,12}") ||
                !current.matches("[0-9]{1,12}") ||
                !frequenciesContains(frequencies, min) ||
                !frequenciesContains(frequencies, max) ||
                !governorsContains(governors, selectedGovernor)) return false;
        try {
            if (Long.parseLong(min) >= Long.parseLong(max)) return false;
        } catch (NumberFormatException invalidWindow) {
            return false;
        }
        return true;
    }

    private static boolean frequenciesContains(String[] values, String target) {
        for (String value : values) if (target.equals(value)) return true;
        return false;
    }

    private static boolean governorsContains(String[] values, String target) {
        for (String value : values) if (target.equals(value)) return true;
        return false;
    }

    public static boolean supported() {
        if (isSamsungA55Model()) {
            // Never fall back to the Adreno/Mali controls on the Xclipse target.
            return isA55GPU();
        }
        return isAdrenoGPU() || isMaliGPU();
    }

    public static boolean isAdrenoGPU() {
        if (isSamsungA55Model()) {
            return false;
        }
        if ($isAdrenoGPU == null) {
            $isAdrenoGPU = new File(gpuParamsDirAdreno).exists() || RootFile.INSTANCE.dirExists(gpuParamsDirAdreno);
        }
        return $isAdrenoGPU;
    }

    private static boolean isMaliGPU() {
        if (isSamsungA55Model()) {
            return false;
        }
        if ($isMaliGPU == null) {
            $isMaliGPU = new File(gpuParamsDirMali).exists() || RootFile.INSTANCE.dirExists(gpuParamsDirMali);
        }
        return $isMaliGPU;
    }

    private static String getGpuParamsDir() {
        if (gpuParamsDir == null) {
            if (isSamsungA55Model()) {
                // Fixed candidate directory; capability is checked separately and live.
                gpuParamsDir = "/sys/kernel/gpu";
            } else if (isAdrenoGPU()) {
                gpuParamsDir = gpuParamsDirAdreno + "/devfreq";
            } else if (isMaliGPU()) {
                gpuParamsDir = gpuParamsDirMali;
            } else {
                gpuParamsDir = "";
            }
        }
        return gpuParamsDir;
    }

    public static String[] getGovernors() {
        if (isSamsungA55Model()) {
            return isA55GPU()
                    ? splitA55List(KeepShellPublic.INSTANCE.doCmdSync("cat '/sys/kernel/gpu/gpu_available_governor'"))
                    : new String[]{};
        }
        String g = KernelProrp.INSTANCE.getProp(getGpuParamsDir() + "/available_governors");
        return g.isEmpty() ? (new String[]{}) : g.split("[ ]+");
    }

    public static String getMinFreq() {
        if (isSamsungA55Model()) {
            return isA55GPU() ? KeepShellPublic.INSTANCE.doCmdSync("cat '/sys/kernel/gpu/gpu_min_clock'") : "";
        }
        return KernelProrp.INSTANCE.getProp(getGpuParamsDir() + "/min_freq");
    }

    public static void setMinFreq(String value) {
        if (isSamsungA55Model()) {
            if (isA55GPU()) setA55MinFreq(value);
            return;
        }
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 " + getGpuParamsDir() + "/min_freq;");
        commands.add("echo " + value + " > " + getGpuParamsDir() + "/min_freq;");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public static String getMaxFreq() {
        if (isSamsungA55Model()) {
            return isA55GPU() ? KeepShellPublic.INSTANCE.doCmdSync("cat '/sys/kernel/gpu/gpu_max_clock'") : "";
        }
        return KernelProrp.INSTANCE.getProp(getGpuParamsDir() + "/max_freq");
    }

    public static void setMaxFreq(String value) {
        if (isSamsungA55Model()) {
            if (isA55GPU()) setA55MaxFreq(value);
            return;
        }
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 " + getGpuParamsDir() + "/max_freq;");
        commands.add("echo " + value + " > " + getGpuParamsDir() + "/max_freq;");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public static String getGovernor() {
        if (isSamsungA55Model()) {
            return isA55GPU() ? KeepShellPublic.INSTANCE.doCmdSync("cat '/sys/kernel/gpu/gpu_governor'") : "";
        }
        return KernelProrp.INSTANCE.getProp(getGpuParamsDir() + "/governor");
    }

    public static void setGovernor(String value) {
        if (isSamsungA55Model()) {
            if (isA55GPU()) setA55Governor(value);
            return;
        }
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 " + getGpuParamsDir() + "/governor;");
        commands.add("echo " + value + " > " + getGpuParamsDir() + "/governor;");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    private static String getA55GpuNodePath(String nodeName) {
        if ("gpu_min_clock".equals(nodeName)) return "/sys/kernel/gpu/gpu_min_clock";
        if ("gpu_max_clock".equals(nodeName)) return "/sys/kernel/gpu/gpu_max_clock";
        if ("gpu_governor".equals(nodeName)) return "/sys/kernel/gpu/gpu_governor";
        return null;
    }

    public static boolean isA55NodeWritable(String nodeName) {
        String path = getA55GpuNodePath(nodeName);
        if (!isA55GPU() || path == null) return false;
        String check = KeepShellPublic.INSTANCE.doCmdSync(
                "if [ -e '" + path + "' ] && [ -w '" + path + "' ]; then echo __WRITABLE__; else echo __READ_ONLY__; fi"
        );
        return check.contains("__WRITABLE__");
    }

    private static boolean isValidA55Frequency(String value) {
        if (value == null || !value.matches("[0-9]{1,12}")) return false;
        for (String allowed : getAvailableFreqs()) {
            if (value.equals(allowed)) return true;
        }
        return false;
    }

    private static boolean writeA55NodeVerified(String nodeName, String value) {
        String path = getA55GpuNodePath(nodeName);
        if (!isA55GPU() || path == null || value == null) return false;
        if (!isA55NodeWritable(nodeName)) return false;

        // The pure safety builder rechecks the live GPU table, opposing limit,
        // writable node, snapshot, read-back and rollback at execution time.
        String command = A55PolicySafety.buildGpuWriteCommand(nodeName, value);
        if (command == null || command.isEmpty()) return false;

        String result = KeepShellPublic.INSTANCE.doCmdSync(command);
        if (result == null || !result.contains("A55_GPU_WRITE_OK")) {
            android.util.Log.w("Scene4-A55", "GPU write not confirmed: " + nodeName);
            return false;
        }
        return true;
    }

    public static boolean setA55MinFreq(String value) {
        if (!isValidA55Frequency(value)) return false;
        try {
            long requested = Long.parseLong(value);
            long currentMax = Long.parseLong(getMaxFreq().trim());
            if (requested >= currentMax) return false;
        } catch (Exception ex) {
            return false;
        }
        return writeA55NodeVerified("gpu_min_clock", value);
    }

    public static boolean setA55MaxFreq(String value) {
        if (!isValidA55Frequency(value)) return false;
        try {
            long requested = Long.parseLong(value);
            long currentMin = Long.parseLong(getMinFreq().trim());
            if (requested <= currentMin) return false;
        } catch (Exception ex) {
            return false;
        }
        return writeA55NodeVerified("gpu_max_clock", value);
    }

    public static boolean setA55Governor(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{1,40}")) return false;
        boolean allowed = false;
        for (String governor : getGovernors()) {
            if (value.equals(governor)) {
                allowed = true;
                break;
            }
        }
        if (!allowed) return false;
        return writeA55NodeVerified("gpu_governor", value);
    }

    // #region Adreno GPU Power Level
    public static String getAdrenoGPUMinPowerLevel() {
        return isSamsungA55Model() ? "" :
                KernelProrp.INSTANCE.getProp("/sys/class/kgsl/kgsl-3d0/min_pwrlevel");
    }

    public static void setAdrenoGPUMinPowerLevel(String value) {
        if (isSamsungA55Model()) return;
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 /sys/class/kgsl/kgsl-3d0/min_pwrlevel;");
        commands.add("echo " + value + " > /sys/class/kgsl/kgsl-3d0/min_pwrlevel;");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public static String getAdrenoGPUMaxPowerLevel() {
        return isSamsungA55Model() ? "" :
                KernelProrp.INSTANCE.getProp("/sys/class/kgsl/kgsl-3d0/max_pwrlevel");
    }

    public static void setAdrenoGPUMaxPowerLevel(String value) {
        if (isSamsungA55Model()) return;
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 /sys/class/kgsl/kgsl-3d0/max_pwrlevel;");
        commands.add("echo " + value + " > /sys/class/kgsl/kgsl-3d0/max_pwrlevel;");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public static String getAdrenoGPUDefaultPowerLevel() {
        return isSamsungA55Model() ? "" :
                KernelProrp.INSTANCE.getProp("/sys/class/kgsl/kgsl-3d0/default_pwrlevel");
    }

    public static void setAdrenoGPUDefaultPowerLevel(String value) {
        if (isSamsungA55Model()) return;
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 /sys/class/kgsl/kgsl-3d0/default_pwrlevel;");
        commands.add("echo " + value + " > /sys/class/kgsl/kgsl-3d0/default_pwrlevel;");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public static String[] getAdrenoGPUPowerLevels() {
        if (isSamsungA55Model()) return new String[]{};
        String leves = KernelProrp.INSTANCE.getProp("/sys/class/kgsl/kgsl-3d0/num_pwrlevels");
        try {
            int max = Integer.parseInt(leves);
            ArrayList<String> arr = new ArrayList<>();
            for (int i = 0; i < max; i++) {
                arr.add("" + i);
            }
            return arr.toArray(new String[0]);
        } catch (Exception ignored) {
        }
        return new String[]{};
    }
    // #endregion Adreno GPU Power Level

    public static ArrayList<String> buildSetAdrenoGPUParams(CpuStatus cpuState) {
        ArrayList<String> commands = new ArrayList<>();
        if (isSamsungA55Model()) {
            // Do not replay legacy Adreno/Mali profile values to Exynos sysfs paths.
            // SM-A5560 GPU tuning is exposed only through the validated manual setters.
            return commands;
        }
        // governor
        if (!cpuState.adrenoGovernor.equals("")) {
            commands.add("chmod 0664 " + getGpuParamsDir() + "/governor;");
            commands.add("echo " + cpuState.adrenoGovernor + " > " + getGpuParamsDir() + "/governor;");
        }
        // min feq
        if (!cpuState.adrenoMinFreq.equals("")) {
            commands.add("chmod 0664 " + getGpuParamsDir() + "/min_freq;");
            commands.add("echo " + cpuState.adrenoMinFreq + " > " + getGpuParamsDir() + "/min_freq;");
        }
        // max freq
        if (!cpuState.adrenoMaxFreq.equals("")) {
            commands.add("chmod 0664 " + getGpuParamsDir() + "/max_freq;");
            commands.add("echo " + cpuState.adrenoMaxFreq + " > " + getGpuParamsDir() + "/max_freq;");
        }

        // min power level
        if (!cpuState.adrenoMinPL.equals("")) {
            commands.add("chmod 0664 /sys/class/kgsl/kgsl-3d0/min_pwrlevel;");
            commands.add("echo " + cpuState.adrenoMinPL + " > /sys/class/kgsl/kgsl-3d0/min_pwrlevel;");
        }
        // max power level
        if (!cpuState.adrenoMaxPL.equals("")) {
            commands.add("chmod 0664 /sys/class/kgsl/kgsl-3d0/max_pwrlevel;");
            commands.add("echo " + cpuState.adrenoMaxPL + " > /sys/class/kgsl/kgsl-3d0/max_pwrlevel;");
        }
        // default power level
        if (!cpuState.adrenoDefaultPL.equals("")) {
            commands.add("chmod 0664 /sys/class/kgsl/kgsl-3d0/default_pwrlevel;");
            commands.add("echo " + cpuState.adrenoDefaultPL + " > /sys/class/kgsl/kgsl-3d0/default_pwrlevel;");
        }
        return commands;
    }
}