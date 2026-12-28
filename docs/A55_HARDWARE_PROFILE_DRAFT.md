# A55 Hardware Profile — Design Draft

**Status:** Design only; not yet implemented or validated on the live device.  
**Target device:** Samsung Galaxy SM-A5560 (Taiwan)  
**SoC:** Exynos 1480  
**GPU:** Xclipse 530  
**Android target:** Android 17 / One UI 9 (user-reported environment; re-detect at runtime)

This document defines the A55-specific hardware layer for the Scene4 port. It does not change the upstream Scene 4.7.3 UI, existing feature modules, or extension points.

## 1. Design boundaries

- Keep the upstream Scene4 application and existing extension APIs intact.
- Put A55-specific detection and control behind a separate `A55HardwareBackend`.
- Make monitoring read-only by default.
- Discover nodes and permissions on the device; never assume that a historical path is still present or writable.
- Do not apply performance values automatically at startup.
- Every write must have a validated range, a pre-write snapshot, read-back verification, and a rollback path.
- Unknown or unverified controls must be displayed as unavailable, not guessed.

## 2. Backend architecture

```text
Scene4 UI / existing extension points
             |
     HardwareBackend API
             |
   Capability Discovery
             |
     A55HardwareBackend
       |       |       |
      CPU     GPU    Thermal / Memory
       |       |       |
     NodeCatalog + RootShellSession
             |
     Snapshot / Apply / Verify / Restore
```

Suggested interface responsibilities:

| Component | Responsibility |
|---|---|
| `HardwareBackend` | Stable interface used by the UI and existing Scene features |
| `A55HardwareBackend` | A55 identity matching and A55-specific node candidates |
| `NodeCatalog` | Runtime discovery, type/unit metadata, read/write capability checks |
| `TelemetryProvider` | CPU/GPU frequency, load where available, temperature, memory |
| `TuningPlan` | A proposed set of changes; must be validated before execution |
| `StateSnapshot` | Original values for every node about to be changed |
| `ApplyResult` | Per-node write result, read-back result, and rollback status |
| `RootShellSession` | Reuse Scene's existing root shell mechanism; do not create a competing root manager |

The new backend is additive. It must not replace or rename existing upstream interfaces.

## 3. Device identification

At runtime, verify more than the marketing name:

- Android build properties: manufacturer, model, product, device, board, SoC identifiers.
- CPU identity: `/proc/cpuinfo`, `/sys/devices/system/cpu/present`, and cpufreq policy metadata.
- GPU identity: Android graphics/Vulkan information where available, plus vendor driver and sysfs evidence.
- Match the A55 profile only when the identity evidence is consistent. Otherwise use generic read-only monitoring.

Expected target identity is SM-A5560 / Exynos 1480 / Xclipse 530. These strings are profile hints, not sufficient proof by themselves.

## 4. CPU discovery

Discover policies dynamically under:

- `/sys/devices/system/cpu/cpufreq/policy*/`

For each policy, read (when present):

- `related_cpus` and `affected_cpus`
- `scaling_available_governors`
- `scaling_governor`
- `scaling_available_frequencies`
- `scaling_min_freq`, `scaling_max_freq`, `scaling_cur_freq`
- `cpuinfo_min_freq`, `cpuinfo_max_freq`

Do not assume that policy0 is always the efficiency cluster or policy4 is always the performance cluster. Determine cluster membership and limits from runtime metadata.

CPU utilization should preferably be calculated from successive `/proc/stat` samples. A current frequency value is not a CPU-load measurement.

## 5. GPU discovery

Candidate paths observed in an earlier A55 device session (not yet re-verified):

| Candidate path | Intended meaning | Current confidence |
|---|---|---|
| `/sys/kernel/gpu/gpu_available_governor` | Available GPU governors | Previously readable; re-check |
| `/sys/kernel/gpu/gpu_governor` | Active GPU governor | Previously readable; re-check |
| `/sys/kernel/gpu/gpu_freq_table` | Supported GPU frequency steps | Previously readable; re-check |
| `/sys/kernel/gpu/gpu_clock` | Current GPU clock | Previously readable; re-check |
| `/sys/kernel/gpu/gpu_min_clock` | GPU minimum clock control candidate | Previously readable; write permission unverified |
| `/sys/kernel/gpu/gpu_max_clock` | GPU maximum clock control candidate | Previously readable; write permission unverified |

The older report listed GPU frequency steps of 450000, 544000, 648000, 750000, 864000, 960000, 1025000, 1152000, and 1300000. Treat these only as historical observations, not a current supported-frequency table or tuning recommendation.

**GPU utilization is unresolved.** Do not display a fabricated percentage. Probe vendor-supported counters (such as devfreq or driver utilization nodes) and label the source and sampling method. If no trustworthy counter is found, show frequency only and mark utilization unavailable.

## 6. Thermal and memory telemetry

Discover rather than hard-code:

- Thermal zones under `/sys/class/thermal/thermal_zone*/`; read each zone's `type` and `temp`.
- Battery and charging thermal values from Android battery interfaces when available.
- Memory from `/proc/meminfo`; optionally inspect PSI if the kernel exposes it.

Temperature sources must be labelled (for example CPU, GPU, battery, skin, or unknown). Never treat an unidentified thermal zone as a skin temperature.

## 7. Safe control transaction

A control action must use this sequence:

1. Confirm the device profile and root session.
2. Confirm the exact node exists and is writable.
3. Parse the node's advertised range or allowed values.
4. Validate the requested value against that live capability data.
5. Read and persist the original value before writing.
6. Write one node at a time.
7. Read back and compare the value; stop on mismatch or error.
8. If any step fails, restore every node already changed in reverse order.
9. Report the result and keep a restore action available.

Never set minimum and maximum frequency to the same value as a default boost profile. Never write a governor or frequency just because the node is readable. Never change thermal throttling, voltage, firmware, or undocumented vendor controls in this first implementation.

## 8. Profiles and user experience

Initial modes:

- **Monitor only (default):** read-only telemetry; no writes.
- **Balanced:** a future, conservative plan built only from validated live node capabilities.
- **Performance:** disabled until per-device stability and thermal validation are complete.
- **Custom:** expose only controls proven writable and range-validated.

Show actual CPU cluster frequency and load separately. Show GPU frequency and utilization separately, with a visible source/availability state. Distinguish “not supported”, “permission denied”, “read failed”, and “value unavailable”.

## 9. Historical observations — not defaults

An earlier device session reported CPU policy0 and policy4 with `energy_aware` as governor, and frequency limits pinned at the then-current maximums (policy0 2050000 kHz; policy4 2750000 kHz). Those min/max values may have been caused by a prior tuning session. They must **not** be treated as factory defaults or copied into an initialization routine.

An earlier GPU session reported `conservative` governor and a 450000–1300000 frequency range. Those values also require a fresh read before use.

No write permission, successful write, automatic restore, or calibrated GPU utilization source has been verified from those older observations.

## 10. Required live-device handoff before implementation

Before enabling any A55 node write or finalizing the profile, request a fresh read-only diagnostic capture from the user's SM-A5560 containing:

- Build fingerprint, model/product/device and SoC/GPU identification.
- All cpufreq policy metadata listed in section 4.
- GPU candidate-node contents and `stat`/permission information.
- Thermal zone names and current values.
- Any GPU utilization candidates, including the exact source path and units.
- Root-shell identity and read/write tests performed without modifying node values.

Do not ask for these readings until the project reaches the hardware-node validation step. At that point, request them explicitly from the user. Do not substitute the historical observations in this draft.

## 11. Acceptance checks

- A non-A55 device never receives the A55 write profile.
- Missing nodes do not crash the app.
- Read-only mode performs no sysfs writes.
- Every write is range-checked and read-back verified.
- A failed multi-node operation rolls back earlier writes.
- No boost is reapplied merely because the app starts. If the user explicitly enables apply-on-boot or applies a structured A55 profile, saved CPU/GPU values may be reapplied only after current node discovery, live allowlist/bound checks, read-back verification and rollback handling.
- Existing Scene4 features and extension points remain unchanged.
