package com.omarea.library.hardware;

import java.util.ArrayList;
import java.util.TreeSet;

/**
 * Pure Java 7 safety primitives for the Samsung SM-A5560 cpufreq backend.
 * This class intentionally has no Android, root-shell or device dependency so
 * hostile input and ordering rules can be verified by local JVM tests.
 */
public final class A55PolicySafety {
    private static final int MAX_CPU_ID = 255;
    private static final int MAX_CPU_LIST_LENGTH = 1024;
    private static final String POLICY_PATH_PATTERN =
            "/sys/devices/system/cpu/cpufreq/policy[0-9]{1,3}";

    private A55PolicySafety() {
    }

    /** Raw vendor powercfg shell scripts are not a validated A55 control surface. */
    public static boolean isLegacyPowerConfigBlocked(boolean isA55Device,
                                                       boolean isStructuredCustomProfile) {
        return isA55Device && !isStructuredCustomProfile;
    }

    /**
     * Parse Linux CPU-list forms such as "0 1 2 3", "0-3,6" or "0, 2-3".
     * Duplicate IDs are normalized; malformed, oversized or out-of-range
     * lists fail closed with an empty array.
     */
    public static String[] parseCpuList(String raw) {
        if (raw == null || raw.length() > MAX_CPU_LIST_LENGTH) {
            return new String[0];
        }

        String input = raw.trim();
        if (input.length() == 0) {
            return new String[0];
        }

        String[] groups = input.split(",", -1);
        TreeSet<Integer> cpuIds = new TreeSet<Integer>();
        for (String group : groups) {
            String trimmed = group.trim();
            if (trimmed.length() == 0) {
                return new String[0];
            }

            String[] tokens = trimmed.split("\\s+");
            for (String token : tokens) {
                if (!token.matches("[0-9]+(-[0-9]+)?")) {
                    return new String[0];
                }

                int start;
                int end;
                try {
                    int separator = token.indexOf('-');
                    if (separator >= 0) {
                        start = Integer.parseInt(token.substring(0, separator));
                        end = Integer.parseInt(token.substring(separator + 1));
                    } else {
                        start = Integer.parseInt(token);
                        end = start;
                    }
                } catch (NumberFormatException invalidNumber) {
                    return new String[0];
                }

                if (start < 0 || end < start || end > MAX_CPU_ID ||
                        end - start > MAX_CPU_ID) {
                    return new String[0];
                }

                for (int cpu = start; cpu <= end; cpu++) {
                    cpuIds.add(cpu);
                    if (cpuIds.size() > MAX_CPU_ID + 1) {
                        return new String[0];
                    }
                }
            }
        }

        String[] result = new String[cpuIds.size()];
        int index = 0;
        for (Integer cpu : cpuIds) {
            result[index++] = String.valueOf(cpu);
        }
        return result;
    }

    public static boolean isValidFrequency(String value) {
        if (value == null || !value.matches("[0-9]{1,12}")) {
            return false;
        }
        try {
            return Long.parseLong(value) > 0L;
        } catch (NumberFormatException invalidNumber) {
            return false;
        }
    }

    /**
     * Validate a requested CPU frequency window against the current live
     * window. Empty values mean "leave this bound unchanged".
     */
    public static boolean isValidFrequencyWindow(long currentMin, long currentMax,
                                                 String requestedMin, String requestedMax) {
        boolean hasMin = requestedMin != null && requestedMin.length() > 0;
        boolean hasMax = requestedMax != null && requestedMax.length() > 0;
        if (!hasMin && !hasMax) return true;
        if (currentMin <= 0L || currentMax <= 0L || currentMin > currentMax) return false;
        if ((hasMin && !isValidFrequency(requestedMin)) ||
                (hasMax && !isValidFrequency(requestedMax))) return false;
        long targetMin = currentMin;
        long targetMax = currentMax;
        try {
            if (hasMin) targetMin = Long.parseLong(requestedMin);
            if (hasMax) targetMax = Long.parseLong(requestedMax);
        } catch (NumberFormatException invalidNumber) {
            return false;
        }
        return targetMin <= targetMax;
    }

    public static boolean isValidGovernor(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{1,40}");
    }

    /** Exact whitespace-delimited allowlist membership; never substring match. */
    public static boolean isAllowedValue(String value, String allowList) {
        if (value == null || value.length() == 0 ||
                allowList == null || allowList.trim().length() == 0) {
            return false;
        }

        String[] allowed = allowList.trim().split("\\s+");
        for (String candidate : allowed) {
            if (value.equals(candidate)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Return node=value operations in an order that respects the current
     * min/max window. Empty or invalid requests are rejected, not repaired.
     */
    public static String[] planFrequencyWrites(long currentMin, long currentMax,
                                                String requestedMin, String requestedMax) {
        if (currentMin <= 0L || currentMax <= 0L || currentMin > currentMax) {
            return new String[0];
        }

        boolean hasMin = requestedMin != null && requestedMin.length() > 0;
        boolean hasMax = requestedMax != null && requestedMax.length() > 0;
        if (!hasMin && !hasMax) {
            return new String[0];
        }
        if ((hasMin && !isValidFrequency(requestedMin)) ||
                (hasMax && !isValidFrequency(requestedMax))) {
            return new String[0];
        }

        long targetMin = currentMin;
        long targetMax = currentMax;
        try {
            if (hasMin) targetMin = Long.parseLong(requestedMin);
            if (hasMax) targetMax = Long.parseLong(requestedMax);
        } catch (NumberFormatException invalidNumber) {
            return new String[0];
        }

        if (targetMin > targetMax) {
            return new String[0];
        }

        if (hasMin && targetMin == currentMin) hasMin = false;
        if (hasMax && targetMax == currentMax) hasMax = false;
        if (!hasMin && !hasMax) {
            return new String[0];
        }

        ArrayList<String> operations = new ArrayList<String>();
        if (hasMin && hasMax) {
            if (targetMin > currentMax) {
                operations.add("scaling_max_freq=" + requestedMax);
                operations.add("scaling_min_freq=" + requestedMin);
            } else if (targetMax < currentMin) {
                operations.add("scaling_min_freq=" + requestedMin);
                operations.add("scaling_max_freq=" + requestedMax);
            } else {
                operations.add("scaling_min_freq=" + requestedMin);
                operations.add("scaling_max_freq=" + requestedMax);
            }
        } else if (hasMin) {
            if (targetMin <= currentMax) {
                operations.add("scaling_min_freq=" + requestedMin);
            }
        } else if (hasMax) {
            if (targetMax >= currentMin) {
                operations.add("scaling_max_freq=" + requestedMax);
            }
        }

        return operations.toArray(new String[operations.size()]);
    }

    /**
     * Build a write transaction only for an exact cpufreq policy path and a
     * known CPU policy node/allowlist pair. Values are validated before shell
     * interpolation and the live allowlist/bounds are rechecked in the shell.
     */
    public static String buildCpuWriteCommand(String policyPath, String node,
                                               String value, String allowNode) {
        if (policyPath == null || !policyPath.matches(POLICY_PATH_PATTERN)) {
            return "";
        }

        boolean frequencyNode = "scaling_min_freq".equals(node) ||
                "scaling_max_freq".equals(node);
        boolean governorNode = "scaling_governor".equals(node);
        if (frequencyNode && !"scaling_available_frequencies".equals(allowNode)) {
            return "";
        }
        if (governorNode && !"scaling_available_governors".equals(allowNode)) {
            return "";
        }
        if (!frequencyNode && !governorNode) {
            return "";
        }
        if (frequencyNode && !isValidFrequency(value)) {
            return "";
        }
        if (governorNode && !isValidGovernor(value)) {
            return "";
        }

        StringBuilder command = new StringBuilder();
        command.append("p='").append(policyPath).append("'; ");
        command.append("v='").append(value).append("'; ");
        command.append("n='").append(node).append("'; ");
        command.append("a='").append(allowNode).append("'; ");
        command.append("if [ -e \"$p/$n\" ] && [ -r \"$p/$a\" ] && [ -w \"$p/$n\" ]; then ");
        command.append("av=$(cat \"$p/$a\" 2>/dev/null | tr '\\n\\t' '  '); ");
        command.append("case \" $av \" in *\" $v \"*) ");

        if ("scaling_min_freq".equals(node)) {
            appendFrequencyBoundCheck(command, "scaling_max_freq", "-le");
        } else if ("scaling_max_freq".equals(node)) {
            appendFrequencyBoundCheck(command, "scaling_min_freq", "-ge");
        } else {
            appendWriteTransaction(command, false);
            command.append("; ");
        }

        command.append(";; *) echo A55_WRITE_UNSUPPORTED;; esac; ");
        command.append("else echo A55_NODE_UNAVAILABLE; fi");
        return command.toString();
    }

    private static void appendFrequencyBoundCheck(StringBuilder command,
                                                   String boundNode, String comparator) {
        command.append("bound=$(cat \"$p/").append(boundNode).append("\" 2>/dev/null); ");
        command.append("case \"$bound\" in ''|0|*[!0-9]*) echo A55_WRITE_BOUND_INVALID;; *) ");
        command.append("if [ \"${#bound}\" -le 12 ] && [ \"$v\" ")
                .append(comparator).append(" \"$bound\" ]; then ");
        appendWriteTransaction(command, true);
        command.append("; else echo A55_WRITE_RANGE_REJECTED; fi;; esac; ");
    }

    /**
     * Build a write transaction for one of the fixed Xclipse GPU controls.
     * Paths and node names are selected internally; only validated values are
     * interpolated. Live allowlists and opposing limits are checked in-shell.
     */
    public static String buildGpuWriteCommand(String nodeName, String value) {
        String nodePath;
        String allowPath;
        String boundPath = null;
        String comparator = null;
        boolean numericSnapshot;

        if ("gpu_min_clock".equals(nodeName)) {
            if (!isValidFrequency(value)) return "";
            nodePath = "/sys/kernel/gpu/gpu_min_clock";
            allowPath = "/sys/kernel/gpu/gpu_freq_table";
            boundPath = "/sys/kernel/gpu/gpu_max_clock";
            comparator = "-lt";
            numericSnapshot = true;
        } else if ("gpu_max_clock".equals(nodeName)) {
            if (!isValidFrequency(value)) return "";
            nodePath = "/sys/kernel/gpu/gpu_max_clock";
            allowPath = "/sys/kernel/gpu/gpu_freq_table";
            boundPath = "/sys/kernel/gpu/gpu_min_clock";
            comparator = "-gt";
            numericSnapshot = true;
        } else if ("gpu_governor".equals(nodeName)) {
            if (!isValidGovernor(value)) return "";
            nodePath = "/sys/kernel/gpu/gpu_governor";
            allowPath = "/sys/kernel/gpu/gpu_available_governor";
            numericSnapshot = false;
        } else {
            return "";
        }

        StringBuilder command = new StringBuilder();
        command.append("p='").append(nodePath).append("'; ");
        command.append("a='").append(allowPath).append("'; ");
        command.append("v='").append(value).append("'; ");
        command.append("if [ -e \"$p\" ] && [ -r \"$a\" ] && [ -w \"$p\" ]; then ");
        command.append("av=$(cat \"$a\" 2>/dev/null | tr '\\n\\t' '  '); ");
        command.append("case \" $av \" in *\" $v \"*) ");

        if (boundPath != null) {
            command.append("bound=$(cat '").append(boundPath).append("' 2>/dev/null); ");
            command.append("case \"$bound\" in ''|0|*[!0-9]*) echo A55_GPU_WRITE_BOUND_INVALID;; *) ");
            command.append("if [ \"${#bound}\" -le 12 ] && [ \"$v\" ")
                    .append(comparator).append(" \"$bound\" ]; then ");
        }

        command.append("old=$(cat \"$p\" 2>/dev/null); ");
        if (numericSnapshot) {
            command.append("case \"$old\" in ''|0|*[!0-9]*) echo A55_GPU_WRITE_SNAPSHOT_INVALID;; *) ");
        } else {
            command.append("case \"$old\" in ''|*[!A-Za-z0-9_-]*) echo A55_GPU_WRITE_SNAPSHOT_INVALID;; *) ");
        }
        command.append("if printf '%s\\n' \"$v\" > \"$p\" 2>/dev/null; then ");
        command.append("actual=$(cat \"$p\" 2>/dev/null); ");
        command.append("if [ \"$actual\" = \"$v\" ]; then echo A55_GPU_WRITE_OK; ");
        command.append("else if printf '%s\\n' \"$old\" > \"$p\" 2>/dev/null && ");
        command.append("[ \"$(cat \"$p\" 2>/dev/null)\" = \"$old\" ]; then ");
        command.append("echo A55_GPU_WRITE_ROLLED_BACK; else echo A55_GPU_WRITE_ROLLBACK_FAILED; fi; fi; ");
        command.append("else echo A55_GPU_WRITE_DENIED; fi;; esac; ");

        if (boundPath != null) {
            command.append("else echo A55_GPU_WRITE_RANGE_REJECTED; fi;; esac; ");
        }
        command.append(";; *) echo A55_GPU_WRITE_UNSUPPORTED;; esac; ");
        command.append("else echo A55_GPU_NODE_UNAVAILABLE; fi");
        return command.toString();
    }

    private static void appendWriteTransaction(StringBuilder command, boolean numericSnapshot) {
        command.append("old=$(cat \"$p/$n\" 2>/dev/null); ");
        if (numericSnapshot) {
            command.append("case \"$old\" in ''|0|*[!0-9]*) echo A55_WRITE_SNAPSHOT_INVALID;; *) ");
        } else {
            command.append("case \"$old\" in ''|*[!A-Za-z0-9_-]*) echo A55_WRITE_SNAPSHOT_INVALID;; *) ");
        }
        command.append("if printf '%s\\n' \"$v\" > \"$p/$n\" 2>/dev/null; then ");
        command.append("actual=$(cat \"$p/$n\" 2>/dev/null); ");
        command.append("if [ \"$actual\" = \"$v\" ]; then echo A55_WRITE_OK; ");
        command.append("else if printf '%s\\n' \"$old\" > \"$p/$n\" 2>/dev/null && ");
        command.append("[ \"$(cat \"$p/$n\" 2>/dev/null)\" = \"$old\" ]; then ");
        command.append("echo A55_WRITE_ROLLED_BACK; else echo A55_WRITE_ROLLBACK_FAILED; fi; fi; ");
        command.append("else echo A55_WRITE_DENIED; fi;; esac");
    }
}
