# Scene4 A55 Development Handoff

## Repository source of truth

- Repository: https://github.com/billaSDWQA/Scene4
- Active branch: main
- Original upstream reference: https://github.com/helloklf/vtools
- Upstream base: Scene 4.7.3; keep upstream license and attribution.
- Continue editing the existing repository. Do not create a replacement repository or re-import the upstream ZIP for ordinary iteration.

## Build and test

Run from the source directory:

```sh
./gradlew --no-daemon :app:testDebugUnitTest
./gradlew --no-daemon :app:assembleDebug
```

GitHub Actions workflow: .github/workflows/android-build.yml

The CI should run JVM tests before APK assembly and upload the debug APK as Scene4-A55-debug. Always verify that the artifact belongs to the current main commit, not an earlier run.

## Build compatibility constraints

- Android Gradle Plugin: 4.0.1
- Kotlin: 1.4.10
- Java source compatibility: 1.7
- Compile SDK: 30
- Build tools: 29.0.2
- NDK: 23.1.7779620
- CMake: 3.10.2

Keep Java helper code Java 7 compatible. Do not upgrade the legacy build stack as a shortcut for syntax errors.

## Signing and release safety

- The repository's test keystore is used only by the existing debug build so development APK signatures remain compatible.
- The release build type is intentionally unsigned in this repository. Do not reuse the committed test keystore for distribution.
- Production release signing must occur in a separate protected release pipeline with a dedicated private keystore and protected credentials.

## A55 hardware facts available for design only

- Device model: Samsung SM-A5560.
- SoC: Exynos 1480.
- GPU: Xclipse 530.
- Historic user observations include cpufreq policies, an Exynos GPU sysfs family under /sys/kernel/gpu, and prior frequency table values.
- These historical observations are not current proof of node existence, permissions, units, available governors, or safe values.

## Safety invariants

- Exact Samsung + SM-A5560 identity is necessary but not sufficient for write capability.
- Discover current nodes and permissions before enabling any new write route.
- CPU policy matching must use normalized related_cpus; never guess by policy index.
- CPU/GPU values must be checked against live tables and current min/max bounds.
- No chmod on sysfs.
- Every write must be read back; mismatch must attempt rollback and return a failure result.
- A55 must not execute Qualcomm msm_performance, Adreno, legacy HMP/hotplug, or unverified cpuset/thermal paths. Direct Adreno and msm_thermal compatibility APIs are guarded on A55.
- Raw official/imported/outside `powercfg.sh` profiles are blocked on A55; only structured `CpuStatus` profiles may reach the validated A55 backend. Non-A55 script routing remains intact.
- Unknown or malformed inputs fail closed.
- Non-A55 legacy routing and existing public Scene4 APIs must remain intact.
- Uncalibrated GPU utilization remains unavailable, not zero.

## What can be tested without the phone

- Pure input parsing and normalization.
- Shell command construction and rejection of hostile profile values, including POSIX syntax validation with `sh -n`.
- Exact allowlist matching.
- CPU frequency update ordering and range logic.
- Compatibility routing and boot cache selection by source review and host-side tests. Explicitly applied A55 structured profiles use live GPU allowlists and bounds rather than replaying cached raw shell commands.
- Gradle compilation, unit tests, native build and APK packaging in GitHub Actions.

## What still requires the actual SM-A5560

- Current policyN directories and related_cpus / affected_cpus contents.
- Current frequency/governor lists and CPU/GPU writable permissions.
- Actual root execution status and behavior after root session loss.
- Kernel acceptance of each individual write.
- Read-back accuracy, rollback behavior and thermal stability.
- GPU utilization node semantics and units.
- Boot-time mode application on a real device.

## Working method

1. Read the current main branch and latest CI result before modifying anything.
2. Add adversarial test coverage before production behavior changes.
3. Make a narrow change, build and test it, then inspect the exact diff.
4. Preserve source and previous successful artifacts; never wipe the repository/environment to recover from a code mistake.
5. Report hardware-dependent unknowns plainly. Do not describe simulated tests as real-device proof.
