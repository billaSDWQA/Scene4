package com.omarea.library.shell;

import com.omarea.common.shell.KeepShellPublic;
import com.omarea.common.shell.KernelProrp;
import com.omarea.common.shell.RootFile;
import com.omarea.model.CpuStatus;

import java.util.ArrayList;

public class ThermalControlUtils {
    private boolean isSamsungA55Device() {
        return "samsung".equalsIgnoreCase(android.os.Build.MANUFACTURER) &&
                "SM-A5560".equalsIgnoreCase(android.os.Build.MODEL);
    }
    //Thermal
    private final String thermal_core_control = "/sys/module/msm_thermal/core_control/enabled";//1 0
    private final String thermal_vdd_restriction = "/sys/module/msm_thermal/vdd_restriction/enabled"; //1 0
    private final String thermal_parameters = "/sys/module/msm_thermal/parameters/enabled"; //Y N

    /**
     * Read-only SM-A5560 silicon temperatures and active cooling states.
     * Samsung thermal control remains owned by the kernel; this method never writes.
     */
    public String getA55ThermalSummary() {
        if (!isSamsungA55Device()) return "";
        String script =
                "for z in /sys/class/thermal/thermal_zone*; do " +
                "[ -d \"$z\" ] || continue; " +
                "t=$(cat \"$z/type\" 2>/dev/null); " +
                "case \"$t\" in BIG|LITTLE|G3D|ISP|NPU|CP) " +
                "v=$(cat \"$z/temp\" 2>/dev/null); " +
                "case \"$v\" in ''|*[!0-9]*) continue;; esac; " +
                "printf 'TEMP|%s|%s\\n' \"$t\" \"$v\";; esac; done; " +
                "for z in /sys/class/thermal/cooling_device*; do " +
                "[ -d \"$z\" ] || continue; " +
                "t=$(cat \"$z/type\" 2>/dev/null); " +
                "case \"$t\" in thermal-cpufreq-0|thermal-cpufreq-1|thermal-gpufreq-0) " +
                "c=$(cat \"$z/cur_state\" 2>/dev/null); " +
                "m=$(cat \"$z/max_state\" 2>/dev/null); " +
                "printf 'COOL|%s|%s|%s\\n' \"$t\" \"$c\" \"$m\";; esac; done";
        String raw = KeepShellPublic.INSTANCE.doCmdSync(script);
        if (raw == null || raw.trim().isEmpty()) return "Thermal data unavailable";
        StringBuilder result = new StringBuilder();
        for (String line : raw.split("\\r?\\n")) {
            String[] fields = line.trim().split("\\|");
            if (fields.length == 3 && "TEMP".equals(fields[0])) {
                try {
                    double celsius = Long.parseLong(fields[2]) / 1000.0;
                    if (celsius < -20.0 || celsius > 150.0) continue;
                    if (result.length() > 0) result.append("  ");
                    result.append(fields[1]).append(' ')
                            .append(String.format(java.util.Locale.US, "%.1f°C", celsius));
                } catch (NumberFormatException ignored) {
                }
            } else if (fields.length == 4 && "COOL".equals(fields[0])) {
                try {
                    int current = Integer.parseInt(fields[2]);
                    int maximum = Integer.parseInt(fields[3]);
                    if (current < 0 || maximum < 0 || current > maximum) continue;
                    if (result.length() > 0) result.append("  ");
                    String name = "thermal-cpufreq-0".equals(fields[1]) ? "CPU0" :
                            ("thermal-cpufreq-1".equals(fields[1]) ? "CPU1" : "GPU");
                    result.append(name).append(" throttle ")
                            .append(current).append('/').append(maximum);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return result.length() == 0 ? "Thermal data unavailable" : result.toString();
    }

    public Boolean isSupported() {
        if (isSamsungA55Device()) return false;
        return RootFile.INSTANCE.itemExists(thermal_core_control) ||
                RootFile.INSTANCE.itemExists(thermal_vdd_restriction) ||
                RootFile.INSTANCE.itemExists(thermal_parameters);
    }

    public String getCoreControlState() {
        if (isSamsungA55Device()) return "";
        return KernelProrp.INSTANCE.getProp(thermal_core_control).trim();
    }

    public void setCoreControlState(Boolean online) {
        if (isSamsungA55Device()) return;
        String val = online ? "1" : "0";
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 " + thermal_core_control);
        commands.add("echo " + val + " > " + thermal_core_control);
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public String getVDDRestrictionState() {
        if (isSamsungA55Device()) return "";
        return KernelProrp.INSTANCE.getProp(thermal_vdd_restriction).trim();
    }

    public void setVDDRestrictionState(Boolean online) {
        if (isSamsungA55Device()) return;
        String val = online ? "1" : "0";
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 " + thermal_vdd_restriction);
        commands.add("echo " + val + " > " + thermal_vdd_restriction);
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public String getTheramlState() {
        if (isSamsungA55Device()) return "";
        return KernelProrp.INSTANCE.getProp(thermal_parameters).trim();
    }

    public void setTheramlState(Boolean online) {
        if (isSamsungA55Device()) return;
        String val = online ? "Y" : "N";
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 " + thermal_parameters);
        commands.add("echo " + val + " > " + thermal_parameters);
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }


    public ArrayList<String> buildSetThermalParams(CpuStatus cpuStatus, ArrayList<String> commands) {
        if (isSamsungA55Device() || cpuStatus == null || commands == null) return commands;
        if (!(cpuStatus.coreControl == null || cpuStatus.coreControl.isEmpty())) {
            commands.add("chmod 0664 " + thermal_core_control);
            commands.add("echo " + cpuStatus.coreControl + " > " + thermal_core_control);
        }
        if (!(cpuStatus.vdd == null || cpuStatus.vdd.isEmpty())) {
            commands.add("chmod 0664 " + thermal_vdd_restriction);
            commands.add("echo " + cpuStatus.vdd + " > " + thermal_vdd_restriction);
        }
        if (!(cpuStatus.msmThermal == null || cpuStatus.msmThermal.isEmpty())) {
            commands.add("chmod 0664 " + thermal_parameters);
            commands.add("echo " + cpuStatus.msmThermal + " > " + thermal_parameters);
        }
        return commands;
    }
}
