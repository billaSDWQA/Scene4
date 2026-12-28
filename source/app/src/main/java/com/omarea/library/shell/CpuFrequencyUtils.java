package com.omarea.library.shell;

import com.omarea.common.shell.KeepShellPublic;
import com.omarea.library.hardware.A55PolicySafety;
import com.omarea.common.shell.KernelProrp;
import com.omarea.model.CpuClusterStatus;
import com.omarea.model.CpuStatus;
import com.omarea.vtools.SceneJNI;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;

public class CpuFrequencyUtils {
    private static String platform;
    private final String cpu_dir = "/sys/devices/system/cpu/cpu0/";
    private final String cpufreq_sys_dir = "/sys/devices/system/cpu/cpu0/cpufreq/";
    private final String scaling_min_freq = cpufreq_sys_dir + "scaling_min_freq";
    private final String scaling_cur_freq = cpufreq_sys_dir + "scaling_cur_freq";
    // private  final  String scaling_cur_freq = cpufreq_sys_dir + "cpuinfo_cur_freq";
    private final String scaling_max_freq = cpufreq_sys_dir + "scaling_max_freq";
    private final String scaling_governor = cpufreq_sys_dir + "scaling_governor";
    private final Object cpuClusterInfoLoading = true;
    private ArrayList<String[]> cpuClusterInfo;
    private SceneJNI JNI = new SceneJNI();
    private int coreCount = -1;

    private boolean isSamsungA55Device() {
        return "samsung".equalsIgnoreCase(android.os.Build.MANUFACTURER)
                && "SM-A5560".equalsIgnoreCase(android.os.Build.MODEL);
    }

    /** A55 policy-based route; never emits Qualcomm msm_performance/HMP writes. */
    private ArrayList<String> buildA55PolicyShell(CpuStatus cpuStatus) {
        ArrayList<String> commands = new ArrayList<>();
        if (cpuStatus == null || cpuStatus.cpuClusterStatuses == null) return commands;

        ArrayList<String[]> discoveredClusters = getClusterInfo();
        if (discoveredClusters.isEmpty() ||
                cpuStatus.cpuClusterStatuses.size() != discoveredClusters.size()) {
            android.util.Log.w("Scene4-A55",
                    "CPU profile skipped: saved cluster count does not match live policy inventory");
            return commands;
        }

        int count = discoveredClusters.size();
        ArrayList<String> policyPaths = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (cpuStatus.cpuClusterStatuses.get(i) == null) {
                android.util.Log.w("Scene4-A55",
                        "CPU profile skipped: a cluster entry is missing");
                return commands;
            }
            String policy = getA55PolicyPath(i);
            if (policy.isEmpty()) {
                android.util.Log.w("Scene4-A55",
                        "CPU profile skipped: a live cluster has no unique policy mapping");
                return commands;
            }
            policyPaths.add(policy);
        }

        // Preflight every requested value for every policy before emitting
        // any command. A malformed or unsupported saved profile must not
        // silently apply only the subset that happened to validate.
        for (int i = 0; i < count; i++) {
            CpuClusterStatus config = cpuStatus.cpuClusterStatuses.get(i);
            String policy = policyPaths.get(i);
            String governor = config.governor == null ? "" : config.governor.trim();
            if (!governor.isEmpty()) {
                String available = KernelProrp.INSTANCE.getProp(
                        policy + "/scaling_available_governors").trim();
                if (!A55PolicySafety.isValidGovernor(governor) ||
                        !A55PolicySafety.isAllowedValue(governor, available)) {
                    android.util.Log.w("Scene4-A55",
                            "CPU profile skipped: requested governor is invalid or unsupported");
                    return new ArrayList<>();
                }
            }

            String requestedMin = config.min_freq == null ? "" : config.min_freq.trim();
            String requestedMax = config.max_freq == null ? "" : config.max_freq.trim();
            String currentMin = KernelProrp.INSTANCE.getProp(
                    policy + "/scaling_min_freq").trim();
            String currentMax = KernelProrp.INSTANCE.getProp(
                    policy + "/scaling_max_freq").trim();
            long oldMin;
            long oldMax;
            try {
                oldMin = Long.parseLong(currentMin);
                oldMax = Long.parseLong(currentMax);
            } catch (NumberFormatException invalidLiveBounds) {
                if (!requestedMin.isEmpty() || !requestedMax.isEmpty()) {
                    android.util.Log.w("Scene4-A55",
                            "CPU profile skipped: live frequency bounds are unavailable");
                    return new ArrayList<>();
                }
                continue;
            }

            if (!A55PolicySafety.isValidFrequencyWindow(
                    oldMin, oldMax, requestedMin, requestedMax)) {
                android.util.Log.w("Scene4-A55",
                        "CPU profile skipped: requested frequency window is invalid");
                return new ArrayList<>();
            }
            if (!requestedMin.isEmpty() || !requestedMax.isEmpty()) {
                String available = KernelProrp.INSTANCE.getProp(
                        policy + "/scaling_available_frequencies").trim();
                if ((!requestedMin.isEmpty() &&
                        !A55PolicySafety.isAllowedValue(requestedMin, available)) ||
                        (!requestedMax.isEmpty() &&
                        !A55PolicySafety.isAllowedValue(requestedMax, available))) {
                    android.util.Log.w("Scene4-A55",
                            "CPU profile skipped: requested frequency is not in the live allowlist");
                    return new ArrayList<>();
                }
            }
        }

        // All profile values passed preflight. Generate only validated writes;
        // each command still rechecks node state, allowlist and bounds at use.
        for (int i = 0; i < count; i++) {
            CpuClusterStatus config = cpuStatus.cpuClusterStatuses.get(i);
            String policy = policyPaths.get(i);
            String governor = config.governor == null ? "" : config.governor.trim();
            if (!governor.isEmpty()) {
                addA55PolicyCommand(commands, policy, "scaling_governor",
                        governor, "scaling_available_governors");
            }

            String currentMin = KernelProrp.INSTANCE.getProp(
                    policy + "/scaling_min_freq").trim();
            String currentMax = KernelProrp.INSTANCE.getProp(
                    policy + "/scaling_max_freq").trim();
            try {
                String requestedMin = config.min_freq == null ? "" : config.min_freq.trim();
                String requestedMax = config.max_freq == null ? "" : config.max_freq.trim();
                String[] plan = A55PolicySafety.planFrequencyWrites(
                        Long.parseLong(currentMin), Long.parseLong(currentMax),
                        requestedMin, requestedMax);
                for (String operation : plan) {
                    int separator = operation.indexOf('=');
                    if (separator <= 0 || separator == operation.length() - 1) continue;
                    String node = operation.substring(0, separator);
                    String value = operation.substring(separator + 1);
                    addA55PolicyCommand(commands, policy, node, value,
                            "scaling_available_frequencies");
                }
            } catch (NumberFormatException ignored) {
                // Preflight already rejected this case when a write was requested.
            }
        }
        return commands;
    }

    /**
     * Verify every requested A55 CPU profile value from live policy nodes.
     * Empty profile fields are intentionally left unchanged.
     */
    public boolean verifyA55CpuProfile(CpuStatus cpuStatus) {
        if (!isSamsungA55Device()) return true;
        if (cpuStatus == null || cpuStatus.cpuClusterStatuses == null) return false;
        if (cpuStatus.cpuClusterStatuses.isEmpty()) return true;
        ArrayList<String[]> clusters = getClusterInfo();
        if (clusters.isEmpty() || cpuStatus.cpuClusterStatuses.size() != clusters.size()) return false;

        for (int i = 0; i < clusters.size(); i++) {
            CpuClusterStatus config = cpuStatus.cpuClusterStatuses.get(i);
            String policy = getA55PolicyPath(i);
            if (config == null || policy.isEmpty()) return false;

            String requestedMin = config.min_freq == null ? "" : config.min_freq.trim();
            String requestedMax = config.max_freq == null ? "" : config.max_freq.trim();
            String requestedGovernor = config.governor == null ? "" : config.governor.trim();
            if (!requestedMin.isEmpty() &&
                    !requestedMin.equals(readA55PolicyValue(i, "scaling_min_freq"))) return false;
            if (!requestedMax.isEmpty() &&
                    !requestedMax.equals(readA55PolicyValue(i, "scaling_max_freq"))) return false;
            if (!requestedGovernor.isEmpty() &&
                    !requestedGovernor.equals(readA55PolicyValue(i, "scaling_governor"))) return false;
        }
        return true;
    }

    private void addA55PolicyCommand(ArrayList<String> commands, String policy,
                                     String node, String value, String allowNode) {
        String command = buildA55PolicyWrite(policy, node, value, allowNode);
        if (command != null && !command.isEmpty()) {
            commands.add(command);
        }
    }

    /**
     * All values and paths pass through the pure Java 7 validator. The emitted
     * shell command repeats allowlist and current-bound checks before writing.
     */
    private String buildA55PolicyWrite(String policy, String node, String value, String allowNode) {
        return A55PolicySafety.buildCpuWriteCommand(policy, node, value, allowNode);
    }

    private File[] getA55PolicyDirectories() {
        File root = new File("/sys/devices/system/cpu/cpufreq");
        File[] policies = root.listFiles(new java.io.FilenameFilter() {
            @Override
            public boolean accept(File dir, String name) {
                return name.matches("policy[0-9]{1,3}") && new File(dir, name).isDirectory();
            }
        });
        if (policies != null) {
            java.util.Arrays.sort(policies, new java.util.Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    int left = Integer.parseInt(a.getName().substring(6));
                    int right = Integer.parseInt(b.getName().substring(6));
                    return left < right ? -1 : (left == right ? 0 : 1);
                }
            });
        }
        return policies == null ? new File[0] : policies;
    }

    /**
     * Match Scene's cluster index to the policy by related_cpus, not by assuming
     * that policyN ordering always equals the UI cluster ordering.
     */
    private String getA55PolicyPath(Integer cluster) {
        if (cluster == null || cluster < 0) return "";
        ArrayList<String[]> clusters = getClusterInfo();
        if (cluster >= clusters.size()) return "";
        HashSet<String> expected = new HashSet<>(Arrays.asList(clusters.get(cluster)));
        String matchedPolicy = "";
        for (File policy : getA55PolicyDirectories()) {
            String related = KernelProrp.INSTANCE.getProp(
                    policy.getAbsolutePath() + "/related_cpus").trim();
            String[] normalized = A55PolicySafety.parseCpuList(related);
            if (normalized.length == 0) continue;
            HashSet<String> actual = new HashSet<>(Arrays.asList(normalized));
            if (expected.equals(actual)) {
                // Duplicate policy mappings are ambiguous; never select the first.
                if (!matchedPolicy.isEmpty()) return "";
                matchedPolicy = policy.getAbsolutePath();
            }
        }
        return matchedPolicy;
    }

    private String readA55PolicyValue(Integer cluster, String node) {
        String policy = getA55PolicyPath(cluster);
        if (policy.isEmpty()) return "";
        String value = KernelProrp.INSTANCE.getProp(policy + "/" + node).trim();
        String lower = value.toLowerCase(Locale.ROOT);
        if ("error".equals(lower) || lower.contains("permission denied") ||
                lower.startsWith("cat:") || lower.startsWith("not found")) {
            return "";
        }
        return value;
    }

    private String[] splitA55Tokens(String raw, boolean numeric) {
        if (raw == null) return new String[]{};
        String value = raw.trim();
        if (value.isEmpty()) return new String[]{};
        String[] tokens = value.split("\\s+");
        ArrayList<String> valid = new ArrayList<>();
        for (String token : tokens) {
            if (numeric ? A55PolicySafety.isValidFrequency(token)
                    : A55PolicySafety.isValidGovernor(token)) {
                valid.add(token);
            }
        }
        return valid.toArray(new String[valid.size()]);
    }

    private Integer findA55ClusterForCore(String core) {
        if (core == null) return null;
        String coreId = core.startsWith("cpu") ? core.substring(3) : core;
        if (!coreId.matches("[0-9]+")) return null;
        ArrayList<String[]> clusters = getClusterInfo();
        for (int i = 0; i < clusters.size(); i++) {
            for (String id : clusters.get(i)) {
                if (coreId.equals(id)) return i;
            }
        }
        return null;
    }

    private void writeA55PolicyValue(Integer cluster, String node, String value, boolean frequency) {
        String policy = getA55PolicyPath(cluster);
        if (policy.isEmpty() || value == null) return;
        if (frequency ? !A55PolicySafety.isValidFrequency(value)
                : !A55PolicySafety.isValidGovernor(value)) return;
        String allowNode = frequency ? "scaling_available_frequencies" : "scaling_available_governors";
        String command = buildA55PolicyWrite(policy, node, value, allowNode);
        String result = KeepShellPublic.INSTANCE.doCmdSync(command);
        // The shell command itself performs read-back and rollback. Keep the
        // result available to the caller's shell/logging layer without retries.
        if (result == null || !result.contains("A55_WRITE_OK")) {
            android.util.Log.w("Scene4-A55", "CPU policy write not confirmed: " + node);
        }
    }

    private boolean isMTK() {
        if (platform == null) {
            platform = new PlatformUtils().getCPUName();
        }
        return platform.startsWith("mt");
    }

    private String getCpuFreqValue(String path) {
        long freqValue = JNI.getKernelPropLong(path);
        if (freqValue > -1) {
            return "" + freqValue;
        }
        return "";
    }

    public String[] getAvailableFrequencies(Integer cluster) {
        if (isSamsungA55Device()) {
            return splitA55Tokens(readA55PolicyValue(cluster, "scaling_available_frequencies"), true);
        }
        if (cluster >= getClusterInfo().size()) {
            return new String[]{};
        }
        String cpu = "cpu" + getClusterInfo().get(cluster)[0];
        String[] frequencies;
        String scaling_available_freq = cpufreq_sys_dir + "scaling_available_frequencies";
        if (new File(scaling_available_freq.replace("cpu0", cpu)).exists()) {
            frequencies = KernelProrp.INSTANCE.getProp(scaling_available_freq.replace("cpu0", cpu)).split("[ ]+");
            return frequencies;
        } else if (new File("/sys/devices/system/cpu/cpufreq/mp-cpufreq/cluster" + cluster + "_freq_table").exists()) {
            frequencies = KernelProrp.INSTANCE.getProp("/sys/devices/system/cpu/cpufreq/mp-cpufreq/cluster" + cluster + "_freq_table")
                    .split("[ ]+");
            return frequencies;
        } else {
            return new String[]{};
        }
    }

    public String getCurrentMaxFrequency(Integer cluster) {
        if (isSamsungA55Device()) return readA55PolicyValue(cluster, "scaling_max_freq");
        if (cluster >= getClusterInfo().size()) {
            return "";
        }
        String cpu = "cpu" + getClusterInfo().get(cluster)[0];
        return KernelProrp.INSTANCE.getProp(scaling_max_freq.replace("cpu0", cpu));
    }

    public String getCurrentMaxFrequency(String core) {
        if (isSamsungA55Device()) {
            Integer cluster = findA55ClusterForCore(core);
            return cluster == null ? "" : readA55PolicyValue(cluster, "scaling_max_freq");
        }
        return KernelProrp.INSTANCE.getProp(scaling_max_freq.replace("cpu0", core));
    }

    public String getCurrentFrequency(Integer cluster) {
        if (isSamsungA55Device()) return readA55PolicyValue(cluster, "scaling_cur_freq");
        if (cluster >= getClusterInfo().size()) {
            return "";
        }

        String cpu = "cpu" + getClusterInfo().get(cluster)[0];
        return getCpuFreqValue(scaling_cur_freq.replace("cpu0", cpu));
    }

    public String getCurrentFrequency(String cpu) {
        if (isSamsungA55Device()) {
            Integer cluster = findA55ClusterForCore(cpu);
            return cluster == null ? "" : readA55PolicyValue(cluster, "scaling_cur_freq");
        }
        return getCpuFreqValue(scaling_cur_freq.replace("cpu0", cpu));
    }

    public String getCurrentMinFrequency(Integer cluster) {
        if (isSamsungA55Device()) return readA55PolicyValue(cluster, "scaling_min_freq");
        if (cluster >= getClusterInfo().size()) {
            return "";
        }
        String cpu = "cpu" + getClusterInfo().get(cluster)[0];
        return KernelProrp.INSTANCE.getProp(scaling_min_freq.replace("cpu0", cpu));
    }

    public String getCurrentMinFrequency(String core) {
        if (isSamsungA55Device()) {
            Integer cluster = findA55ClusterForCore(core);
            return cluster == null ? "" : readA55PolicyValue(cluster, "scaling_min_freq");
        }
        return KernelProrp.INSTANCE.getProp(scaling_min_freq.replace("cpu0", core));
    }

    public String[] getAvailableGovernors(Integer cluster) {
        if (isSamsungA55Device()) {
            return splitA55Tokens(readA55PolicyValue(cluster, "scaling_available_governors"), false);
        }
        if (cluster >= getClusterInfo().size()) {
            return new String[]{};
        }
        String cpu = "cpu" + getClusterInfo().get(cluster)[0];
        String scaling_available_governors = cpufreq_sys_dir + "scaling_available_governors";
        return KernelProrp.INSTANCE.getProp(scaling_available_governors.replace("cpu0", cpu)).split("[ ]+");
    }

    public String getCurrentScalingGovernor(Integer cluster) {
        if (isSamsungA55Device()) return readA55PolicyValue(cluster, "scaling_governor");
        if (cluster >= getClusterInfo().size()) {
            return "";
        }
        String cpu = "cpu" + getClusterInfo().get(cluster)[0];
        return KernelProrp.INSTANCE.getProp(scaling_governor.replace("cpu0", cpu));
    }

    private String getCurrentScalingGovernor(String core) {
        if (isSamsungA55Device()) {
            Integer cluster = findA55ClusterForCore(core);
            return cluster == null ? "" : readA55PolicyValue(cluster, "scaling_governor");
        }
        return KernelProrp.INSTANCE.getProp(scaling_governor.replace("cpu0", core));
    }

    public HashMap<String, String> getCurrentScalingGovernorParams(Integer cluster) {
        if (isSamsungA55Device()) return null;
        if (cluster >= getClusterInfo().size()) {
            return null;
        }
        String cpu = "cpu" + getClusterInfo().get(cluster)[0];
        String governor = getCurrentScalingGovernor(cpu);
        return new FileValueMap().mapFileValue(cpu_dir.replace("cpu0", cpu) + "cpufreq/" + governor);
    }

    public HashMap<String, String> getCoregGovernorParams(Integer cluster) {
        if (isSamsungA55Device()) return null;
        String cpu = "cpu" + cluster;
        String governor = getCurrentScalingGovernor(cpu);
        return new FileValueMap().mapFileValue(cpu_dir.replace("cpu0", cpu) + "cpufreq/" + governor);
    }

    public void setMinFrequency(String minFrequency, Integer cluster) {
        if (isSamsungA55Device()) {
            writeA55PolicyValue(cluster, "scaling_min_freq", minFrequency, true);
            return;
        }
        if (cluster >= getClusterInfo().size()) {
            return;
        }

        if (isMTK()) {
            String stringBuilder = "echo " + cluster +
                    " " +
                    minFrequency +
                    " > /proc/ppm/policy/hard_userlimit_min_cpu_freq";
            KeepShellPublic.INSTANCE.doCmdSync(stringBuilder);
        } else {
            String[] cores = getClusterInfo().get(cluster);
            ArrayList<String> commands = new ArrayList<>();
            if (minFrequency != null) {
                for (String core : cores) {
                    commands.add("chmod 0664 " + scaling_min_freq.replace("cpu0", "cpu" + core));
                    commands.add("echo " + minFrequency + " > " + scaling_min_freq.replace("cpu0", "cpu" + core));
                }
                KeepShellPublic.INSTANCE.doCmdSync(commands);
            }
        }
    }

    /*
    public String getInputBoosterFreq() {
        return KernelProrp.INSTANCE.getProp("/sys/module/cpu_boost/parameters/input_boost_freq");
    }

    public void setInputBoosterFreq(String freqs) {
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0755 /sys/module/cpu_boost/parameters/input_boost_freq");
        commands.add("echo " + freqs + " > /sys/module/cpu_boost/parameters/input_boost_freq");

        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public String getInputBoosterTime() {
        return KernelProrp.INSTANCE.getProp("/sys/module/cpu_boost/parameters/input_boost_ms");
    }

    public void setInputBoosterTime(String time) {
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0755 /sys/module/cpu_boost/parameters/input_boost_ms");
        commands.add("echo " + time + " > /sys/module/cpu_boost/parameters/input_boost_ms");

        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }
    */

    public void setMaxFrequency(String maxFrequency, Integer cluster) {
        if (isSamsungA55Device()) {
            writeA55PolicyValue(cluster, "scaling_max_freq", maxFrequency, true);
            return;
        }
        if (cluster >= getClusterInfo().size()) {
            return;
        }

        if (isMTK()) {
            String stringBuilder = "echo " + cluster +
                    " " +
                    maxFrequency +
                    " > /proc/ppm/policy/hard_userlimit_max_cpu_freq";
            KeepShellPublic.INSTANCE.doCmdSync(stringBuilder);
        } else {
            String[] cores = getClusterInfo().get(cluster);
            ArrayList<String> commands = new ArrayList<>();
            if (maxFrequency != null) {
                commands.add("chmod 0664 /sys/module/msm_performance/parameters/cpu_max_freq");
                StringBuilder stringBuilder = new StringBuilder();
                for (String core : cores) {
                    commands.add("chmod 0664 " + scaling_max_freq.replace("cpu0", "cpu" + core));
                    commands.add("echo " + maxFrequency + " > " + scaling_max_freq.replace("cpu0", "cpu" + core));
                    stringBuilder.append(core);
                    stringBuilder.append(":");
                    stringBuilder.append(maxFrequency);
                    stringBuilder.append(" ");
                }
                commands.add("echo " + stringBuilder.toString() + "> /sys/module/msm_performance/parameters/cpu_max_freq");
                KeepShellPublic.INSTANCE.doCmdSync(commands);
            }
        }
    }

    public void setGovernor(String governor, Integer cluster) {
        if (isSamsungA55Device()) {
            writeA55PolicyValue(cluster, "scaling_governor", governor, false);
            return;
        }
        if (cluster >= getClusterInfo().size()) {
            return;
        }

        String[] cores = getClusterInfo().get(cluster);
        ArrayList<String> commands = new ArrayList<>();
        if (governor != null) {
            for (String core : cores) {
                commands.add("chmod 0755 " + scaling_governor.replace("cpu0", "cpu" + core));
                commands.add("echo " + governor + " > " + scaling_governor.replace("cpu0", "cpu" + core));
            }
            KeepShellPublic.INSTANCE.doCmdSync(commands);
        }
    }

    /*
    public void setCoresOnlineState(boolean[] coreStates) {
        ArrayList<String> commands = new ArrayList<>();
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }
    */

    private boolean isA55CpuSetGroup(String group) {
        return "system-background".equals(group) || "background".equals(group) ||
                "foreground".equals(group) || "foreground/boost".equals(group) ||
                "top-app".equals(group) || "dex2oat".equals(group);
    }

    /** Return only the original Scene cpuset groups present on this kernel. */
    public ArrayList<String> getA55CpuSetGroups() {
        ArrayList<String> groups = new ArrayList<>();
        if (!isSamsungA55Device()) return groups;
        String[] known = {"system-background", "background", "foreground/boost",
                "foreground", "top-app", "dex2oat"};
        for (String group : known) {
            if (isA55CpuSetGroup(group) &&
                    new File("/dev/cpuset/" + group + "/cpus").isFile()) groups.add(group);
        }
        return groups;
    }

    public String getA55CpuSet(String group) {
        if (!isSamsungA55Device() || !isA55CpuSetGroup(group)) return "";
        String path = "/dev/cpuset/" + group + "/cpus";
        if (!new File(path).exists()) return "";
        String value = KernelProrp.INSTANCE.getProp(path).trim();
        return "error".equalsIgnoreCase(value) ? "" : value;
    }

    /** Write only to known cpuset group paths and verify the kernel read-back. */
    public boolean setA55CpuSet(String group, String requested) {
        if (!isSamsungA55Device() || !isA55CpuSetGroup(group) ||
                !KeepShellPublic.INSTANCE.checkRoot()) return false;
        String path = "/dev/cpuset/" + group + "/cpus";
        if (!new File(path).exists()) return false;
        String[] parsed = A55PolicySafety.parseCpuList(requested);
        if (parsed.length == 0) return false;
        StringBuilder canonical = new StringBuilder();
        for (String id : parsed) {
            int cpu;
            try { cpu = Integer.parseInt(id); } catch (NumberFormatException ex) { return false; }
            if (cpu < 0 || cpu >= 8) return false;
            if (canonical.length() > 0) canonical.append(',');
            canonical.append(cpu);
        }
        String old = getA55CpuSet(group);
        if (old.isEmpty()) return false;
        if (sameA55CpuList(old, canonical.toString())) return true;
        String output = KeepShellPublic.INSTANCE.doCmdSync(
                "p='" + path + "'; [ -w \"$p\" ] || exit 1; " +
                "printf '%s\\n' '" + canonical + "' > \"$p\"");
        boolean verified = output != null && !output.toLowerCase(Locale.ROOT).contains("error") &&
                sameA55CpuList(getA55CpuSet(group), canonical.toString());
        if (!verified) {
            String safeOld = old.replaceAll("[^0-9,\\- ]", "");
            KeepShellPublic.INSTANCE.doCmdSync(
                    "p='" + path + "'; printf '%s\\n' '" + safeOld + "' > \"$p\"");
        }
        return verified;
    }

    private boolean sameA55CpuList(String left, String right) {
        String[] a = A55PolicySafety.parseCpuList(left);
        String[] b = A55PolicySafety.parseCpuList(right);
        return a.length > 0 && Arrays.equals(a, b);
    }

    public boolean isA55CoreOnlineNodeWritable(int coreIndex) {
        if (!isSamsungA55Device() || coreIndex < 0 || coreIndex >= 8) return false;
        String path = "/sys/devices/system/cpu/cpu" + coreIndex + "/online";
        if (!new File(path).exists()) return coreIndex == 0 || coreIndex == 4;
        String result = KeepShellPublic.INSTANCE.doCmdSync(
                "[ -w '" + path + "' ] && echo __A55_WRITABLE__");
        return result != null && result.contains("__A55_WRITABLE__");
    }

    /** Keep CPU0 and CPU4 online and never offline the last CPU in either policy. */
    public boolean setA55CoreOnlineState(int coreIndex, boolean online) {
        if (!isSamsungA55Device() || coreIndex < 0 || coreIndex >= 8 ||
                !KeepShellPublic.INSTANCE.checkRoot()) return false;
        if (coreIndex == 0 || coreIndex == 4) return online && getCoreOnlineState(coreIndex);
        String path = "/sys/devices/system/cpu/cpu" + coreIndex + "/online";
        if (!new File(path).exists() || !isA55CoreOnlineNodeWritable(coreIndex)) return false;
        if (getCoreOnlineState(coreIndex) == online) return true;
        if (!online) {
            int start = coreIndex < 4 ? 0 : 4;
            int end = start + 4;
            int onlineCount = 0;
            for (int cpu = start; cpu < end; cpu++) {
                if (getCoreOnlineState(cpu)) onlineCount++;
            }
            if (onlineCount <= 1) return false;
        }
        boolean oldState = getCoreOnlineState(coreIndex);
        String value = online ? "1" : "0";
        String output = KeepShellPublic.INSTANCE.doCmdSync(
                "p='" + path + "'; [ -w \"$p\" ] || exit 1; " +
                "printf '%s\\n' '" + value + "' > \"$p\"");
        boolean verified = output != null && !output.toLowerCase(Locale.ROOT).contains("error") &&
                getCoreOnlineState(coreIndex) == online;
        if (!verified) {
            KeepShellPublic.INSTANCE.doCmdSync(
                    "p='" + path + "'; printf '%s\\n' '" + (oldState ? "1" : "0") + "' > \"$p\"");
        }
        return verified;
    }

    public boolean getCoreOnlineState(int coreIndex) {
        if (coreIndex < 0 || coreIndex >= 8) return false;
        String path = "/sys/devices/system/cpu/cpu" + coreIndex + "/online";
        // CPU0 and CPU4 are the non-hotpluggable anchor cores on this A55.
        if (isSamsungA55Device() && (coreIndex == 0 || coreIndex == 4) &&
                !new File(path).exists()) return true;
        return "1".equals(KernelProrp.INSTANCE.getProp(path).trim());
    }

    public void setCoreOnlineState(int coreIndex, boolean online) {
        if (isSamsungA55Device()) {
            if (!setA55CoreOnlineState(coreIndex, online)) {
                android.util.Log.w("Scene4-A55", "CPU online state write/read-back failed for cpu" + coreIndex);
            }
            return;
        }
        ArrayList<String> commands = new ArrayList<>();
        if (exynosCpuhotplugSupport() && getExynosHotplug()) {
            commands.add("echo 0 > /sys/devices/system/cpu/cpuhotplug/enabled;");
        }
        commands.add("chmod 0755 /sys/devices/system/cpu/cpu0/online".replace("cpu0", "cpu" + coreIndex));
        commands.add("echo " + (online ? "1" : "0") + " > /sys/devices/system/cpu/cpu0/online".replace("cpu0", "cpu" + coreIndex));
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public int getExynosHmpUP() {
        if (isSamsungA55Device()) return 0;
        String up = KernelProrp.INSTANCE.getProp("/sys/kernel/hmp/up_threshold").trim();
        if (Objects.equals(up, "")) {
            return 0;
        }
        try {
            return Integer.parseInt(up);
        } catch (Exception ex) {
            return 0;
        }
    }

    public void setExynosHmpUP(int up) {
        if (isSamsungA55Device()) return;
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 /sys/kernel/hmp/up_threshold;");
        commands.add("echo " + up + " > /sys/kernel/hmp/up_threshold;");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public int getExynosHmpDown() {
        if (isSamsungA55Device()) return 0;
        String value = KernelProrp.INSTANCE.getProp("/sys/kernel/hmp/down_threshold").trim();
        if (Objects.equals(value, "")) {
            return 0;
        }
        try {
            return Integer.parseInt(value);
        } catch (Exception ex) {
            return 0;
        }
    }

    public void setExynosHmpDown(int down) {
        if (isSamsungA55Device()) return;
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 /sys/kernel/hmp/down_threshold;");
        commands.add("echo " + down + " > /sys/kernel/hmp/down_threshold;");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public boolean getExynosBooster() {
        if (isSamsungA55Device()) return false;
        String value = KernelProrp.INSTANCE.getProp("/sys/kernel/hmp/boost").trim().toLowerCase();
        return Objects.equals(value, "1") || Objects.equals(value, "true") || Objects.equals(value, "enabled");
    }

    public void setExynosBooster(boolean hotplug) {
        if (isSamsungA55Device()) return;
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 /sys/kernel/hmp/boost");
        commands.add("echo " + (hotplug ? 1 : 0) + " > /sys/kernel/hmp/boost");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public boolean getExynosHotplug() {
        if (isSamsungA55Device()) return false;
        String value = KernelProrp.INSTANCE.getProp("/sys/devices/system/cpu/cpuhotplug/enabled").trim().toLowerCase();
        return Objects.equals(value, "1") || Objects.equals(value, "true") || Objects.equals(value, "enabled");
    }

    public void setExynosHotplug(boolean hotplug) {
        if (isSamsungA55Device()) return;
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 /sys/devices/system/cpu/cpuhotplug/enabled;");
        commands.add("echo " + (hotplug ? 1 : 0) + " > /sys/devices/system/cpu/cpuhotplug/enabled;");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public int getCoreCount() {
        if (coreCount > -1) {
            return coreCount;
        }
        int cores = 0;
        while (true) {
            File file = new File(cpu_dir.replace("cpu0", "cpu" + cores));
            if (file.exists()) {
                cores++;
            } else {
                break;
            }
        }
        coreCount = cores;
        return coreCount;
    }

    public ArrayList<String[]> getClusterInfo() {
        if (isSamsungA55Device()) {
            // An empty first probe can mean root/shell access is not ready yet.
            // Never cache an empty topology; allow a later call to rediscover it.
            if (cpuClusterInfo == null || cpuClusterInfo.isEmpty()) {
                File[] policies = getA55PolicyDirectories();
                ArrayList<String[]> discovered = new ArrayList<>();
                HashSet<String> seenCpus = new HashSet<>();
                boolean complete = policies.length > 0;
                for (File policy : policies) {
                    String related = KernelProrp.INSTANCE.getProp(
                            policy.getAbsolutePath() + "/related_cpus").trim();
                    String[] normalized = A55PolicySafety.parseCpuList(related);
                    if (normalized.length == 0) {
                        complete = false;
                        break;
                    }
                    for (String cpu : normalized) {
                        if (!seenCpus.add(cpu)) {
                            // One CPU cannot belong to two distinct policies.
                            complete = false;
                            break;
                        }
                    }
                    if (!complete) break;
                    discovered.add(normalized);
                }
                // Require every online CPU to belong to exactly one discovered
                // policy. Otherwise saved cluster indices remain ambiguous.
                if (complete && discovered.size() == policies.length) {
                    String onlineRaw = KernelProrp.INSTANCE.getProp(
                            "/sys/devices/system/cpu/online").trim();
                    String[] onlineCpus = A55PolicySafety.parseCpuList(onlineRaw);
                    if (onlineCpus.length == 0 ||
                            !seenCpus.containsAll(Arrays.asList(onlineCpus))) {
                        complete = false;
                    }
                }

                // A partial topology could map saved cluster indices to the wrong
                // policy. Cache only a complete, validated policy inventory.
                if (complete && discovered.size() == policies.length) {
                    cpuClusterInfo = discovered;
                } else {
                    return new ArrayList<>();
                }
            }
            return cpuClusterInfo;
        }
        if (cpuClusterInfo != null) {
            return cpuClusterInfo;
        }
        synchronized (this) {
            int cores = 0;
            cpuClusterInfo = new ArrayList<>();
            ArrayList<String> clusters = new ArrayList<>();
            while (true) {
                File file = new File("/sys/devices/system/cpu/cpu0/cpufreq/related_cpus".replace("cpu0", "cpu" + cores));
                if (file.exists()) {
                    String relatedCpus = KernelProrp.INSTANCE.getProp("/sys/devices/system/cpu/cpu0/cpufreq/related_cpus".replace("cpu0", "cpu" + cores)).trim();
                    if (!clusters.contains(relatedCpus) && !relatedCpus.isEmpty()) {
                        clusters.add(relatedCpus);
                    }
                } else {
                    break;
                }
                cores++;
            }
            for (int i = 0; i < clusters.size(); i++) {
                cpuClusterInfo.add(clusters.get(i).split("[ ]+"));
            }
        }
        return cpuClusterInfo;
    }

    /*
    private final String sched_boost = "/proc/sys/kernel/sched_boost";
    public String getSechedBoostState() {
        return KernelProrp.INSTANCE.getProp(sched_boost);
    }

    public void setSechedBoostState(boolean enabled) {
        String val = enabled ? "1" : "0";
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 " + sched_boost);
        commands.add("echo " + val + " > " + sched_boost);
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public String[] toMhz(String... values) {
        String[] frequency = new String[values.length];

        for (int i = 0; i < values.length; i++) {
            try {
                frequency[i] = (Integer.parseInt(values[i].trim()) / 1000) + " Mhz";
            } catch (NumberFormatException nfe) {
                nfe.printStackTrace();
            }
        }
        return frequency;
    }
    */

    // /sys/devices/system/cpu/cpuhotplug
    public boolean exynosCpuhotplugSupport() {
        if (isSamsungA55Device()) return false;
        return new File("/sys/devices/system/cpu/cpuhotplug").exists();
    }

    public boolean exynosHMP() {
        if (isSamsungA55Device()) return false;
        return new File("/sys/kernel/hmp/down_threshold").exists() && new File("/sys/kernel/hmp/up_threshold").exists() && new File("/sys/kernel/hmp/boost").exists();
    }

    public ArrayList<String> buildShell(CpuStatus cpuStatus) {
        // A55 is isolated from legacy CPU, HMP, thermal and cpuset shell paths.
        if (isSamsungA55Device()) {
            return buildA55PolicyShell(cpuStatus);
        }
        ArrayList<String> commands = new ArrayList<>();
        if (cpuStatus != null) {
            // thermal
            commands.addAll(new ThermalControlUtils().buildSetThermalParams(cpuStatus, commands));

            // core online
            if (cpuStatus.coreOnline != null && cpuStatus.coreOnline.size() > 0) {
                if (exynosCpuhotplugSupport() && getExynosHotplug()) {
                    commands.add("echo 0 > /sys/devices/system/cpu/cpuhotplug/enabled;");
                }
                for (int i = 0; i < cpuStatus.coreOnline.size(); i++) {
                    commands.add("chmod 0755 /sys/devices/system/cpu/cpu0/online".replace("cpu0", "cpu" + i));
                    commands.add("echo " + (cpuStatus.coreOnline.get(i) ? "1" : "0") + " > /sys/devices/system/cpu/cpu0/online".replace("cpu0", "cpu" + i));
                }
            }

            // CPU
            if (cpuStatus.cpuClusterStatuses != null && cpuStatus.cpuClusterStatuses.size() > 0) {
                ArrayList<CpuClusterStatus> params = cpuStatus.cpuClusterStatuses;
                if (params.size() <= getClusterInfo().size()) {
                    if (isMTK()) {
                        for (int cluster = 0; cluster < params.size(); cluster++) {
                            CpuClusterStatus config = params.get(cluster);
                            commands.add(String.format(Locale.getDefault(), "echo %d %s > /proc/ppm/policy/hard_userlimit_min_cpu_freq", cluster, config.min_freq));
                            commands.add(String.format(Locale.getDefault(), "echo %d %s > /proc/ppm/policy/hard_userlimit_max_cpu_freq", cluster, config.max_freq));
                        }
                    } else {
                        for (int cluster = 0; cluster < params.size(); cluster++) {
                            CpuClusterStatus config = params.get(cluster);

                            String[] cores = getClusterInfo().get(cluster);
                            if (cores.length < 1) {
                                continue;
                            }
                            String core = cores[0];
                            // for (String core : cores) {
                            if (config.governor != null && !config.governor.isEmpty()) {
                                commands.add("chmod 0755 " + scaling_governor.replace("cpu0", "cpu" + core));
                                commands.add("echo " + config.governor + " > " + scaling_governor.replace("cpu0", "cpu" + core));
                            }
                            commands.add("chmod 0664 /sys/module/msm_performance/parameters/cpu_max_freq");
                            StringBuilder stringBuilder = new StringBuilder();
                            if (config.max_freq != null && !config.max_freq.isEmpty()) {
                                commands.add("chmod 0664 " + scaling_max_freq.replace("cpu0", "cpu" + core));
                                commands.add("echo " + config.max_freq + " > " + scaling_max_freq.replace("cpu0", "cpu" + core));
                                stringBuilder.append(core);
                                stringBuilder.append(":");
                                stringBuilder.append(config.max_freq);
                                stringBuilder.append(" ");
                            }
                            commands.add("echo " + stringBuilder.toString() + "> /sys/module/msm_performance/parameters/cpu_max_freq");
                            if (config.min_freq != null && !config.min_freq.isEmpty()) {
                                commands.add("chmod 0664 " + scaling_min_freq.replace("cpu0", "cpu" + core));
                                commands.add("echo " + config.min_freq + " > " + scaling_min_freq.replace("cpu0", "cpu" + core));
                            }
                            // }
                        }
                    }
                }
            }
            // Boost
            /*
            if (!(cpuStatus.boost == null || cpuStatus.boost.isEmpty())) {
                commands.add("chmod 0664 " + sched_boost);
                commands.add("echo " + cpuStatus.boost + " > " + sched_boost);
            }
            if (!(cpuStatus.boostFreq == null || cpuStatus.boostFreq.isEmpty())) {
                commands.add("chmod 0755 /sys/module/cpu_boost/parameters/input_boost_freq");
                commands.add("echo " + cpuStatus.boostFreq + " > /sys/module/cpu_boost/parameters/input_boost_freq");
            }
            if (!(cpuStatus.boostTime == null || cpuStatus.boostTime.isEmpty())) {
                commands.add("chmod 0755 /sys/module/cpu_boost/parameters/input_boost_ms");
                commands.add("echo " + cpuStatus.boostTime + " > /sys/module/cpu_boost/parameters/input_boost_ms");
            }
            */

            // GPU
            commands.addAll(GpuUtils.buildSetAdrenoGPUParams(cpuStatus));

            // exynos
            if (exynosHMP()) {
                commands.add("chmod 0664 /sys/devices/system/cpu/cpuhotplug/enabled;");
                commands.add("echo " + (cpuStatus.exynosHotplug ? 1 : 0) + " > /sys/devices/system/cpu/cpuhotplug/enabled;");

                commands.add("chmod 0664 /sys/kernel/hmp/down_threshold;");
                commands.add("echo " + cpuStatus.exynosHmpDown + " > /sys/kernel/hmp/down_threshold;");

                commands.add("chmod 0664 /sys/kernel/hmp/up_threshold;");
                commands.add("echo " + cpuStatus.exynosHmpUP + " > /sys/kernel/hmp/up_threshold;");

                commands.add("chmod 0664 /sys/kernel/hmp/boost");
                commands.add("echo " + (cpuStatus.exynosHmpBooster ? 1 : 0) + " > /sys/kernel/hmp/boost");
            }

            // cpuset
            if (!(cpuStatus.cpusetBackground == null || cpuStatus.cpusetBackground.isEmpty())) {
                commands.add("echo " + cpuStatus.cpusetBackground + " > /dev/cpuset/background/cpus");
            }
            if (!(cpuStatus.cpusetSysBackground == null || cpuStatus.cpusetSysBackground.isEmpty())) {
                commands.add("echo " + cpuStatus.cpusetSysBackground + " > /dev/cpuset/system-background/cpus");
            }
            if (!(cpuStatus.cpusetForeground == null || cpuStatus.cpusetForeground.isEmpty())) {
                commands.add("echo " + cpuStatus.cpusetForeground + " > /dev/cpuset/foreground/cpus");
            }
            if (!(cpuStatus.cpusetRestricted == null || cpuStatus.cpusetRestricted.isEmpty())) {
                commands.add("echo " + cpuStatus.cpusetRestricted + " > /dev/cpuset/restricted/cpus");
            }
            if (!(cpuStatus.cpusetTopApp == null || cpuStatus.cpusetTopApp.isEmpty())) {
                commands.add("echo " + cpuStatus.cpusetTopApp + " > /dev/cpuset/top-app/cpus");
            }
        }

        return commands;
    }
}
