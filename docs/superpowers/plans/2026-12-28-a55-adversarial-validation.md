# A55 Adversarial Validation Implementation Plan

> **For agentic workers:** Implement this plan task-by-task on the existing main branch. Keep every task independently testable and preserve the current repository state.

**Goal:** Add a host-testable A55 safety core and adversarial CI coverage so future hardware changes can be made directly in the existing Scene4 repository.

**Architecture:** Extract pure Java 7 validation and CPU policy command generation from Android-bound classes. Keep kernel reads and writes in the existing adapters, revalidate critical conditions at the shell boundary, and add JVM tests plus a threat-case matrix.

**Tech Stack:** Java 7-compatible helper, JUnit 4, existing Android Gradle Plugin 4.0.1 / Kotlin 1.4.10 / Gradle wrapper.

**Spec:** docs/superpowers/specs/2026-12-28-a55-adversarial-hardware-safety-design.md

## Global Constraints

- Exact A55 route: Samsung + SM-A5560.
- Never treat historical node values as current capabilities.
- No sysfs chmod and no arbitrary profile-supplied shell.
- Keep non-A55 behavior and public Scene4 method signatures.
- Every write is allowlisted, read back and rolled back on mismatch.
- Java helper code must compile with source compatibility 1.7.
- Missing or malformed data fails closed.

## Review Focus

- Malformed related_cpus strings (including ranges, duplicates, negative IDs, overflow and oversized ranges): normalized or rejected, never guessed.
- Malicious profile values (quotes, semicolons, command substitutions, newlines and path traversal): no shell command can be constructed.
- CPU min/max updates near bounds or when bounds change between planning and execution: maintain min <= max or reject.
- Missing/empty/hostile allowlists and disappeared/readonly nodes: no write.
- GPU partial update failure: revert the first changed limit where possible and report failure.

---

### Task 1: Pure-Java A55 safety core and red tests

**Files:**
- Create: source/app/src/main/java/com/omarea/library/hardware/A55PolicySafety.java
- Create: source/app/src/test/java/com/omarea/library/hardware/A55PolicySafetyTest.java
- Modify: source/app/build.gradle (JUnit 4 test dependency)

**Interfaces:**
- parseCpuList(String raw): String[] — accept whitespace IDs and Linux comma/range syntax; return sorted unique decimal IDs; return an empty array for invalid input.
- isValidFrequency(String value): boolean — positive decimal integer, max 12 digits.
- isValidGovernor(String value): boolean — [A-Za-z0-9_-]{1,40}.
- isAllowedValue(String value, String allowList): boolean — exact token match, never substring match.
- planFrequencyWrites(long currentMin, long currentMax, String requestedMin, String requestedMax): String[] — node/value pairs in safe order; empty if current bounds or requested pair are invalid.
- buildCpuWriteCommand(String policyPath, String node, String value, String allowNode): String — empty string on invalid input; otherwise command includes execution-time bound and allowlist checks, snapshot, read-back and rollback.

- [ ] Step 1: Add failing JUnit tests for normal CPU lists, ranges, duplicates, malformed strings, negative IDs, huge ranges, zero/overflow frequencies, invalid governors, exact allowlist matching, and CPU min/max transitions.
- [ ] Step 2: Run ./gradlew --no-daemon :app:testDebugUnitTest; confirm failures are assertion failures for missing helper behavior.
- [ ] Step 3: Implement only the pure helper methods required by the tests, using Java 7 syntax.
- [ ] Step 4: Re-run the same test task and confirm all tests pass.
- [ ] Step 5: Commit the helper and tests.

### Task 2: Integrate CPU policy routing and adversarial shell checks

**Files:**
- Modify: source/app/src/main/java/com/omarea/library/shell/CpuFrequencyUtils.java
- Test: source/app/src/test/java/com/omarea/library/hardware/A55PolicySafetyTest.java

**Interfaces:**
- Keep existing public CpuFrequencyUtils signatures unchanged.
- Replace duplicate A55 parsing/command-building rules with A55PolicySafety.
- Keep policy discovery rooted at /sys/devices/system/cpu/cpufreq/policyN.
- Normalize related_cpus before cluster matching; do not use index-only mapping.

- [ ] Step 1: Add tests that assert generated commands reject path traversal, unexpected node names, quote/semicolon/newline payloads, and only accept CPU policy node names.
- [ ] Step 2: Run the focused JVM tests and confirm the new assertions fail before integration.
- [ ] Step 3: Route A55 cluster parsing, frequency/governor validation, write ordering and command generation through the helper.
- [ ] Step 4: Run JVM tests and :app:assembleDebug.
- [ ] Step 5: Commit the CPU adapter integration.

### Task 3: Close Xclipse GPU allowlist and partial-update gaps

**Files:**
- Modify: source/app/src/main/java/com/omarea/library/shell/GpuUtils.java
- Modify: source/app/src/main/java/com/omarea/store/CpuConfigStorage.kt

**Interfaces:**
- Preserve existing public GPU methods.
- Restrict writes to the existing fixed A55 nodes: gpu_min_clock, gpu_max_clock, gpu_governor.
- Recheck the current GPU table/governor list inside the privileged command before writing.
- Preserve read-back and rollback. When applying a saved profile, roll back the first bound if the second update fails.

- [ ] Step 1: Add tests for GPU value allowlist edge cases and min/max ordering using the shared pure helper where possible.
- [ ] Step 2: Run focused tests to verify the expected adversarial cases fail.
- [ ] Step 3: Make the shell-side GPU allowlist and bound checks explicit; keep unsupported GPU capabilities inert.
- [ ] Step 4: Run the full JVM test task and debug APK assembly.
- [ ] Step 5: Commit the GPU hardening.

### Task 4: CI test gate and handoff evidence

**Files:**
- Modify: .github/workflows/android-build.yml
- Create: docs/A55_ATTACK_SIMULATION_MATRIX.md
- Create: docs/A55_DEVELOPMENT_HANDOFF.md

- [ ] Step 1: Add an attack matrix with inputs, attack surface, expected rejection/rollback, test coverage and live-device-only residuals.
- [ ] Step 2: Add a handoff record with repository, branch, source of truth, build command, test command, constraints and known unverified hardware facts.
- [ ] Step 3: Update CI to run :app:testDebugUnitTest before :app:assembleDebug.
- [ ] Step 4: Run the full workflow and verify the uploaded APK belongs to the final main SHA.
- [ ] Step 5: Review API compatibility and non-A55 branches, then commit final documentation/workflow changes.

## Verification

- ./gradlew --no-daemon :app:testDebugUnitTest
- ./gradlew --no-daemon :app:assembleDebug
- GitHub Actions: test task and APK artifact must both succeed on the same commit.
- Inspect the final main tree and latest workflow run before reporting delivery.
