# Arc v1.7.1 build 8 — debug crash testing and recovery

Generated audit and verification files referenced below are archived locally and excluded from Git.

Verified on 30 October 2026. Implementation and build checks are complete; Android process-death and UI interaction checks remain pending. No connected phone was available, and no intentional crash was executed on hardware.

## Initial repository and execution check

Before changing files, `functions.exec` → `tools.exec_command` successfully ran Windows PowerShell commands in `<PROJECT_ROOT>/android-app`, printed `ARC_WINDOWS_EXECUTION_OK`, and read Git status. Git identifies the repository root as its parent, `<PROJECT_ROOT>`.

Earlier BIOS, native safety, audio, scanning, core downloader and diagnostics changes were already present as modified/untracked files. They were preserved. No Git reset, dependency installation, Gradle settings edit, package change, uninstall or application-data clearing was performed.

The initial source inspection found persistent sessions, checkpoints, Java fatal capture, ApplicationExitInfo correlation, retained traces and sanitized ZIP exporting. Diagnostics offered inspection/export dialogs. The requested startup Simple/Advanced popup, acknowledgement and debug crash controls were absent.

## Implemented

- Settings → Diagnostics → Advanced → Developer Testing now offers **Simulate Native Crash**, **Simulate Java Crash** and **Preview Recovery Popup** in Debug builds.
- Real tests require a separate **Crash Arc** confirmation. Cancelling does not arm a test.
- Native testing invokes a Debug-only frontend JNI function containing `std::abort()`. It does not dereference invalid pointers or ask a core to crash.
- Java testing posts an uncaught `IllegalStateException` to the Android main Looper, outside the coroutine's exception handler.
- Before either crash, the existing current session receives an atomically written unique test UUID, requested test kind, timestamp and pre-test checkpoint. The forced process summary retains the existing session ID for Android correlation. If marker persistence fails, the crash is cancelled.
- The in-game Game Menu has the same Debug-only developer section. A confirmed test pauses playback and retains the active session's core, game label and native checkpoints. It does not invoke save, firmware, installation or migration APIs. Unsaved in-memory gameplay can be lost, as stated in confirmation.
- Preview uses transient UI data and writes no incident. Its report actions explicitly export existing diagnostic history.
- Recovery is presented after the main Compose UI mounts. A diagnostic marker identifies a **Diagnostic Test Crash**, while classification continues to depend on Android exit evidence or an observed Java fatal handler. A requested native test alone never becomes a confirmed native crash reason.
- Missing records remain unverified and are retried at startup/resume with bounded delays. A missing tombstone does not prevent recovery. Acknowledgement survives a later Android record and does not delete history.
- Simple mode provides heading, explanation/classification, local game/core context, last checkpoint, only the two Copy Report/Share Report buttons and top-right X. Advanced mode adds technical information and the 2×2 Copy/Share/View Details/Dismiss grid. Choose Advanced recovery popup under Diagnostics → Advanced before opening a preview or starting a test; Simple is the default.
- Copy reads the readable text from the existing sanitized ZIP exporter. Share uses the existing FileProvider exporter with raw traces disabled. Raw traces remain separately consented in Diagnostics.
- Only the newest eligible incident is offered. An acknowledged latest incident does not cause a backlog of old popups. History remains inspectable through Diagnostics.
- Activity saved state carries a process identity. A different process cannot restore the old game route and automatically restart the game. Same-process Activity recreation can retain its navigation.

## Debug/Release exclusion

`src/debug/java/.../DeveloperTesting.kt` contains all controls, confirmation/preview UI and the JNI declaration. `src/release/java/.../DeveloperTesting.kt` is a no-op. CMake includes `src/debug/cpp/debug_crash.cpp` only when `CMAKE_BUILD_TYPE` is exactly `Debug`.

Verification found the abort JNI symbol in all four Debug native libraries and in all four libraries actually packaged in the APK. It was absent from a freshly compiled/linked ARM64 `RelWithDebInfo` library. Fresh Release Kotlin output had no `DebugCrashTrigger` class or testing-action strings. A complete Release APK and Release runtime were not tested.

## Tests and build evidence

| Check | Result |
|---|---|
| Existing and new JVM tests | **77 passed, zero failures/errors** |
| New recovery JVM tests | 10 passed: missing trace/exit evidence, Java fatal evidence, acknowledgement, history, unique subsequent incidents, delayed records, normal exits and process restoration |
| Debug Kotlin/Compose | Compiled |
| Release Kotlin/Compose | Compiled; no-op testing implementation verified |
| Android UI/storage test sources and test APK | Compiled/built; **not executed** |
| Native Debug frontend | All C/C++ sources compiled and linked for ARM64, ARMv7, x86 and x86-64 |
| Native Release frontend | All C/C++ sources compiled and linked for ARM64; abort entry point absent |
| Audio-ring regression | Passed, including 100,000 concurrent stereo frames |
| AV callback, DS options and modern DS native suites | All three passed |
| APK cryptographic signature | Verified against the previously recorded development signer |
| APK native freshness | Packaged Build IDs match the newly linked libraries for all four ABIs |
| Installation and physical device checks | **Not performed: `adb devices -l` returned no devices** |

New Android tests cover the Simple/Advanced controls, cancellation, transient preview, durable acknowledgement and minimized copying. Their storage fixture is a temporary **Completed** session, not fabricated crash history. It is removed in test cleanup. These tests do not substitute for actual process-death testing.

### Execution limitations and the successful build route

The default cached Gradle launch failed before project compilation because `<GRADLE_USER_HOME>\native\...\native-platform.dll.lock` could not be opened: **Access is denied**.

Using process-local `GRADLE_USER_HOME=%TEMP%\arc-crash-verification-gradle` and Gradle's supported `GRADLE_RO_DEP_CACHE=<GRADLE_USER_HOME>\caches` reused the existing dependency cache offline. The existing JDK 21, Gradle 9.7.1, Android SDK and NDK were retained. No project Gradle settings were modified. Android analytics writes to the user profile were denied; Kotlin's daemon marker path was also denied, and Kotlin's built-in compiler fallback completed successfully.

The native Ninja execution stalled after producing object files. Its generated link command succeeded when invoked directly; the precise runner fault was not established. The bounded stalled builds were stopped. The successful route ran Gradle's CMake configuration, then executed **every generated native compile and link command directly**, without changing those commands or their flags. It then ran Gradle packaging with only the stalled `buildCMakeDebug` tasks excluded. Compilation was not skipped: all Debug native sources were independently recompiled and linked for each ABI before packaging. Packaged symbol and Build-ID checks verified those exact new libraries were included.

`build-tests/compile_generated_crash_native.py`, `build-tests/crash-native-build.json` and `build-tests/crash-final-package.log` are intermediate evidence for that fallback. Standard local builds can continue using the existing `tools/build-verify-v171.ps1`; no workaround has been installed into project settings.

Official API references checked: [ApplicationExitInfo](https://developer.android.com/reference/android/app/ApplicationExitInfo) and [Gradle read-only dependency caching](https://docs.gradle.org/current/userguide/dependency_caching.html).

## APK

- File: `app/build/outputs/apk/debug/app-debug.apk`
- Package: `com.blinkchase.arc`
- Version: **1.7.1**, version code **8**, Debug
- Bytes: **42,086,301**
- APK SHA-256: `95ca42520f84b4c057c7488b130bfbce3b99c9171e686c40ade7255d65c2d48b`
- Structured verification: `DEBUG_CRASH_TESTING_BUILD.json`
- Native inspection: `DEBUG_CRASH_TESTING_NATIVE_AUDIT.json`

The signer matches the earlier recorded compatible development certificate. Compatibility with a currently connected installation could not be checked because no device was connected.

## Required S23 FE verification

1. Install this Debug APK as an update, preserving the existing installation and data.
2. Open Settings → Diagnostics → Advanced → Developer Testing. Preview first; verify both views and cancel both real-crash confirmations.
3. Choose Simulate Native Crash and explicitly confirm. Arc should terminate. Manually reopen Arc; do not restart the game.
4. Verify **Diagnostic Test Crash**. If Android supplies a native crash record, inspect reason/status/signal in Advanced. If no record is available, the popup must retain the unverified explanation.
5. Copy Report and inspect the pasted text. Share Report and inspect the ZIP with a chosen receiving app. Check that private paths/game labels and raw trace payloads are absent by default.
6. Dismiss with X. Verify the incident remains in Diagnostics. Reopen Arc normally and check that the same popup does not recur.
7. Repeat for Simulate Java Crash, then repeated Native/Java tests. Verify distinct test UUIDs and main-thread Java classification where captured.
8. Enable the Advanced recovery default and verify the four actions, details and dismissal. Check portrait/landscape and larger text.
9. From a normally launched game, open Game Menu → Developer Testing and confirm a frontend crash. Verify the retained game/core/checkpoints and no automatic game restart. Check existing saves and other libraries after recovery.
10. Verify normal game exit and normal application exit do not produce a crash popup.

These hardware checks, real Copy/Share interaction, audible playback, S23 FE/Fold behavior and runtime compatibility remain unverified. The original Fold crash is not declared fixed. Legacy melonDS placeholder backup/retry and BIOS-free fallback source were not changed by this work.
