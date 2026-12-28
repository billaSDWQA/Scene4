# Scene4 A55 Hardware Backend Refactor

## Scope and compatibility

This refactor replaces hardware scheduling routes, not the Scene4 UI or its public extension surface. Existing public classes, method names, parameter/return types, extension entry points, and script contracts must remain compatible unless a separately reviewed migration explicitly says otherwise.

The target device is Samsung SM-A5560 (Exynos 1480 / Xclipse 530). Other devices must retain their existing backend behavior. Unknown devices must not silently fall through to a guessed backend.

## Target architecture

```text
Scene4 UI / profiles / boot apply / scripts / extensions
                         |
                Compatibility facade
          (existing public Scene4 APIs preserved)
                         |
                 HardwareControl
                         |
        Device identity + read-only capability probe
                         |
             Validated hardware profile
                   /             \
             A55 backend       Legacy backend
             CPU / GPU         Qualcomm / MTK /
             confirmed nodes   Mali / existing paths
                   \             /
                Root executor
                         |
       validate -> execute -> read-back -> rollback
                         |
             structured result + telemetry
```

## Required implementation rules

### Device routing
- Match the exact Samsung SM-A5560 identity and verify live kernel capabilities before enabling A55 writes.
- A model match alone is not sufficient to authorize hardware writes.
- A55 must never enter Qualcomm-only `msm_performance`, Adreno, or legacy HMP/cpuhotplug paths.
- Preserve the existing non-A55 routing.

### Capability discovery
- Discover CPU policies dynamically under `/sys/devices/system/cpu/cpufreq/policy*`.
- Record `related_cpus`, `affected_cpus`, available governors/frequencies, current min/max/current frequency, and read/write permissions.
- Discover GPU candidates and preserve raw values and units. Do not infer utilization percentages or frequency units from node names.
- Probe thermal zones and telemetry separately from control capabilities.
- Missing, unreadable, malformed, ambiguous, or unverified nodes are unsupported. No silent fallback.

### Typed hardware backend
Provide typed operations for reading and applying CPU/GPU limits, reading thermal state, capturing/restoring state, and telemetry. Return structured statuses (success, unsupported, permission denied, invalid value, write failed, read-back mismatch, rollback failed) with requested and observed values and diagnostics.

### Root execution
- Check root availability using a fresh privileged command, not a stale cached UI flag alone.
- Do not chmod sysfs nodes.
- Validate numeric values and governor strings against the live allowlist before writing.
- Quote/validate all values; do not interpolate arbitrary UI strings into shell commands.
- Read back every write. If verification fails, attempt to restore the captured prior value and report both outcomes.
- Never claim success based only on command dispatch.

### Boot apply and cache
- Boot-time apply must use the same device routing and validation as interactive apply.
- Legacy cached shell scripts must not bypass backend selection on A55.
- Introduce a cache schema/version and device identity fingerprint. Unknown or old cache versions must be regenerated from structured settings through the selected backend.
- Do not delete user settings or caches blindly; preserve them until a safe migration path is implemented.

### Telemetry
CPU load, CPU frequency, GPU frequency, GPU utilization, and thermal readings are separate signals. A missing or uncalibrated source must be displayed as unavailable, not fabricated as zero or a percentage.

## Implementation sequence

1. Inventory all hardware control call sites, boot receivers, profile apply/restore paths, and extension entry points.
2. Establish API compatibility checks against the upstream Scene4 baseline.
3. Add a backend facade and explicit device routing without changing public call signatures.
4. Route CPU reads/writes through policy-aware backends; remove A55 access to Qualcomm-only and legacy Exynos paths.
5. Route GPU operations through the existing A55 adapter only after capability and value validation.
6. Migrate boot apply and invalidate/regenerate stale command caches safely.
7. Unify root execution, read-back, rollback, and structured diagnostics.
8. Run Gradle compile/build and lint/tests; compare API surface.
9. On the actual SM-A5560, collect current node/permission data and verify read-only discovery before enabling any new write node.

## Hardware facts that still require live-device confirmation

No CPU policy write node, governor, frequency table, GPU node unit, thermal control node, or permission is approved by this document. The phone's current state must be probed when available. Historical readings are not treated as current evidence.

## Acceptance gates

- Existing public extension/API signatures remain compatible.
- A55 control paths cannot execute Qualcomm/Adreno/legacy HMP commands.
- Other supported devices retain their original backend selection.
- Boot cache cannot bypass backend routing.
- Root status is fresh and failures are distinguishable.
- Every hardware write has validation, read-back, and rollback behavior.
- Debug APK builds successfully in CI.
- Device-specific write behavior is not marked verified until tested on the actual SM-A5560.
