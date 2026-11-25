# Arc Emulator — DS investigation and diagnostics development report

Generated audit and verification files referenced below are archived locally and excluded from Git.

> Follow-up: see BUILD_AUDIO_RECOVERY_REPORT.md for current build/audio/device findings. This document records the initial pass.


29 October 2026. Source target: **1.7.1, build 8**, package **com.blinkchase.arc**.

## Outcome and release status

Persistent diagnostics, Android exit recovery, a Diagnostics Settings page and several evidenced frontend repairs have been implemented. The Fold-specific root cause remains **unconfirmed**. This is **not yet a device-verified or packaged diagnostic release**.

The normal Gradle build fails in this environment before Android source compilation, including on the initial baseline. Cached Gradle also fails through a separate entry point and with a second JDK. No new APK is delivered; the existing APKs in `app/build/outputs/apk/` predate this work and must not be mistaken for it.

No device is attached to ADB, and no 16 KB test environment was available. No claim is made that this was run on SM-F976B, another phone, or an emulator.

## 1. melonDS identity and installed-core findings

| Question | Evidence / answer |
|---|---|
| Which implementation does Arc's downloader select? | Legacy `melonds`, catalogue ID `melonds_libretro_android`. DeSmuME is also supported. There is no separate production melonDS DS catalogue entry or migration. |
| What is the actual installed tester binary/version? | **Unavailable in this checkout.** No melonDS `.so` is bundled here and no attached tester device is accessible. `0.9.5` was a catalogue literal, not verified `retro_get_system_info` output. |
| How will the diagnostic build identify it? | Before loading, records the selected filename, ELF class/machine/LOAD alignment and SHA-256. After `dlopen` and symbol/API validation, records `library_name`, `library_version`, supported extensions and `need_fullpath` directly from `retro_get_system_info`. |
| Source | `CoreManager.MANIFEST_URL` points at the Arc GitHub raw manifest. Fallback uses the official Libretro rolling Android nightly URLs. Legacy fallback first tries `melonds.so.zip`, then its `_libretro_android.so.zip` spelling. |
| Installation/loading | Download/extract into private `files/cores`; manually imported files also go there. Core selection prefers a saved selection, then the platform list (currently DeSmuME before melonDS), then matching installed files. JNI dynamically loads the resolved path with `RTLD_NOW | RTLD_LOCAL`. |
| Can the existing file be verified against a release? | Not from a label. The rolling downloader does not pin a release checksum or preserve installation provenance for these cores. The new SHA identifies the observed bytes; it does **not** prove a particular release. |
| Can different versions coexist? | Different filenames may coexist/import, but the current updater overwrites the same core-ID destination. There is no formal version namespace or save-isolated version switcher. |
| Catalogue repair | Both fetched catalogue results and fallback metadata now identify legacy melonDS and direct users to runtime Diagnostics for actual version verification. |

melonDS DS merits a separate opt-in evaluation. It supports Android ARM64, but a newer name does not establish Android hardware rendering support. Its documented Android build configuration differs from desktop OpenGL builds. Libretro documents legacy savestates as incompatible and cartridge-save migration as a separate operation. **No core or save migration has been performed.** See the separate Stage E plan.

## 2. Complete startup trace

1. `MainActivity.ArcApp` selects a game, remembers the selected core preference, resolves private/bundled filenames and checks architecture.
2. `GameScreen.startGameLoading` invokes `GameLoader` on an IO coroutine after a surface is available.
3. `GameLoader` stops the previous session before creating a new diagnostic session. A still-running/wedged core prevents another launch in that process.
4. Filesystem or SAF content is opened. `SafRomStorage` copies provider content to a private staged file, checks known size, finalizes by rename and keeps the staged path available. Arc does not retain a transient provider stream as the native ROM handle.
5. Empty/unreadable files are rejected. `.nds` files receive structural header/section-bound checks. These checks do not prove dump authenticity or arbitrary game compatibility. Non-`.nds` containers are not declared valid DS ROMs merely by these checks.
6. System/save paths are configured before the core is loaded. DS missing optional BIOS is allowed; existing zero-filled or structurally invalid optional files produce an actionable message without deleting them.
7. The chosen native file is fingerprinted and its ELF metadata recorded. An incompatible or invalid architecture is rejected before executing it.
8. JNI calls `LoadCore`; a durable checkpoint precedes `dlopen`. Loader constructors and dependencies can fail here before any Libretro call.
9. Required symbols and `retro_api_version` are checked before callbacks are registered. Library-reported system identity is recorded; catalogue metadata is not substituted for it.
10. Environment/video/audio/input callbacks are registered with begin/success checkpoints. Registration can itself invoke environment requests; system-directory strings have stable native ownership.
11. An 8 MiB native emulation pthread runs `retro_init`, with begin/success checkpoints. This stack size already existed and is not evidence of the Fold cause.
12. Environment callbacks provide options, directories, logging, graphics negotiation and input capabilities. Effective queried options are persisted. DS hardware requests are currently rejected by the existing software-only frontend policy.
13. `need_fullpath` decides whether to pass an on-disk path or an in-memory buffer. In-memory reads now check allocation and complete-read success. Buffer lifetime covers `retro_load_game`, as the base Libretro contract requires; the frontend does not advertise persistent-content overrides.
14. `retro_load_game` has begin/success markers. A failed load is handled as a startup error; PCSX2's Software/Vulkan retry is now restricted to PCSX2.
15. Successful content load negotiates graphics/context reset, controller type and AV geometry/timing. Actual hardware/software/Vulkan state is recorded after load.
16. The loop waits for a valid window, responds to surface invalidation/settled resize, and enters `retro_run` with a durable first-run checkpoint.
17. First completed `retro_run`, first video callback/presentation and first audio batch are recorded once. Normal per-frame logging is not persisted by the native sink.
18. The emulation thread owns `retro_unload_game`, initialized-core `retro_deinit` and `dlclose`. Teardown begin/success markers are recorded. A failed bounded stop never authorizes unloading a still-running core.

Fatal native faults can originate from a core, loader, dependency, graphics driver or frontend. A checkpoint bounds the last operation, not the owner of a fault. Android's native crash handling is now left intact so a tombstone can identify the crashed thread and stack.

## 3. Confirmed defects and implemented repairs

| Defect demonstrated in source | Repair | Verification limit |
|---|---|---|
| `GameLoader.setupSystemDirectories` manufactured all-zero BIOS7, BIOS9 and firmware dumps and copied them into the root system directory. Presence of these files could cause a core to treat placeholders as supplied firmware. | Removed fabrication. Missing optional files stay absent. Detect zero-filled/wrong-size existing files and show how to replace or move them. Nothing is deleted automatically. | Structural/placeholder tests pass; actual tester files unavailable. This is not proof that placeholders caused its crash. |
| Software `VideoRefreshCallback` copied a raw window pointer under the mutex, then used it after unlocking while destruction could release it. | Retain/release the window and serialize software-window geometry/access against replacement/destruction. Repeated binding now releases the previous owned reference and avoids rebinding the identical window. | C++ syntax validated; display-transition/device stress remains pending. |
| Software frame copying trusted dimensions, pitch, actual buffer extent/format and a hardware-framebuffer sentinel. | Validate frame bounds, pitch/overflow, sentinel and returned buffer properties before copying. DS screen swap is restricted to DS/even split frames. | Runtime invalid-frame and surface tests remain pending. |
| JNI “force reset” branches cleared wedged state and unloaded a core despite a failed thread stop. | Refuse replacement/re-entry; require closing and reopening Arc after an unresponsive core. Stop timed-out startup without unsafe forced unload. | Source evidence and syntax checks; live hung-core reproduction pending. |
| Native SIGSEGV/SIGBUS handlers jumped out of arbitrary core/C++ frames; another state-load handler made faulting memory RWX and resumed. This bypassed normal crash handling and could leave resources/locks inconsistent. | Removed these handlers. Retained timing instrumentation around core calls. Fatal faults now use Android's normal handling. | Some formerly swallowed core failures may now terminate the process and become observable. Device behavior must be verified. |
| Required Libretro functions/API compatibility were not collectively validated; unload could deinitialize a core never initialized. | Validate required interface before callback registration; track successful initialization before `retro_deinit`; propagate `dlerror` details to the load error. | No actual invalid `.so` was executed on Android here. |
| Vulkan fallback was triggered for any failed core load when the global PS2 preference was enabled. | Restrict deinit/reinit renderer retry to PCSX2. | Other consoles no longer take this unrelated failure path; device regression checks pending. |
| DS layout setters modified the core's option map from UI/IO threads while emulation could read it. | Keep presentation changes on the atomic swap flag, serialize layout-string updates, and stop modifying the emulation-owned map from these setters. | Runtime layout/touch verification pending. |
| Core log deduplication used shared mutable state without synchronization. | Serialize that state and preserve Debug/Warning severity. | Syntax validated; multithreaded core stress pending. |
| Logging cleared Logcat and retained only a current-process memory buffer. | Stop clearing Logcat; add independent durable app-private sessions/checkpoints and use Logcat only as supplementary live detail. | Real native-death/reopen recovery still requires device validation. |

Unsupported hardware context types are now explicitly rejected rather than accepted without frontend support. DS hardware rendering remains intentionally unavailable in this pass; there is no speculative Vulkan/device-specific workaround.

## 4. Native architecture and memory-page audit

`tools/audit_native_libraries.py` reads ELF program headers, architecture, dependencies, GNU build IDs and SHA-256 without executing a library. It also handles APK entries and distinguishes compressed packaging from uncompressed ZIP data alignment. GNU `readelf -h -lW -d -n` independently inspected the local libraries. Evidence is in `native-library-audit.json` and the explicitly **pre-existing** `baseline-apk-native-audit.json`.

| Artifact | Observed finding |
|---|---|
| Bundled ARM64 `libc++_shared.so` | AArch64, NDK r25b note, all LOAD alignment `0x1000`. Build ID `a59088f9640cd272bc9542d94dc84a0c88afd558`; SHA-256 `73a8cb7f0529d2dcc22089c6cf30c86383d708451ecfafe1cd6ecc4f0e661df2`. Requires a validated rebuilt/replacement runtime for native 16 KiB compatibility. |
| Existing ARM64 frontend build artifact | LOAD alignment `0x4000`; this is a baseline artifact, not a newly linked build. |
| Frontend source configuration | Existing NDK r28 environment plus an explicit 16 KiB linker alignment option and GNU build ID are now specified. Release native debug symbols requested as FULL. A successful new native link/package is still required. |
| Bundled x86-64 `libc++_shared.so` | 16 KiB-aligned ELF. |
| Other actual x86-64 bundled cores | Nine have 4 KiB LOAD alignment. They require rebuilt/replaced artifacts for native 16 KiB support; changing ZIP alignment cannot repair ELF/JIT assumptions. |
| `x86_64/libparallel_n64_libretro_android.so` | **Actually ARM64**, despite its directory. Existing packaging defect; left unchanged in this DS pass. Architecture preflight rejects it for an x86-64 process. |
| Installed tester melonDS | File, dependencies, build ID, alignment and JIT/page-size assumptions unverified because its bytes/source build are unavailable. The new launch-time diagnostics records the accessible facts. |
| `libpenguin.so` | Not a dependency of the audited bundled libraries. The tester core's dependency table is unavailable; the supplied message alone does not establish a cause. |

The manifest's existing page-size compatibility setting, native extraction and pointer-tagging settings were not changed. `useLegacyPackaging=true` / `extractNativeLibs=true` means libraries are extracted; native ELF alignment still matters. The manifest is not evidence that every downloaded core is 16 KiB compatible.

Runtime page size is read with `Os.sysconf(_SC_PAGESIZE)` and native `sysconf(_SC_PAGESIZE)`; no Android-version/model inference is used. An aligned ELF does not establish safe JIT executable-memory allocation or the absence of hardcoded 4 KiB assumptions in an unavailable core.

The ARM64 C++ runtime and unrelated core binaries were not replaced without a device compatibility baseline. Therefore **full 16 KiB compatibility is not achieved** by this source pass.

## 5. Diagnostic implementation

- App initialization installs persistence and a chained uncaught-Java handler before `MainActivity` initializes native libraries.
- UUID session ID, PID/process identity, start/end times, app version/build, ABI, device/display snapshot and session state are stored in atomic metadata.
- Session-owned Kotlin JSONL and native timestamped/severity/PID/TID journals are stored under `noBackupFilesDir/diagnostics`, outside cloud/device backup and user ROM directories.
- Critical native checkpoints are synced and also written using temporary-file/rename checkpoints. The last attempted operation and the last successful checkpoint are retained independently of journal rotation.
- Actual core identity, effective queried options and renderer/GPU information where available have separate bounded snapshots so routine log rotation does not erase them.
- Up to 12 records; each native/Kotlin journal has a 256 KiB active segment and one rotated segment. Individual Android raw traces are capped at 2 MiB. Routine Kotlin writes use a bounded single-worker queue; clear-history invalidates queued records so old logs cannot repopulate the cleared history.
- Android API 30+ exit history is correlated by process name, PID, session ID from the process-state summary, and session time bounds. PIDs alone are insufficient. Summary payloads are small ASCII identifiers with no title/path, throttled for ordinary checkpoints; session-boundary updates are rare.
- Native crashes, Java crashes, ANRs, low-memory termination, deliberate/system exits and unverified unfinished sessions have distinct labels. A missing exit record never becomes an invented native crash. Completed game sessions are not retroactively blamed for later idle-process death.
- Android trace streams are retained where available. On API 31+, native traces are protobuf tombstones; a bounded parser extracts signal, fault address when supplied, crashed TID and a limited frame list including library/function/build ID. Original bytes remain separate. ANR text/raw traces can also be retained.
- Stack frames are **not symbolicated** by Arc. Platform-provided names are displayed as supplied. Matching symbols for downloaded third-party cores have not been obtained.
- Readable exports redact private storage/SAF paths, common credential fields and email addresses. Local game labels are kept in separate local files and scrubbed from readable exports. Raw Android traces are never attached by default.
- ZIP report contains readable `report.txt`, `logs.txt`, and optionally consented original `raw/.../tombstone.pb` or `trace.txt`. FileProvider exposes only the dedicated diagnostic share-cache directory with temporary URI grants.
- No upload service, root, USB debugging, `READ_LOGS` permission or crash signal handler was added. Existing app permissions were not expanded for diagnostics.

## 6. Diagnostics UI

Settings → Diagnostics (and the existing Logs entry) opens a Compose page using existing Arc cards/header/theme. It provides Recent Session, local game label, actual core information, last operation and last success, classified history with inspectable details, current device/ABI/page/display information, installed-library audit, detailed local logs, report export, legacy library checks and confirmed history clearing.

Export has a default-off raw-trace checkbox and a sensitivity explanation before the Android share sheet. Missing tombstones have an ordinary unavailable state. The interface does not label a checkpoint as a diagnosed cause.

Clear history is confined to diagnostics storage and the share cache. Current-process identification remains so later deaths can be correlated; no ROM/save/core/settings reset is used. Some raw trace information may be absent, oversized, overwritten by Android or undecodable; those conditions are reported without requiring it for the readable report.

## 7. Files changed

All paths below are relative to `android-app/`. The complete exact path list is in `changed-files.txt`.

| Files | Purpose |
|---|---|
| `app/build.gradle.kts` | Version 1.7.1/build 8; BuildConfig generation; FULL release native symbols. No application ID/signing identity change. |
| `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/diagnostic_paths.xml` | Early Application initialization; private diagnostic FileProvider. |
| `app/src/main/java/com/blinkchase/arc/ArcApplication.kt` | Process-level diagnostics initialization. |
| `.../DiagnosticPolicy.kt`, `.../Diagnostics.kt` | Classification, correlation rules, redaction, persistence, recovery, retention, export/share and device/core inspection. |
| `.../DiagnosticsScreen.kt` | Settings Diagnostics page and consent/clear/detail flows. |
| `.../NativeLibraryAudit.kt`, `.../TombstoneSummary.kt` | ELF inspection and bounded native trace summaries. |
| `.../DsFirmwareValidation.kt`, `.../DsContentValidation.kt` | Non-destructive optional-firmware and structural `.nds` preflight. |
| `.../GameLoader.kt`, `.../MainActivity.kt` | Session lifecycle/startup integration, startup preflight and safe stop/restart behavior. |
| `.../CoreManager.kt`, `.../Screens.kt` | Honest melonDS metadata and Diagnostics/Logs navigation, dynamic version label. |
| `.../LogManager.kt`, `.../Utils.kt` | Persistent logging integration; preserve Logcat evidence and prevent duplicate native/frame capture. |
| `app/src/main/cpp/diagnostics.h`, `diagnostics.cpp` | Bounded native sink, critical checkpoints and identity/options snapshots. |
| `app/src/main/cpp/arc_common.h`, `arc_common.cpp` | Shared logging macros and thread-safe core log deduplication/severity. |
| `app/src/main/cpp/core.h`, `core.cpp` | Required-interface checks, initialization lifecycle tracking, load/read validation, checkpoints, timing and removal of unsafe signal recovery. |
| `app/src/main/cpp/native-lib.cpp` | JNI diagnostics, refusing wedged-core re-entry, window reference ownership and DS layout synchronization. |
| `app/src/main/cpp/video.cpp`, `audio.cpp` | Safe software buffers/window lifetime and first-output milestones. |
| `app/src/main/cpp/environment.cpp` | Effective-option capture, supported context/pixel-format validation, orderly shutdown and renderer audit. |
| `app/src/main/cpp/CMakeLists.txt` | Diagnostic source, 16 KiB alignment and build ID flags. |
| `app/src/test/java/com/blinkchase/arc/DiagnosticsRegressionTest.kt` | Classification, correlation, privacy, BIOS/ROM/ELF and tombstone regression tests. |
| `app/src/androidTest/java/com/blinkchase/arc/DiagnosticStorageTest.kt` | Device-side atomic checkpoint/export/retention/data-isolation test, written but not run. |
| `tools/audit_native_libraries.py`, `diagnostic-review/*.json`, this report and `GRAPHICS_PERFORMANCE_PLAN.md` | Repeatable binary audit, evidence and delivery/Stage E documentation. |

## 8. Verification and build limitations

- Existing 27 JVM tests and 9 new diagnostic regression tests: **36 passed** through the independent JUnit runner; see `verification-results.txt` for the executed result. The Gradle test task itself remains blocked by the environment failure below.
- Changed Kotlin/Compose sources are compiled separately with Kotlin 2.4.10, the Compose compiler plugin, Android 37.0 headers and cached project dependencies. The independent check uses existing unchanged app classes for dependencies and a temporary version-only BuildConfig stub. This is useful source verification, **not a full Gradle Android build**.
- Native sources receive Android ARM64/x86-64 syntax checks using the installed Clang with the project's NDK sysroot/compile arguments. This does not link native binaries or prove runtime behavior.
- ELF ABI/alignment/dependency/build-ID auditing completed without loading cores; APK parsing applies only to the explicitly pre-existing baseline APK.
- Initial wrapper invocation attempted to fetch Gradle and failed with `SocketException: Permission denied: getsockopt` despite offline task mode (the wrapper prepares its distribution first).
- Direct cached Gradle 9.7.1 reached generated version-catalog accessor compilation and failed with `GeneratedClassCompilationException`, caused by `AccessDeniedException` in JDK ZipFileSystem closure on Gradle jars. A local temporary distribution copy and Android Studio JBR reproduce that environment failure.
- Direct NDK build also encounters `clang++.exe: Permission denied`; the independent installed-Clang syntax check succeeds. Existing Gradle/CMake/package configuration was not replaced to hide these failures.
- Instrumentation, real Java/native crash/reopen recovery, share-sheet grants on-device, unsupported-renderer startup tests, fold/rotate stress, audio output, cartridge-save/state behavior and multi-console gameplay remain **not run**.
- No debug crash trigger was added to release builds, and no intentional crash was performed on the user's machine/device.
- Release signing is not configured in this checkout; the existing release artifact is unsigned. Source keeps the package and signing configuration unchanged. A tester APK must be built/signed with the same certificate as their installed app for an in-place update. Do not uninstall or clear data to work around a signature mismatch.

On a functioning local Android toolchain, run `gradlew.bat :app:testDebugUnitTest :app:assembleDebug` with the existing JDK configuration, then run the instrumentation test on a disposable device. Expected debug output: `app/build/outputs/apk/debug/app-debug.apk`. That path currently contains an **old** artifact, not this pass's build.

## 9. Unverified hypotheses / remaining risks

- The two supplied export summaries have successful ROM scanning and do not identify a fatal event or a complete melonDS launch. The 2256×2504 export contains Adreno/Vulkan errors; the 1080×2520 export does not capture the equivalent error. These may be post-restart logs. Neither proves outer-display success/failure, actual DS rendering API, page size or `libpenguin.so` involvement.
- The surface lifetime race, fake optional BIOS, native dependency/alignment, core-internal failure, JIT behavior, system termination or another startup operation remain possible explanations for the Fold symptom. **No single one is declared the root cause.**
- Old generated placeholder system files remain on existing installations until the user supplies valid dumps or moves the invalid files. The preflight can change a previously crashing/undefined boot into a readable startup error; it does not silently replace user firmware.
- A corrupt image can pass structural checks. Firmware checks detect obvious size/zero problems, not every semantic corruption. Any core can still fail natively; diagnostics is intended to preserve evidence for that case.
- Bounded local logging can drop routine records under load; disk exhaustion or abrupt power loss can prevent writes. Critical synced checkpoints receive stronger persistence than routine records but cannot provide an absolute storage guarantee.
- Raw Android trace availability, schema, signal and names vary by Android/OEM and retention history. Missing symbols prevent development symbolication of third-party core frames.
- Removing signal recovery exposes real faults rather than trying to continue corrupted native state. Existing consoles require device regressions before release.
- The downloader's in-place core replacement and lack of pinned provenance need a separate safe-installer change; no unnecessary core installation/update was performed here.

## 10. Tester procedure without ADB

After building and signing a compatible update and installing it **over** the existing app:

1. Open Settings → Diagnostics. Export a baseline report and confirm the displayed Arc version/build and actual runtime page size.
2. Launch one known-working DS image using the selected melonDS core, first fully unfolded. Record the game title separately if it must be kept out of reports.
3. If Arc closes, reopen it, go directly to Settings → Diagnostics, inspect Recent Session/Crash History and choose **Export Diagnostic Report** before repeatedly retrying games or updating cores.
4. Keep raw traces off for the normal report. If sharing native details is acceptable, make a second export with **Include raw Android traces** checked; then select the recipient/location in Android's share sheet.
5. Repeat the same game/core on the folded outer display. Treat this result as a new controlled observation, not as something established by the earlier 1080×2520 export.
6. If the game starts, test unfold/fold during gameplay, portrait/landscape, background/resume, screen swapping and precise DS stylus taps. Export after any unexpected behavior.
7. Quit normally, reopen Diagnostics and confirm the game is Completed. A later idle/system process termination must not change that completed game into a native crash.

For developer verification: use a disposable 4 KiB emulator/phone and a genuine 16 KiB system; run the storage instrumentation test, normal quit/restart, debug-only controlled process faults from an external development harness, missing trace, low-memory exit correlation and multi-core smoke tests. No existing user data needs to be reset. Match any tombstone Build ID to saved unstripped frontend/core symbols before claiming symbolication.

## Primary references

- Android exit reasons, traces and native protobuf availability: https://developer.android.com/reference/android/app/ApplicationExitInfo
- Process-state summary size/throttling: https://developer.android.com/reference/android/app/ActivityManager#setProcessStateSummary(byte[])
- Native page size and ELF/packaging requirements: https://developer.android.com/guide/practices/page-sizes
- Tombstone schema: https://android.googlesource.com/platform/system/core/+/refs/heads/master/debuggerd/proto/tombstone.proto
- Legacy/new core behavior and migration: https://docs.libretro.com/library/melonds/ and https://docs.libretro.com/library/melonds_ds/

The separate graphics/performance UI, capability mappings, override storage, presets and implementation order are in **GRAPHICS_PERFORMANCE_PLAN.md**.
