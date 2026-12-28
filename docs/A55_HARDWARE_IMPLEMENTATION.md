# A55 Hardware Backend — Implementation Notes

**Branch:** `feature/scene5-selective-backport`  
**Target model:** Samsung SM-A5560  
**Expected platform:** Exynos 1480 / Xclipse 530  
**Status:** A55 official Scene four-mode CPU/GPU adapter and live diagnostics are implemented; device-specific write/read-back/rollback and thermal validation remain required.

## Implemented

- Added `A55HardwareBackend` behind a separate hardware package and connected the original Scene mode dispatcher to the A55 CPU/GPU adapter.
- The profile gate checks Samsung manufacturer + exact model `SM-A5560`. It does not claim that the SoC or GPU is proven solely from the model string.
- CPU cpufreq policy folders are enumerated dynamically. No assumptions are made about policy0/policy4 cluster assignment.
- GPU paths from the old device report are treated only as candidate paths. Existence, readability and writability are probed on each run.
- Thermal zones are discovered dynamically and each zone's own type is returned with its temperature path.
- Memory information and PSI are probed only when present.
- The A55 discovery backend and diagnostic screen are strictly read-only; that backend has no API for writing sysfs/procfs nodes.
- Official Scene modes resolve CPU and GPU targets against the live frequency/governor allowlists; every write is checked by reading the same node back.

## Current API

`DeviceBuildIdentity` exposes Android Build identity fields.

`A55HardwareBackend.discover()` returns `A55HardwareSnapshot`, including the profile status and a list of `HardwareNodeReading` records with path, existence, read/write access checks, and observed value.

The writable field means only that the current process's access check reports writable. It is not a write test and does not guarantee that a write would be accepted by the kernel driver.

## Still deferred / not enabled

- No CPU voltage, thermal-disable, charge-current, or unsupported vendor tunable writes are enabled.
- Unverified cpuset masks and CPU hotplug are deliberately excluded from the official A55 mode path.
- The former independent 2.5-second adaptive writer is restore-only; the original Scene ModeSwitcher is the single owner of CPU/GPU mode writes.
- Do not interpret GPU utilisation as a percentage until a validated source and unit are identified.
- Do not label an unknown thermal zone as CPU, GPU, battery, or skin.
- Do not map CPU policy indices to efficiency/performance clusters until the runtime topology is captured.
- Before the A55 hardware profile is finalized, request a fresh read-only device capture from the user. Historical values in the draft are not defaults.


## Runtime diagnostics screen

- Added an A55-only navigation entry and `ActivityA55Hardware`.
- The entry is hidden unless Android Build identity matches Samsung `SM-A5560`.
- The screen invokes the read-only backend on a background dispatcher and shows the collected Build identity, node paths, values, and read/write access checks.
- The report text is selectable so it can be copied for later validation.
- The two quick-mode buttons delegate to Scene's existing `powersave` and `fast` modes; the third selects `balance`. They do not start an independent scheduler. The screen still labels writable access checks as checks, not proof of accepted writes.


## CPU-load sampling

- The A55 diagnostic probe now samples `/proc/stat` twice, 250 ms apart, using read-only commands.
- Per-core busy percentage is calculated from counter deltas; idle and iowait are excluded from busy time.
- The aggregate `cpu` line and each available `cpuN` line are displayed separately.
- Online/present CPU topology files are also probed rather than assuming a fixed core count.
- GPU load is explicitly shown as unavailable until a trustworthy Xclipse driver counter and its units are validated. GPU clock and governor candidate nodes remain separate from utilization.


## Additional CPU / SoC diagnostics

- Added read-only probes for `/proc/cpuinfo`, `/proc/loadavg`, CPU and I/O PSI, and optional `/sys/devices/soc0` identity files.
- These are diagnostic observations only; absent SoC properties are reported as missing, not replaced with inferred values.
- CPU load percentages come from the separate two-sample `/proc/stat` delta calculation. Load average and PSI remain supporting context rather than being mislabelled as CPU utilisation.


## A55 GPU clock unit handling

- Corrected only the SM-A5560 path that reads `/sys/kernel/gpu/gpu_clock`.
- The formatter reads the live `gpu_freq_table` and selects Hz, kHz, or MHz scaling from the table's numeric range before returning a MHz value.
- If the table is missing or its unit cannot be identified, the UI shows an unknown marker rather than silently truncating digits.
- All other GPU families keep the original Scene4 frequency formatting path unchanged.


## DDR identity

- Added an optional read-only hexadecimal probe for `/proc/device-tree/memory/ddr_device_type`, using `od` so the binary device-tree value is not sent through raw `cat`.
- The value is preserved as raw hexadecimal. It is not mapped to a DDR generation until the A55 device-tree encoding is verified on the actual phone.


## GPU control isolation

- The existing GPU control page now recognizes Xclipse on the exact SM-A5560 profile and reads its live frequency/governor tables.
- Min/max frequency setters accept only entries from the live `gpu_freq_table`, check the paired bound, snapshot the current node value, verify node write access, write once, read back, and attempt to restore the snapshot if verification fails.
- Governor setter accepts only values from `gpu_available_governor` and uses the same snapshot/read-back/rollback pattern.
- The existing generic setters keep their public signatures and route to these A55-safe setters when the target adapter is detected. Other GPU families retain their original code path.
- Legacy cached Adreno shell commands are never replayed on A55. When a user explicitly applies an A55 structured CPU profile or enables its apply-on-boot option, the stored GPU min/max/governor fields are routed through the live Xclipse allowlist, paired-bound, write-access, read-back and rollback checks.
- A55 GPU utilization remains unavailable in the home percentage chart until the raw driver counter's unit and sampling semantics are validated.


## A55 GPU controls in the existing CPU/GPU settings page

The original Scene4 GPU settings page previously recognized only Adreno and Mali. The adapter now also recognizes the exact SM-A5560 profile when the live `gpu_freq_table` and `gpu_governor` nodes are present.

- Frequency choices are taken from the live `gpu_freq_table`.
- Governor choices are taken from the live `gpu_available_governor`.
- Current minimum, maximum, and governor values are read from `gpu_min_clock`, `gpu_max_clock`, and `gpu_governor`.
- Each control is enabled only when the corresponding node exists and the Root shell's `[ -w ]` access check passes. This is an access check, not proof that the kernel will accept the write.
- A manual min/max change must be a value from the live frequency table and must stay strictly below/above the paired current bound. A governor change must be in the live allow-list.
- Before a write, the old node value is captured. The requested value is written once, read back, and compared. A mismatch triggers an attempt to restore the captured value. No `chmod` is issued.
- Raw saved Adreno/Mali shell commands are never replayed onto Xclipse. Explicitly applied structured CPU profiles may carry the existing GPU profile fields; those values are passed through the A55 Xclipse setters and live checks before any write.
- The generic Scene4 GPU API signatures remain available; non-A55 code paths are unchanged. Direct Adreno power-level API calls are no-ops on A55.

**Still unverified on hardware:** current node write permissions, SELinux acceptance, kernel-side write/read-back behavior, and thermal stability must be tested on the actual SM-A5560. Until then, keep GPU controls disabled when the access check fails and do not infer that a control is safe merely because it appears in the UI.


## Final repository/build status (2026-12-28)

- Selective Scene5 backport and the guarded SM-A5560/Xclipse integration were merged into `main` via commit `5da7e708643d6cdb095bb01cfc99a0f317022f65`.
- Merged feature head: `0298ef2e6dfe3fbda855259747c46e2c7f9d7b96`.
- GitHub Actions run #64 (`52203437556`) completed successfully, including `:app:assembleDebug` and artifact upload.
- APK artifact: `Scene4-A55-debug/app-debug.apk`, 8,145,762 bytes; SHA-256: `f4826827e63c4c093f3c10d82c08bb340af0ab13387d231eb2dfb08735549743`.
- Runtime validation is still pending: obtain a fresh read-only SM-A5560 node/permission capture before enabling any A55 hardware write. Do not treat historical node values as defaults.


## GPU-family isolation hardening

- On exact model `SM-A5560`, `GpuUtils.supported()` now returns only the Xclipse adapter result.
- Adreno and Mali detection explicitly return false for this model, even if a similarly named legacy sysfs directory happens to exist.
- This prevents the original Adreno-only power-level pickers and old vendor setters from appearing on the Xclipse device.
- If the A55-specific GPU node set is absent, the GPU controls are treated as unavailable; the code does not fall back to a different vendor's sysfs path.


## Official Scene mode dispatch on SM-A5560

- The four original Scene mode IDs remain unchanged: `powersave`, `balance`, `performance`, and `fast`.
- The A55 adapter maps requested values to the live CPU policy frequency tables and Xclipse `gpu_freq_table`; it does not assume that a requested legacy frequency exists.
- CPU/GPU targets and governors are written only through the existing Scene mode dispatch path. Unverified cpuset masks and CPU online/offline changes are not part of this adapter.
- The previous independent adaptive service is retained only as a one-shot baseline restorer for migration. Its periodic tuning loop is no longer started, and its controller apply method is disabled.
- The mode report records the selected mode/source and the actual CPU/GPU values read back after application. A mode is not marked successful unless those read-backs match.
- A failed CPU or GPU verification attempts to restore the pre-apply snapshot. Rollback status is reported separately.
- Kernel governors remain responsible for dynamic scaling; Samsung thermal policy is left enabled. The `fast` profile raises the allowed ceiling to the device's live maximum, but does not force every core to remain at peak frequency.
- The current SM-A5560 live tables must be re-read on the device; values from older captures are not treated as permanent defaults.
