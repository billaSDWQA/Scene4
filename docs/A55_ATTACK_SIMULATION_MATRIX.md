# A55 Attack Simulation Matrix

This matrix is a controlled software test plan. It does not run destructive commands against a real phone. Tests use synthetic strings, synthetic frequency tables and generated commands. The actual kernel/root permission checks remain for an SM-A5560 acceptance session.

| ID | Attack or failure input | Attack surface | Expected safe response | Coverage |
|---|---|---|---|---|
| A55-01 | CPU list contains negative IDs, malformed ranges, empty comma elements or newline markers | related_cpus parser | Reject entire malformed list; never guess a cluster | JVM test |
| A55-02 | CPU list requests an enormous range or excessive input length | related_cpus parser | Bound parsing work and reject out-of-range CPU IDs | JVM test |
| A55-03 | Duplicate or unordered CPU IDs | related_cpus parser | Canonicalize deterministically to sorted unique IDs | JVM test |
| A55-04 | Frequency is zero, negative, decimal, overlong or contains shell syntax | profile and UI input | Reject before command generation | JVM test |
| A55-05 | Governor contains spaces, quotes, newline, semicolon or command substitution | profile and UI input | Reject before command generation | JVM test |
| A55-06 | Allowed token is only a substring of the live allowlist | allowlist matching | Reject; exact token match only | JVM test |
| A55-07 | Policy path contains traversal, unexpected prefix or shell metacharacters | shell command builder | Return no command | JVM test |
| A55-08 | Node or allowlist filename is not one of the fixed CPU policy pairs | shell command builder | Return no command | JVM test |
| A55-09 | Requested CPU minimum exceeds requested maximum | frequency planner | Return no writes | JVM test |
| A55-10 | Both frequency bounds move beyond the current window | frequency planner | Emit writes in safe order, preserving min <= max | JVM test |
| A55-11 | Current CPU bounds are missing, malformed, zero or inverted | live policy reader | No frequency write | Adapter behavior; host test pending |
| A55-12 | Live allowlist changes between UI validation and write | privileged write boundary | Re-read allowlist immediately before write; reject if no longer allowed | Shell contract assertion; live race remains |
| A55-13 | Policy directory disappears after discovery | privileged write boundary | Node existence check fails; no write | Live-device test pending |
| A55-14 | Write permission is revoked or kernel rejects sysfs write | privileged write boundary | Return denied/failed result; no chmod | Live-device test pending |
| A55-15 | Read-back differs from requested value | write transaction | Attempt restore of saved value and report rollback result | Shell contract assertion; kernel behavior remains |
| A55-16 | Rollback itself is rejected | write transaction | Report rollback failure; do not report success | Live-device fault injection pending |
| A55-17 | Saved profile contains old cached shell from Qualcomm or HMP device | boot/apply cache | A55 path must rebuild from structured settings and never replay legacy shell cache | Source-path review + integration test pending |
| A55-18 | Saved CPU profile has fewer clusters or extra clusters | profile apply | Apply only matched, verified clusters; do not index past discovered policies | Source-path review; JVM adapter test pending |
| A55-19 | GPU governor/frequency is removed from live table after UI selection | Xclipse write boundary | Recheck live allowlist/table and reject stale value | Shell-side test pending |
| A55-20 | GPU min update succeeds but max update fails | saved GPU profile apply | Attempt to restore prior min; report partial failure | Logic review; injected adapter test pending |
| A55-21 | Root availability flag is stale or root process disappears | discovery / writes | Current command failure is authoritative; never infer write success from cached root flag | Live-device test pending |
| A55-22 | Device identity resembles A55 but model is not exact SM-A5560 | device routing | Do not enter A55 backend; preserve legacy route | Existing route review; JVM identity test pending |
| A55-23 | Candidate GPU utilization node exists but units are unknown | telemetry | Report unavailable; never invent a percentage | Source review |
| A55-24 | Non-A55 device loads normal CPU/GPU profile | compatibility facade | Existing legacy path remains unchanged | Regression/build test pending |
| A55-25 | Root is denied on first probe, then granted later | CPU/GPU capability cache | Empty/negative discovery must not be cached permanently | Source-path review; live root transition pending |
| A55-26 | Legacy extension directly calls public Adreno power-level setters on A55 | public GPU compatibility API | Return without emitting KGSL/Adreno writes | Source-path review; API invocation test pending |
| A55-27 | CPU stat contains malformed counters, duplicate core rows or counter reset | CPU telemetry parser | Ignore malformed rows and reject ambiguous/reset samples; never emit out-of-range percentages | JVM test |
| A55-28 | Node payload contains KeepShell transport delimiter characters | root shell transport | Sanitize payload before it reaches transport marker parser | Source-path review; synthetic parser test pending |
| A55-29 | Generated CPU/GPU transaction has malformed shell syntax | privileged command generation | Reject malformed scripts before a device test; validate with POSIX shell parser | JVM test using sh -n |
| A55-30 | CPU policy inventory misses an online CPU or maps overlapping CPUs | cpufreq discovery | Do not cache or apply a partial/ambiguous cluster topology | Source guard; live inventory pending |
| A55-31 | Direct legacy msm_thermal API is invoked on Exynos A55 | public thermal compatibility API | Return unsupported/empty and emit no Qualcomm write | Source-path guard; direct invocation test pending |
| A55-32 | Legacy Adreno power-level API is called by an extension on A55 | public GPU compatibility API | Return without reading or writing KGSL nodes | Source-path guard; direct invocation test pending |
| A55-33 | Active/conservative/imported/online/outside raw powercfg profile is selected on A55 | mode switching and boot | Block raw script execution; allow only structured CPU/GPU profiles | JVM helper test + source-path review |
| A55-34 | A55 custom profile includes stale CPU topology or legacy thermal/cpuset fields | saved structured profile | Apply only current matched CPU policies and verified Xclipse fields; ignore legacy fields | Source-path review; live-device pending |

## How to interpret results

- **JVM test** means deterministic host-side behavior is asserted in the app module without Android hardware.
- **Shell contract assertion** checks generated command structure, not actual kernel acceptance.
- **Source-path review** is static evidence and is not a replacement for runtime testing.
- **Live-device test pending** requires current node/permission reads from the actual SM-A5560.

No write capability is promoted to hardware-verified status solely because the APK compiles or a generated shell string looks correct.
