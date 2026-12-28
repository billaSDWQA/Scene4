# Scene5 Backport Audit — Scene 4.7.3 Base

**Status:** Official 4.7.3 source integrity verified; selected Scene5 improvements, Root module inventory, and A55 diagnostics/Xclipse controls are implemented on the feature branch.  
**Base:** Official Scene 4.7.3 release tag  
**Base commit:** `6c66b8de7d29b19ff3a16cd7bce86cb430717066`  
**Reference branch:** `scene5`  
**Reference commit:** `cfd05478b322ba91c315555b56fea95865efec4d`  
**Reference version string:** `5.0.0 Alpha`

## 1. Comparison result

The upstream `scene4` tree contains 1,845 entries; `scene5` contains 1,881. GitHub's compare endpoint reports the branches have diverged: Scene5 is 79 commits ahead and 9 behind the 4.7.3 release commit. This is not a clean fast-forward upgrade, so a wholesale merge is not appropriate.

## 2. Root and permission flow

### Kept unchanged in Scene5

- `CheckRootStatus.forceGetRoot()` still uses the existing `KeepShellPublic.checkRoot()` route.
- The retry / denied / timeout dialogs remain in place.
- `KeepShellPublic.kt` is identical between the two refs.
- The persistent `KeepShell` root shell implementation is unchanged except for one additive translated-output overload (see section 3).

### Extracted by Scene5

In 4.7.3, `CheckRootStatus.kt` contains both root-status handling and a static `grantPermission(context)` helper.

Scene5 removes that permission-granting helper from `CheckRootStatus` and adds:

- `app/src/main/java/com/omarea/library/permissions/GeneralPermissions.kt`

Scene5's `ActivityStartSplash.kt` calls `GeneralPermissions(activity).grantPermissions()` only when `hasRoot` is true. Its permission stage also moves from a raw background `Thread` to a Main-dispatcher coroutine and chooses root-based vs user-mediated WriteSettings authorization.

**Backport implemented:** Kept the 4.7.3 Root checker and its existing public entrypoints. Added the extracted permission service as a separate class, updated only the permission-stage call site, and retained the existing background-thread startup flow. The rest of the splash activity remains Scene4.

## 3. Shell API addition

Scene5 adds:

- `common/src/main/java/com/omarea/common/shell/ShellTranslation.kt`
- An overload on `KeepShell.doCmdSync(shellCommand, shellTranslation)`

The overload runs the existing command path and translates returned rows through the resource resolver. It does not replace the shell process, root prompt, locking, timeout, or output markers.

**Backport implemented:** Added `ResourceStringResolver.kt`, `ShellTranslation.kt`, and an additive `KeepShell.doCmdSync(String, ShellTranslation)` overload. The original one-argument API and persistent shell implementation remain intact.

## 4. Hardware-related additions in Scene5

Scene5 adds:

- `GpuInfo.java`: obtains OpenGL ES renderer/vendor/version/extensions from a temporary `GLSurfaceView`.
- `HardwareInfo.kt`: caches a platform string from `PlatformUtils` and a DDR type from `DDRUtils`.
- `PowerUtilizationCurve.kt` and related UI / store changes.

These are useful reference points, but they are **not** a complete hardware-control backend:

- `GpuInfo` identifies the GL renderer; it does not read GPU utilization, devfreq, governor, or clock controls.
- `HardwareInfo` does not define an Exynos 1480 / Xclipse 530 node profile.
- Neither file proves that a sysfs node is writable on the A55.

**Backport implemented:** Added the upstream `GpuInfo.java` OpenGL renderer query and connected it to the existing home GPU card. Added a separate `A55HardwareBackend` for live read-only node discovery. The GL renderer string is identification metadata only and is not labelled as GPU load.

## 5. Planned transplant order

1. Import the exact, unmodified 4.7.3 source into `source/` and verify its upstream commit and file inventory.
2. Add `GeneralPermissions.kt` as an additive class; audit call sites before changing any call.
3. Add the translated-shell overload only if its dependency and API checks pass.
4. Port selected Scene5 hardware-identification improvements, without copying broad unrelated UI or device-specific tuning changes.
5. Implement the A55 backend separately and keep it read-only until current device nodes and write permissions are provided and verified.
6. Run a cloud build and inspect the actual compiler output before claiming the port builds.

## 6. Compatibility and safety constraints

- Preserve all 4.7.3 features, screens, extension points, package identity, and licensing notices.
- No mass replacement of Scene4 files with Scene5 files.
- No guessed A55 paths, write permissions, governor names, or frequency limits.
- No automatic SELinux changes or hardware tuning at startup.
- Every hardware write must be opt-in, range-checked, snapshotted, read back, and reversible.

This audit records verified source differences and the intended selective backport. It is not evidence that the source archive has already been imported or that the app has compiled.

## 7. Import integrity check

The first cloud import job completed successfully and created `source/`. A path-by-path comparison against the upstream 4.7.3 Git tree then found one omitted tracked source file: `app/build.gradle`. The reason is that the upstream `source/.gitignore` itself lists `app/build.gradle`, so a normal `git add source` silently skipped it.

The import workflow has been corrected to:
- add any missing upstream files without overwriting existing files (`rsync --ignore-existing`);
- explicitly force-add `source/app/build.gradle`;
- skip the commit cleanly when there is nothing new to add.

The source import is considered complete only after a fresh tree comparison reports no missing or extra paths. A successful workflow run alone is not sufficient proof of a complete import.


## 8. Selective Scene5 backport — first implementation batch

**Implementation branch:** `feature/scene5-selective-backport`

The following Scene5 additions are now staged on the feature branch:

- Added `GeneralPermissions.kt` from the official `scene5` source.
- Updated only the permission-service call in `ActivityStartSplash.kt` to call `GeneralPermissions.grantPermissions()`.
- Kept the Scene4 `CheckRootStatus.grantPermission(Context)` entry point intact for compatibility with any other callers or extensions.
- Kept the Scene4 background-thread permission flow. The Scene5 splash implementation moves this work to `Dispatchers.Main`, while the permission service performs synchronous shell commands; this port deliberately keeps those shell calls off the UI thread.
- Added Scene5's `ResourceStringResolver.kt` and `ShellTranslation.kt`.
- Added an overload `KeepShell.doCmdSync(String, ShellTranslation)`; the original `doCmdSync(String)` signature and shell process implementation are unchanged.

Not included in this batch:

- No wholesale Scene5 merge.
- No changes to root acquisition, SELinux, or the original root prompt.
- No A55 sysfs writes or assumptions about current writability.
- No Scene5 hardware UI or cache behavior copied yet.

Validation still required: cloud Android build and runtime checks on an actual rooted device. This branch is not yet merged into `main`.


## 9. Root WRITE_SETTINGS permission backport

- Added Scene5's explicit `checkPermission`, `setPermissionByRoot`, and `requestPermission` flow to `WriteSettings`.
- Kept the Scene4 public `getPermission` and `setPermission` methods as compatibility aliases.
- Startup now attempts the Root app-op grant only after Root has already been verified. The shell operation remains on the existing worker thread; UI fallback is posted to the main thread.
- Permission success is checked again after the Root command. Failure falls back to the original user-facing settings screen.


## 11. GPU renderer identification

- Backported Scene5's `GpuInfo` OpenGL query and attached it to the existing Scene4 home GPU card.
- The page now displays the GL vendor, renderer string and GL version when the temporary context probe completes.
- The existing GPU frequency/load probes and original CPU/GPU card layout are retained.
- This is identification metadata only. It is not treated as a GPU utilisation sensor, sysfs node, or permission/write capability check.
- The Scene5 Magisk-Modules-Repo downloader is intentionally not copied unchanged: Magisk's original centralized repository was deprecated by the Magisk project, and a GitHub source ZIP is not necessarily a Magisk-installable module package. A replacement should use a maintained, validated catalogue and must never auto-flash a downloaded ZIP.


## 12. Read-only installed Magisk module inventory

- Added a separate `ActivityRootModules` screen and a root-gated navigation entry; original `ActivityMagisk` remains unchanged.
- Reads `/data/adb/modules/*/module.prop` through the existing Root shell session.
- Displays module name, ID, version, author and the standard `disable` / `remove` marker states.
- This first version is strictly read-only. It does not execute module scripts, install ZIPs, touch files, toggle modules or remove modules.
- Scene5's old online module downloader was not carried over because its upstream centralized repository is deprecated and source-code archives are not guaranteed to be installable module packages.


## 13. Root module backend separation

- Extracted provider-specific discovery and module parsing into `RootModuleBackend` and `MagiskRootModuleBackend`.
- The Activity now only renders the backend snapshot; Magisk detection and all Root shell commands run on `Dispatchers.IO`, not the UI thread.
- The shell command no longer uses `exit`, preserving the app's shared persistent Root shell session.
- Provider-specific behavior can be extended with KernelSU/APatch implementations later without replacing the screen or existing Scene4 Root APIs.
- The interface remains read-only: no module installation, execution, disable, removal, or file mutation.


## 14. Current import and backport verification

- Rechecked the source tree against upstream tag `6c66b8de7d29b19ff3a16cd7bce86cb430717066`.
- Upstream tracked blobs: **1,593**.
- Files under `source/`: **1,603**.
- Missing upstream files: **0**.
- Extra files: **10**, all added by this port.
- Changed upstream-path files: **10**, each is an intentional permission, shell API, home GPU identity, navigation, build repository, or manifest/string integration change.
- Upstream `LICENSE` is present unchanged.
- The original Scene4 UI and extension points remain the base; changes are additive except for the narrowly scoped permission call and home GPU identity display.

## 15. Cloud build evidence

- Feature commit `2f38241630a773dd0712f37f043c650535198608` built successfully in GitHub Actions run `52200354776` and uploaded artifact `18010549664`.
- A55 read-only backend-only commit `6d3264926e498daf5e35c6b7a11bfc280c960d94` built successfully in run `52200138672`, artifact `18011273684`.
- These runs validate their exact commit SHAs only. Newer CPU telemetry commits require their own build confirmation.


## 16. A55 Xclipse control integration

- Extended `GpuUtils.supported()` to recognize only the exact Samsung `SM-A5560` when the live `/sys/kernel/gpu/gpu_freq_table` and `gpu_governor` nodes exist.
- The original Scene4 GPU settings UI now shows the Xclipse GPU controls using the live frequency table and governor allow-list. Each min/max/governor control is individually disabled unless its target node passes a read/write access check.
- A55 min/max setters validate the requested value against the live frequency table and reject a min value greater than or equal to the current max, or a max value less than or equal to the current min.
- Governor changes must match a live `gpu_available_governor` entry.
- Every manual A55 GPU write snapshots the previous value, writes without changing node permissions, reads back, and attempts rollback if the result differs. The generic Scene4 setter signatures remain compatible; non-A55 paths retain the original implementation.
- Legacy Adreno/Mali GPU profile replay is skipped on the A55 profile. A55 GPU changes are manual only and are not applied automatically on startup.
- The home GPU frequency uses the live frequency table to infer Hz/kHz/MHz scaling. GPU load is shown as unavailable on SM-A5560 until the driver's raw counter unit and sampling semantics are validated.
- The diagnostic backend remains read-only and reports raw GPU candidates separately from the settings UI.
- No live SM-A5560 hardware write test has been performed in this session; node presence, write permissions, SELinux acceptance, and stability remain pending phone-side validation.

### Latest source build status

- Feature branch head at documentation update: `7f4a050b87bd71071482f3d06ab0bc790dea4895`.
- Android Build has passed on earlier commits including `c34fd4d93f099d405f67e3c9860879389d58a879`.
- The latest branch head must have its own successful CI run before PR #1 is merged into `main`.


## 18. Final merge and current build verification

- Pull request #1 was merged into `main`; merge commit: `5da7e708643d6cdb095bb01cfc99a0f317022f65`.
- Merged feature head: `0298ef2e6dfe3fbda855259747c46e2c7f9d7b96`.
- Latest source commit was built by GitHub Actions run #64 (`52203437556`): all setup, `:app:assembleDebug`, and APK artifact upload steps completed successfully.
- Artifact `Scene4-A55-debug` contains `app-debug.apk` (8,145,762 bytes); locally downloaded APK SHA-256: `f4826827e63c4c093f3c10d82c08bb340af0ab13387d231eb2dfb08735549743`.
- The APK is a debug build. This CI result verifies compilation and packaging only; it does not verify installation, Root authorization, live sysfs writes, SELinux acceptance, rollback, or thermal stability on an SM-A5560.
- Earlier statements in this audit that PR #1 was not yet merged or that the latest commit still needed a build are historical and superseded by this section.
