# Arc v1.7.1 — build recovery and audio follow-up

Generated audit and verification files referenced below are archived locally and excluded from Git.

> Latest follow-up: BIOS_REPAIR_REPORT.md covers the BIOS Manager repair, current APK inspection and optional DS startup policy.

29 October 2026. Version **1.7.1 / build 8**, package **com.blinkchase.arc**. This report follows `DS_DIAGNOSTICS_REPORT.md`; `GRAPHICS_PERFORMANCE_PLAN.md` remains planning only.

## Delivery status

**Source fixes and independent tests completed; fresh APK build still blocked by this execution environment. Do not release or request Fold testing on the basis of this pass alone.**

No new APK was packaged, installed or presented as newly built. The already installed 1.7.1 debug APK was inspected as a separate baseline. Its origin/source revision could not be established. The older APK in the project's output directory has a different hash and lacks the native diagnostic marker found in the installed baseline.

No ROMs, cartridge saves, save states, core installations or existing preferences were deleted or migrated. No Gradle/Kotlin/AGP/NDK/signing versions, antivirus settings or security exclusions were changed. The full graphics update was not started.

## 1. Build recovery findings

### Reproduced commands and failures

From the `android-app` directory:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --offline --console=plain --stacktrace
```

The wrapper attempts distribution preparation before applying Gradle's offline task option and fails with `java.net.SocketException: Permission denied: getsockopt`. It does not reach Android source compilation.

Using the existing distribution directly avoids downloading, without selecting another Gradle version:

```powershell
& "$env:USERPROFILE\.gradle\wrapper\dists\gradle-9.7.1-bin\1w1c7tv4s851m17nbqdsro2tv\gradle-9.7.1\bin\gradle.bat" `
  :app:testDebugUnitTest :app:assembleDebug --offline --no-daemon --console=plain --stacktrace
```

This reaches version-catalog accessor generation, then fails with `GeneratedClassCompilationException`, caused by `AccessDeniedException` in `ZipFileSystemProvider.removeFileSystem` / `ZipFileSystem.close` on a Gradle jar.

The isolated Java probe uses a small ZIP created inside the writable workspace:

```powershell
& "$env:JAVA_HOME\bin\java.exe" tools/ZipFsProbe.java build-tests/zipfs-probe.zip
```

It reports `readable=true`, then **`Path.toRealPath()` itself throws `AccessDeniedException`**, before the probe opens ZipFS. This demonstrates a more general path-resolution restriction independent of Gradle, AGP, the version catalogue or Arc sources. The first pass also reproduced the Gradle error using a temporary distribution copy and Android Studio's JBR.

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\ndk\28.2.13676358\toolchains\llvm\prebuilt\windows-x86_64\bin\clang++.exe" --version
```

The compiler process starts but exits **1**, printing `Permission denied` itself; this is not a failed Windows process-creation call. `-no-canonical-prefixes --version` and `-cc1 --version` produce the same result. Both this binary and the functioning installed MSYS Clang are AMD64 PE executables. Read-only ACL inspection shows ReadAndExecute permission for the sandbox group on the NDK executable; basic file readability or the executable's target architecture does not explain the failure. Android SDK `aapt` and Java `apksigner` do execute successfully. The exact compiler-internal denied operation was not established.

**Conclusion:** the observed blockers are consistent with execution/path/network restrictions in this environment, not a demonstrated project configuration defect. A specific antivirus or Windows security product was not identified as the cause. No security protection was disabled to test that hypothesis. Changing toolchain versions is not justified by these observations.

Exact captured failure excerpts are in `build-recovery-evidence.txt`. The configured `ANDROID_NDK_HOME` points at 27.2 while existing CMake compile records reference 28.2; neither setting was changed. The current failure occurs before that distinction can account for a successful or failed Android build.

### Actionable local build

Run from an ordinary local PowerShell terminal outside this restricted execution session, with the existing JDK 21 and Android SDK:

```powershell
Set-Location '<PROJECT_ROOT>/android-app'
$env:JAVA_HOME = '<JAVA_HOME>'
.\tools\build-verify-v171.ps1
```

If distribution download alone remains unavailable but the existing cached Gradle is usable:

```powershell
.\tools\build-verify-v171.ps1 -Offline -GradleExecutable `
  "$env:USERPROFILE\.gradle\wrapper\dists\gradle-9.7.1-bin\1w1c7tv4s851m17nbqdsro2tv\gradle-9.7.1\bin\gradle.bat"
```

The helper runs unit tests and assembles Debug with `--rerun-tasks`; rejects an old timestamp or wrong package/version; cryptographically verifies the APK signature; compares its signer to the observed phone baseline; audits native entries; and prints the fresh APK's SHA-256. It does not install anything, clear data, delete caches or change versions. The helper's PowerShell syntax was validated here, but its full build path remains unexecuted because of the blockers above.

After the build, run the additional Android checks locally:

```powershell
.\gradlew.bat :app:lintDebug :app:assembleDebugAndroidTest --console=plain
```

Run `:app:connectedDebugAndroidTest` only on a disposable test install/emulator: the storage test intentionally exercises diagnostic-history retention and clearing. It must not erase useful reports on the user's populated install.

Expected fresh APK path after success: `app/build/outputs/apk/debug/app-debug.apk`. Inspect the helper output before an in-place `adb install -r -t` update. Do not uninstall or clear app data to bypass a signature mismatch. Release signing was not configured/changed here; a future Fold tester update must match that tester's installed certificate, which has not been verified.

## 2. Audio investigation and implemented repairs

The user's audible crackling was **not reproduced or measured in a game**. The following are source-demonstrated defects, not a claim that one of them is the sole cause of that sound.

| Finding | Present before diagnostics? | Change |
|---|---|---|
| A full ring could accept an odd number of interleaved PCM samples, splitting a left/right pair. With an 8-sample ring, the old loop published 7 samples. It also acknowledged all requested frames even when it dropped data. | Yes, in the v1.7.0 source baseline. | Producer accepts only complete stereo frames; returns the actual accepted count; counts accepted/dropped frames accurately. Consumer reads complete stereo frames and respects the Java array's actual length. |
| The first audio callback called a durable checkpoint with mutex acquisition, writes, rename and fsync. | Added in the first diagnostic pass. | Callback only publishes an atomic first-output flag. The emulation loop records the checkpoint after the core call returns. No disk/logging/JNI/allocation/blocking mutex in Arc's audio callback. |
| Pause/reset joined the audio consumer before pausing AudioTrack, although blocking writes can be interrupted by pause. After a timeout, a global running flag and a mutable track reference could let an older consumer continue into a resumed/new session. | Yes. | Pause before join; give each consumer its own cancellation token and captured track; serialize lifecycle transitions; refuse a second live consumer and refuse another game if the old worker has not stopped. |
| Routine core errors synchronously called fdatasync and could repeatedly stall core execution. | Added in the first diagnostic pass. | Ordinary bounded log writes no longer force disk sync. Explicit startup/termination checkpoints retain stronger persistence. Routine write latency still needs device profiling; it is not declared zero-cost. |
| Fallback audio-speed calculation treated interleaved shorts as frames, potentially showing 200% speed. | Yes. | Divide by two channels. This corrects a display/counter unit, not emulation speed or audio pitch. |

The native allocation remains **32768 shorts** and the Java pull buffer **4096 shorts**. AudioTrack latency multipliers/defaults remain unchanged. One complete stereo slot is reserved by the corrected ring; there is no speculative buffer-size increase.

The source obtains the core's actual AV sample rate after loading and builds AudioTrack at that rate. Android performs device-rate conversion; Arc does not have a custom DS resampler in this path. The temporary `GameLoader` DS rate is superseded by the core-reported rate before track construction. No unconditional 32768/44100/48000 Hz override was added. DS cores may report different rates, and the baseline session metadata actually selected **DeSmuME**, so this investigation does not assume that the user's crackling session used melonDS.

Emulation pacing still uses the core FPS, with the existing sleep/yield loop. A slow core, expensive rendering, state operation or scheduler stall can still starve audio. New measurements are intended to distinguish that from transport errors before making another change.

### Optional audio measurements

Settings → Diagnostics → **Audio Performance** adds a real optional switch, default **off**. When enabled during playback, a non-audio coroutine records one aggregate record every five seconds:

- AudioTrack's underrun count, native ring occupancy and overflow batches.
- Dropped and accepted stereo frames.
- Maximum batch callback gap and `retro_run` duration.
- Empty consumer polls, blocking AudioTrack write duration, write errors and emulation percentage.

The callback only uses simple atomics and optional timestamps. Per-sample core callbacks skip gap timing; `maxBatchCallbackGapUs=0` is not proof of perfect sample scheduling. Pauses reset the gap baseline. Blocking writes normally provide playback pacing; a long write alone is not an underrun. Empty ring polls are also not equivalent to hardware underruns. Compare counter growth during steady gameplay rather than treating one startup underrun as a diagnosis.

There is no per-frame/per-sample persistent logging. The most recent aggregate is visible on Diagnostics and included through the existing local report logs. Android's underrun semantics and blocking-write interruption are documented at https://developer.android.com/reference/android/media/AudioTrack.

## 3. Diagnostics review

Completed in source:

- Fixed “Last successful checkpoint” falling back to `startup_failed`, which was observed on the installed baseline UI. A separate last-success field is updated only for successful Kotlin checkpoints, while the last operation remains independently visible.
- Display the recorded local game label on Recent Session while keeping it out of exported metadata.
- Added independent regression cases for Bearer headers and quoted JSON credentials. The old combined path/credential test could pass because path redaction swallowed the rest of its input. Fixed the newly demonstrated header/quoted-secret leaks.
- Redact short known game labels too, using word boundaries instead of substring replacement.
- Each report now uses a unique filename/URI. At most three cached exports are retained. A recipient with a previously granted readable-report URI cannot start receiving a newer raw report because a fixed filename was reused.
- Raw traces remain default-off and gated by the existing explicit UI checkbox. Added device-side tests for readable redaction, exact raw-byte attachment, separate export URIs, last-success preservation, retention and data isolation.

The Android storage/export tests were **compiled independently, not executed**. Actual crash/reopen recovery, tombstone availability, default-off checkbox interaction and share-sheet URI delivery remain device gates. No intentional crash trigger was added to production, and no controlled crash or history clearing was performed on the user's phone.

## 4. Device and binary evidence

A Samsung **SM-S948B**, API **37**, was connected. `getconf PAGE_SIZE` returned **4096**. It is not the Fold target. Initially the foreground app was on Diagnostics, so no active game was interrupted for inspection. The connection disappeared before further UI or game tests. It later returned while the phone was in use outside Arc; the foreground app was left alone. No cached exported report was present to inspect without running the export flow.

Verified on that existing install:

- `com.blinkchase.arc`, version name **1.7.1**, version code **8**, debuggable/test-only.
- UI hierarchy shows Diagnostics, Recent Session, inspect-details controls, Crash History and device information. This establishes that this baseline screen opens; it is not a visual/performance pass of the new audio UI.
- Existing session metadata includes a **Completed DS/DeSmuME** record and a **Failed to start Amiga/PUAE** record. These are historical records, not gameplay tests performed during this pass. The Amiga failure's cause is not established.
- Installed APK SHA-256: `fb8c3e5dd953313b8e612aa39f636c8b35da52a2cf1955a6c01be48c27a45521`.
- Older local output APK SHA-256: `3b94eb6ee4eff05950e38d6a91a5f7b11225f5e1d6909fffb5707f641bbf8d7b`. It lacks the diagnostic native marker present in the phone APK. It was not delivered as this pass's APK.
- Android `apksigner verify --print-certs` succeeded for both existing APKs. Both development signers matched. New output still needs independent verification; no new APK signature is claimed.

### Native compatibility

Read-only extraction of the phone's installed `files/cores/melonds_libretro_android.so` establishes:

| Property | Observed value |
|---|---|
| Architecture | ARM64 / 64-bit |
| ELF LOAD alignment | 16 KiB aligned |
| GNU Build ID | `4a7272b4e3239889893de79d802015988659d50c` |
| SHA-256 | `3f954e5e28299eee8ec52ae1522ab8639cd0e7e1cb6a3ed47cacba71aa23730f` |
| Dependencies | `libc.so`, `libm.so`, `libdl.so` |
| Runtime `retro_get_system_info` version | Not observed in this pass; no core was launched. The filename/catalogue is not version verification. |

Evidence: `device-melonds-audit.json`. This is the core from the test device, not a verified copy of the Fold tester's potentially different rolling download.

The installed APK's ARM64 `libc++_shared.so` still has **4 KiB LOAD alignment** and Build ID `a59088f9640cd272bc9542d94dc84a0c88afd558`; its APK-byte SHA-256 is `dfdbbc6d633d7d7734271ee3b7a288976393ec0ec38f1fedc99360f266ad5279`. See `device-cpp-runtime-audit.json`. Its hash differs from the unstripped repository file, but both audited artifacts have the same alignment finding/Build ID. The frontend in that baseline APK has 16 KiB-aligned segments.

**Full 16 KiB compatibility remains unverified and is not declared.** The observed phone runs 4 KiB pages; aligned ELF segments do not establish safe JIT/runtime page handling. No native binary or core installation was replaced. The pre-existing misplaced ARM64 N64 core under the repository's x86-64 directory also remains documented, not silently removed.

## 5. Verification results

| Check | Result |
|---|---|
| Gradle wrapper build/tests | Blocked by distribution/network permission denial before compilation. |
| Cached Gradle build/tests | Blocked by JDK path/ZipFS permission denial before Android compilation. |
| NDK compiler | Starts but exits 1 with `Permission denied`, even for `--version`; no source compilation. |
| Changed Kotlin/Compose sources | Independent compilation passed, Kotlin 2.4.10 + Compose plugin + Android 37.0 headers/cached unchanged dependencies. Uses a temporary version-only BuildConfig stub; not a complete Android build. |
| JVM tests | **37 passed**: original suite plus diagnostics/credential cases. Run through the independent JUnit runner, not a successful Gradle test task. |
| Native source checks | All nine C++ translation units pass syntax checks for Android ARM64 and x86-64, using installed host Clang with project NDK headers/arguments. Not a native link/runtime test. |
| Audio ring executable | Passed overflow, partial acceptance, odd read limits, wraparound, empty input and **100000 concurrent stereo frames** against the production ring helper. |
| Build helper | PowerShell parser passed. Full build route remains blocked/unexecuted. |
| Phone APK package/version and signature | Existing baseline verified as above; no new APK produced. |
| Fresh APK installation, audible DS comparison and non-DS smoke tests | **Not run.** Fresh build unavailable; phone disconnected and was in use when it returned. |
| Crash/reopen, sharing/raw-consent UI, 16 KiB/Fold tests | **Not run.** |

`recovery-verification-results.txt` contains the executed independent compiler/test results. The original `verification-results.txt` remains the first pass's record.

Native transport regression reproduction on this machine:

```powershell
& clang++.exe -std=c++17 -O2 -pthread tools/test_audio_ring.cpp -o build-tests/audio_ring_test.exe
& ./build-tests/audio_ring_test.exe
```

## 6. Files changed in this follow-up

- `app/src/main/cpp/audio.cpp`, new `audio_ring.h`, new `audio_metrics.h`: stereo-atomic transport, accepted-frame accounting, optional metrics and deferred first-audio notification.
- `app/src/main/cpp/native-lib.cpp`, `core.cpp`: bounded JNI reads, metrics snapshots/reset and post-callback milestone/timing collection.
- `app/src/main/cpp/diagnostics.cpp`: remove routine error fsync; preserve explicit durable checkpoints.
- `app/src/main/java/com/blinkchase/arc/MainActivity.kt`, `GameLoader.kt`: cancellation/track ownership, safe worker stop/restart/load guard and optional five-second audio sampler.
- New `app/src/main/java/com/blinkchase/arc/AudioDiagnostics.kt`, updated `DiagnosticsScreen.kt`: optional setting and live aggregate display.
- `app/src/main/java/com/blinkchase/arc/GameScreen.kt`: correct stereo audio-speed units.
- `app/src/main/java/com/blinkchase/arc/DiagnosticPolicy.kt`, `Diagnostics.kt`: stronger redaction, honest last-success state and unique report URIs with bounded retention.
- `app/src/test/java/com/blinkchase/arc/DiagnosticsRegressionTest.kt`, `app/src/androidTest/java/com/blinkchase/arc/DiagnosticStorageTest.kt`: independent credential regressions and expanded device export/storage checks.
- New `tools/test_audio_ring.cpp`, `tools/ZipFsProbe.java`, `tools/build-verify-v171.ps1`: executable transport regression, environment probe and guarded local build/identity verification.
- This report and scoped evidence files in `diagnostic-review/`. The earlier diagnostic/crash implementation remains in the working tree; nothing was reverted.

## 7. Concise device checklist after a fresh, signature-matched build

1. Run a known DS game/core for 5–10 minutes at normal speed with audio diagnostics off, then on. Note the output route and whether underruns/dropped frames grow during steady playback; export after the test. Do not infer success solely from FPS or one startup counter.
2. Pause/resume, background/return and repeatedly quit/start games. Confirm no continued sound after quitting, no growing write errors and no refusal caused by a surviving audio worker.
3. Check DS screen swapping, precise stylus taps and portrait/landscape. Keep the same core selection during the audio comparison.
4. Test at least three existing non-DS systems, for example GB/GBA, SNES and Genesis, using safe test sessions. Verify in-game save persistence and existing settings without overwriting valuable savestate slots.
5. Verify Diagnostics history, last-success accuracy, previous-process recovery and readable export. Check that raw traces remain unchecked by default and a separately consented export has a different URI. Run deliberate crash/retention tests only on a disposable debug install.
6. Only then proceed to Fold outer/inner-display testing and an actual 16 KiB runtime. Do not label this source pass a successful Fold repair or audio-stability release before those relevant tests.
