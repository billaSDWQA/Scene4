# A55 Adversarial Hardware Safety Design

## Intent

Prepare Scene4's Samsung SM-A5560 (Exynos 1480 / Xclipse 530) hardware path for safe first use when the phone becomes available, while making the repository immediately maintainable through its existing GitHub main branch and CI. The absence of a live device must not be hidden: historical hardware observations guide candidate discovery only and do not authorize writes.

## Goals

- Make CPU-policy parsing, value validation, write planning and shell-command construction deterministic and testable on a host JVM.
- Reject malformed or adversarial values before they can enter a privileged shell command.
- Re-check live CPU frequency bounds and allowlists at the write boundary; preserve read-back and rollback behavior.
- Apply the same defense-in-depth principles to Xclipse GPU limits and governors.
- Simulate node disappearance, permission loss, malformed values, stale configuration, partial write failure, and hostile config input in CI.
- Keep the Scene4 source on GitHub main; future work should fetch and modify the existing repository, not recreate or re-download the upstream project.
- Preserve public Scene4 APIs and non-A55 device behavior.

## Non-goals

- Claiming a hardware node is present, writable, or calibrated without current SM-A5560 evidence.
- Enabling speculative thermal, cpuset, HMP, hotplug, GPU utilization, or devfreq controls.
- Changing upstream app architecture, target SDK, bootloader/root assumptions, or unrelated UI.
- Testing actual kernel driver behavior with mocks and presenting it as real-device proof.

## Constraints

- App module: Android Gradle Plugin 4.0.1, Kotlin 1.4.10, Java source compatibility 1.7, compile SDK 30, NDK 23.1.7779620.
- Keep new pure-Java safety code Java 7 compatible.
- No sysfs chmod; no arbitrary shell fragments from saved profiles.
- Exact device routing remains Samsung + SM-A5560; live capability discovery remains a separate gate.
- CPU writes require a validated policy path, exact allowed value, current counterpart-bound validation, read-back and best-effort rollback.
- GPU writes require fixed known node paths, current allowlist validation, read-back and best-effort rollback.
- Missing or ambiguous data fails closed.
- Existing public interfaces and legacy behavior for non-A55 devices must remain intact.

## Approaches

1. Keep all guards embedded in CpuFrequencyUtils/GpuUtils. Few files, but hard to test independently and easy to miss a shell-injection or range edge case.
2. Extract a pure-Java A55 policy safety core and test it with local JVM tests (chosen). Small surface, compatible with Java 7, no device or Android runtime required for parser/planner/command-generation tests. Android adapters remain responsible for reading current nodes and dispatching commands.
3. Build a full fake sysfs/root emulator. More realistic integration coverage, but too much harness machinery before the live node layout is known; reserve for a later stage.

## Design

Introduce a small Java 7 helper under com.omarea.library.hardware for strict CPU-list parsing, numeric/governor validation, exact allowlist membership, safe min/max write ordering, and CPU-policy command construction. It must only accept policy directories under /sys/devices/system/cpu/cpufreq/policyN and a fixed set of CPU policy node names. The generated shell command must re-check the current counterpart bound and allowed-value list immediately before writing, snapshot the prior value, verify the result, and attempt rollback on mismatch.

Route existing A55 CPU code through the helper without changing public method signatures. The A55 cluster list must be derived from normalized related_cpus values; malformed or oversized lists are ignored and never mapped by directory index alone.

For Xclipse GPU, keep the existing fixed node-path adapter, but move allowlist membership checks to the privileged write command to close the gap between UI-side validation and write time. Preserve the existing numeric table/governor filters and verify/rollback.

Add JVM unit tests for hostile strings, malformed policy paths, invalid/duplicate CPU IDs, comma/range/space CPU lists, empty and malformed allowlists, zero/overflow frequencies, min/max boundary transitions, and generated-command invariants. Add an attack simulation matrix that records the expected fail-closed behavior. CI must run JVM tests before assembling the debug APK.

## Acceptance gates

- Hostile strings never produce an executable shell command.
- Policy paths and node names are accepted only from explicit allowlists.
- CPU lists normalize deterministically and malformed/oversized input is rejected.
- Every frequency plan preserves min <= max; writes are emitted in an order that does not cross the live counterpart bound.
- Shell-side checks repeat critical allowlist/range checks at execution time.
- GPU saved profiles cannot cause arbitrary shell writes or partially strand min/max limits without rollback attempt.
- JVM adversarial tests pass in CI, followed by debug APK assembly.
- Non-A55 routing remains unchanged.
- No hardware-write behavior is marked device-verified before live SM-A5560 probing and controlled tests.
