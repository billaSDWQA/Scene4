# A55 Hardware Backend — Implementation Notes

**Branch:** `feature/scene5-selective-backport`  
**Target model:** Samsung SM-A5560  
**Expected platform:** Exynos 1480 / Xclipse 530  
**Status:** Read-only discovery scaffold; live-device validation remains pending.

## Implemented

- Added `A55HardwareBackend` behind a separate hardware package; no existing Scene4 tuning entry points are renamed or replaced.
- The profile gate checks Samsung manufacturer + exact model `SM-A5560`. It does not claim that the SoC or GPU is proven solely from the model string.
- CPU cpufreq policy folders are enumerated dynamically. No assumptions are made about policy0/policy4 cluster assignment.
- GPU paths from the old device report are treated only as candidate paths. Existence, readability and writability are probed on each run.
- Thermal zones are discovered dynamically and each zone's own type is returned with its temperature path.
- Memory information and PSI are probed only when present.
- All sysfs/procfs operations are read-only. The backend has no API for writing frequency, governor, thermal, or other node values.

## Current API

`DeviceBuildIdentity` exposes Android Build identity fields.

`A55HardwareBackend.discover()` returns `A55HardwareSnapshot`, including the profile status and a list of `HardwareNodeReading` records with path, existence, read/write access checks, and observed value.

The writable field means only that the current process's access check reports writable. It is not a write test and does not guarantee that a write would be accepted by the kernel driver.

## Deliberately deferred

- Do not enable node writes or automatic boosts.
- Do not interpret GPU utilisation as a percentage until a validated source and unit are identified.
- Do not label an unknown thermal zone as CPU, GPU, battery, or skin.
- Do not map CPU policy indices to efficiency/performance clusters until the runtime topology is captured.
- Before the A55 hardware profile is finalized, request a fresh read-only device capture from the user. Historical values in the draft are not defaults.


## Runtime diagnostics screen

- Added an A55-only navigation entry and `ActivityA55Hardware`.
- The entry is hidden unless Android Build identity matches Samsung `SM-A5560`.
- The screen invokes the read-only backend on a background dispatcher and shows the collected Build identity, node paths, values, and read/write access checks.
- The report text is selectable so it can be copied for later validation.
- It explicitly reports that a writable access check is not a write test. No controls or tuning actions are exposed.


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
- Legacy saved Adreno GPU values are **not** automatically replayed onto the A55 nodes from startup/profile scripts; A55 GPU changes are currently manual and opt-in only.
- A55 GPU utilization remains unavailable in the home percentage chart until the raw driver counter's unit and sampling semantics are validated.
