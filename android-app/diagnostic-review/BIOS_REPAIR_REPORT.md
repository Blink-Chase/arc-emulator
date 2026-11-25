# Arc 1.7.1 build 8 - BIOS repair and DS compatibility

Generated audit and verification files referenced below are archived locally and excluded from Git.

29 October 2026. Package: `com.blinkchase.arc`. This report supersedes earlier BIOS-specific conclusions, while retaining the crash/audio work and future graphics plan.

## Delivery status

The BIOS Manager and optional DS startup repairs are implemented in source. Independent Kotlin/Compose compilation, 47 JVM tests, native capability tests and ARM64/x86-64 syntax checks pass. Android storage instrumentation is compiled, not executed. **No APK containing these repairs has been successfully built in this execution environment.** The S23 FE blank screen and Fold process crash remain unverified and are not declared fixed.

An existing APK at `app/build/outputs/apk/debug/app-debug.apk` was inspected: 41,891,153 bytes, last write 29 October 2026 20:44:34 UTC, SHA-256 `5de1a0c21e3555e16677caa8d64a35e3e6e5c0cf255e3a74fa47a09eef44093f`. Its package/version are correct (1.7.1/code 8) and its signature verifies. Its DEX still contains the old `CORRUPTED` BIOS status and lacks the new BiosScreen class/import confirmation messages. It predates this repair and must **not** be delivered as this update. It differs from artifacts inspected in the earlier reports.

## Confirmed causes of the BIOS Manager symptoms

The previous `BiosScreen` called `remember(refreshKey) { BiosManager.scanBiosFiles(storageDir) }` directly during composition. `remember` avoided ordinary recomposition scans but still blocked the UI on first entry and refresh. The scanner recursively enumerated every file under `system`, then for each of six requirements hashed files until a filename or checksum matched. It rehashed the selected file afterwards. Thus unrelated, potentially large system files were read repeatedly, on the UI thread. The SAF callback also copied imports on that thread.

The digest algorithm itself correctly computed MD5. The catalogue reference values were incorrect for PS1, GBA and Saturn. Additionally, any filename match with a different MD5 was labelled `CORRUPTED / Invalid MD5`, even where different legitimate dumps exist. A matching hash anywhere in a subfolder was presented as installed without verifying that a core actually reads that path. PS2's single reference could not be substantiated and is no longer treated as a universal validity criterion.

### Catalogue audit

All six previous entries were reviewed. Authoritative reference values now used:

| Entry | MD5 / handling |
|---|---|
| scph5501.bin | 490f666e1afb15b7362b406ed1cea246 |
| scph5500.bin | 8dd7d5296a650fac7319bce665a6a53c |
| scph5502.bin | 32736f17079d0b2b7024407c39bd3050 |
| gba_bios.bin | a860e8c0b6d573d191e4ec7db1b1e4f6 |
| saturn_bios.bin | af5828fdff51384f99b3c4926be27762; alternate dumps remain Unverified |
| scph39001.bin | No asserted universal hash; plausible 4 MiB dumps remain Unverified |
| bios7.bin | df692a80a5b1bc90728bc3dfc76cd948; 16 KiB |
| bios9.bin | a392174eb3e572fed6447e956bde4b25; 4 KiB |
| firmware.bin | No universal hash; 128/256/512 KiB accepted for inspection/import |

Added actual Saturn paths `sega_101.bin`, `mpr-17933.bin` and `kronos/saturn_bios.bin` with published references. Kept existing root `saturn_bios.bin`. No installed file was renamed, removed or replaced by this development work.

Statuses are now **Valid** (known supported hash), **Missing**, **Invalid** (zero placeholder/impossible size), and **Unverified** (plausible but unknown reference, unreadable/changed file or automatic validation limit). A checksum mismatch alone is not proof of corruption. Plausible size is not proof of genuine firmware. Matching a reference does not guarantee every game/core works.

## Implemented performance and storage behavior

- Scanning, hashing, imports, verified copies, backups and publishing run on IO coroutines. No scanning/hashing is performed by composition or audio callbacks.
- Cached results render immediately on navigation within the process. The snapshot read does not take the scanner's blocking lock.
- Hash caching uses canonical path, size, modification time, and Android device/inode/change time where available. Atomic file replacement changes the identity. Explicit Validate/Refresh bypasses cache. Import/removal invalidates hashes. Caching is in memory, not a new persistent database.
- Only declared core lookup paths are automatically hashed; the full tree is no longer searched or hashed. Named BIOS files are at most 4 MiB in this catalogue. Digests use bounded streaming buffers and verify metadata/read count before caching.
- Other root-level system files remain visible (up to 256), without automatic hashing. Their explicit validation is capped at 16 MiB. Arbitrary nested trees, NAND images and ROMs are not automatically hashed. Renamed files are not falsely marked ready for a different core; use its entry's Import action to publish the correct filename.
- LazyColumn renders rows as needed. A three-second metadata refresh while the page exists notices external changes and reuses unchanged hashes; manual refresh forces verification. This is not per-frame instrumentation.
- No target filename is obtained from an unchecked SAF path. Per-entry imports choose the canonical destination; generic import remains available and sanitizes the provider filename.
- SAF OpenDocument streams are copied to private `noBackupFilesDir/bios-imports`, capped at 16 MiB, synced and validated. Obvious invalid files are rejected; Unverified files require explicit installation approval.
- Existing targets require confirmation. Publishing checks the target fingerprint, verifies a same-directory temporary copy, makes and verifies a backup, rechecks the target, then renames atomically on Android. Failed copies never truncate the installed target. A failed rename preserves it. No delete-then-copy replacement is used.
- Backup & remove has a separate confirmation and a target-change check. Backups are retained under `Arc/bios-backups`, outside core lookup paths. Only the chosen BIOS file is removed after verified backup. Child symlinks/path escapes are refused. Saves, core installations, settings and other BIOS files are outside these actions.
- Mutating system files is refused while Arc's engine is ready/running. Imports are not applied live to a game. Cancel discards the staged import. Stale private staging files are cleaned during later imports; no BIOS is downloaded.

## DS startup findings and repairs

Missing optional DS files already passed the prior validation. The new warning was triggered by *present* unreadable, wrong-sized or all-zero files. The earlier implementation returned a failed LoadResult for melonDS and inspected both root and legacy `system/melonds`, even if the latter was not a core lookup path. This could block an otherwise legitimate BIOS-free/fallback launch or a valid root installation because an unused old placeholder remained elsewhere.

**Repair:** optional DS validation is advisory, not a startup gate. It applies consistently to DS core selections, reports each root file's status and preserves every installed file. Unused legacy files can be inspected/backed up/removed in BIOS Manager but do not block startup. Invalid files are never certified as genuine. A core may still fail or display a blank screen when it encounters bad external files; the safe explicit test is Backup & remove, then retry without them. No automatic fake-file generation or automatic deletion has been restored.

Libretro documents the three standard DS files as optional for legacy melonDS, melonDS DS and DeSmuME. DeSmuME requires `desmume_use_external_bios=enabled` to use them. Arc's GET_VARIABLE handler preserves that registered option/default and does not enable external BIOS merely because imports exist. This pass does not add an unsupported generic core-option UI. The actual enabled-external DeSmuME runtime test remains pending.

128 KiB DS-mode firmware dumps may contain configuration without bootable menu code: accepting the size does not promise firmware-menu boot. DSi mode has separate real BIOS/firmware/NAND requirements; DS slots do not configure it. No DSi mode switch, core migration or save migration was added.

### System directory

MainActivity chooses the existing/public Documents/Arc directory where accessible, otherwise its existing app-storage fallback, then calls JNI `setSystemDirectories(File(storageDir,"system").absolutePath, savesPath)`. JNI owns that value in `g_systemDir`; GET_SYSTEM_DIRECTORY returns that same string. BIOS Manager receives the same storageDir, displays its exact local path and publishes DS imports at its root. It no longer promises a fixed public path when the app uses a fallback. PS2 imports use `system/pcsx2/bios/scph39001.bin`.

Game startup now checkpoints the configured directory and the native callback records the actually returned path in the option snapshot/Info log. Existing diagnostic redaction continues to scrub storage paths from readable exports. Source equality between import/native paths was checked; a new-build runtime GET_SYSTEM_DIRECTORY observation is still pending.

### Actual observed legacy core and independent blank-screen investigation

The previously captured phone binary has SHA-256 `3f954e5e28299eee8ec52ae1522ab8639cd0e7e1cb6a3ed47cacba71aa23730f`, ARM64, Build ID `4a7272b4e3239889893de79d802015988659d50c`. It is not established as the S23 FE's or Fold tester's binary.

Static inspection found explicit FreeBIOS and default-firmware fallback messages. ELF relocations recover the v2 option definitions: console mode default `DS`, direct boot default `enabled`, and 20 option definitions. Evidence: `melonds-static-options.json`. These are static definitions, **not** new runtime GET_VARIABLE results or proof of successful game boot. No OpenGL renderer option appears in this recovered set. The previous fake files cannot be credited with enabling valid boot: they could instead suppress missing-file fallback. Whether any past success used FreeBIOS, supplied firmware or another core/version remains unverified.

A separate confirmed input defect was found: Arc forced `melonds_touch_mode=Touchscreen`; this binary advertises `Mouse|Touch|Joystick|disabled`. The frontend now selects `Touch` or `Touchscreen` only when that exact value is advertised, across legacy/v1/v2/international-v1 registration paths. Unsupported lists keep their own default. This repairs an invalid option response; it is not evidence of a blank-screen cause.

DS GET_PREFERRED_HW_RENDER now reports NONE, consistent with the existing software-only DS policy. Rejected DS hardware requests include the requested context type in warnings. Callback/startup, first-run/video/audio, actual runtime identity and core options continue to be captured by existing diagnostics. A first video callback can contain black pixels; a checkpoint is not proof that a game reached its menu. No GPU/Exynos/JIT workaround or global Vulkan change was introduced.

Neither Mario Kart DS nor Pokemon White was executed in this pass. No appropriate new APK or legally supplied test dump was used for a runtime test. Actual no-BIOS and valid-BIOS boot in the updated application, S23 FE blank-screen resolution, and Fold process-crash resolution therefore remain **unverified**.

## Verification and build blockers

- Independent compilation of the changed Kotlin/Compose sources with the cached project dependencies: pass. Pre-existing LogManager/Utils warnings remain.
- JUnit: **47 tests passed** (27 existing app tests, 10 diagnostics regressions, 10 BIOS regressions). BIOS tests use synthetic fixtures, not Nintendo BIOS/game downloads.
- Coverage includes optional missing files, unused legacy placeholders, known-reference classification, unknown firmware variants, zero/wrong-sized data, bounded hashing/cache reuse, large unrelated trees, staging/read failure/cancellation, stale target/changed staging refusal, atomic initial install, backups/removal, path confinement and save/unrelated-file preservation.
- Native DS capability tests: pass, including the captured legacy option vocabulary, an alternate vocabulary and unsupported/invalid lists. Existing native audio ring/concurrency test: pass (100,000 stereo frames).
- Changed environment.cpp: ARM64 and x86-64 syntax checks pass with installed host Clang and the project Android sysroot. This is not an Android native link or gameplay test.
- Android storage test source compiles. It covers real Android rename replacement/backup, stale confirmation refusal, and inode invalidation with preserved size/timestamp. **Not executed.** SAF picker, confirmations, actual UI responsiveness and process-death import recovery require a new APK/device test.
- `git diff --check`: pass.

Current build commands attempted:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --offline --console=plain --stacktrace
& './gradlew.bat' :app:testDebugUnitTest :app:assembleDebug --offline --no-daemon --console=plain --stacktrace
& '<ANDROID_SDK_ROOT>/ndk/28.2.13676358/toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe' --version
```

Wrapper: `java.net.SocketException: Permission denied: getsockopt` during distribution preparation. Cached Gradle: `GeneratedClassCompilationException`, caused by `AccessDeniedException` in JDK ZipFileSystem closure on a Gradle JAR; fails before app compilation. NDK compiler starts, exits 1 and prints `clang++.exe: Permission denied`. Exact denied compiler-internal operation/security component remains unknown. Earlier standalone ZipFsProbe reproduces a Path.toRealPath denial independently of Gradle. No Gradle/AGP/Kotlin/NDK/signing changes, cache deletion, broad security exclusion or protection disabling was attempted.

Run from a normal local PowerShell/Android Studio terminal with the existing JDK/SDK:

```powershell
.\tools\build-verify-v171.ps1
.\gradlew.bat :app:lintDebug :app:assembleDebugAndroidTest --console=plain
```

The helper runs tests/build and verifies freshness, package/version, cryptographic signer and native inventory. It fails rather than handing out an existing APK. On success: `app/build/outputs/apk/debug/app-debug.apk`. Keep the same signing certificate; do not uninstall or clear data. Run `BiosManagerStorageTest` on a disposable install or its isolated test fixtures after a successful instrumentation build. The older DiagnosticStorageTest deliberately exercises diagnostic history deletion and should remain a disposable-device test.

The inspected pre-repair APK retains ARM64 `libc++_shared.so` LOAD alignment 0x1000; its frontend is 0x4000. See `pre-bios-apk-native-audit.json`. The captured melonDS binary is aligned to 16 KiB, but no genuine 16 KiB runtime/JIT test was performed. Full 16 KiB compatibility is not claimed or achieved by the BIOS repairs.

## Files changed in this pass

- `app/src/main/java/com/blinkchase/arc/BiosManager.kt`: catalogue, status policy, bounded cached verification, staging/publishing, verified backups/removal.
- `app/src/main/java/com/blinkchase/arc/BiosScreen.kt`: new focused Compose implementation of the existing BIOS page.
- `app/src/main/java/com/blinkchase/arc/Screens.kt`: removed old synchronous BIOS screen; unrelated screens retained.
- `app/src/main/java/com/blinkchase/arc/DsFirmwareValidation.kt`: advisory root-only optional validation.
- `app/src/main/java/com/blinkchase/arc/GameLoader.kt`: DS status records, advisory launch handling and directory checkpoint.
- `app/src/main/cpp/environment.cpp`, `ds_options.h`: actual system-directory record, truthful preferred DS context and advertised touch option selection.
- `app/src/test/java/com/blinkchase/arc/BiosManagerTest.kt`: ten JVM regressions.
- `app/src/androidTest/java/com/blinkchase/arc/BiosManagerStorageTest.kt`: isolated Android storage regressions (compiled only).
- `tools/test_ds_options.cpp`: native option regression executable source.
- `diagnostic-review/BIOS_REPAIR_REPORT.md`, `bios-verification-results.txt`, `melonds-static-options.json`, `pre-bios-apk-native-audit.json`: report/evidence.

Existing uncommitted diagnostics/audio changes remain intact. App version/build, package/signing configuration, installed device data and future graphics plan were not changed in this pass.

## Device acceptance checklist (after a fresh compatible build)

1. Open BIOS Manager with a populated system directory; confirm immediate cached/checking rows, responsive scrolling, exact system path and refresh. Validate a known user dump; confirm MD5 and four-state reporting. Compare a firmware variant without treating its different MD5 as corruption.
2. Try DS slot imports: cancel picker, stage then Cancel, invalid-size/zero fixture rejection, unknown plausible dump confirmation, valid supplied dump, replacement confirmation and retained backup. Restart Arc and inspect. Test an interrupted/failed copy: original must remain intact. Confirm saves and other BIOS files are unchanged.
3. For legacy melonDS select standard DS mode/direct boot. With explicit backup/removal of existing optional root files, test owned Mario Kart DS and Pokemon White. Export Diagnostics after either blank screen or failure. Repeat with genuine supplied BIOS/firmware. Record actual core name/version/fingerprint, effective options, core logs and first-run/video/audio markers.
4. Test DeSmuME without external files, then with genuine files and its external-BIOS option enabled through a functioning supported option mechanism. Do not claim enabled-path verification just because files were imported. Test touch coordinates, screen swap, audio and normal quit/save reload.
5. On disposable fixtures retain a zero-filled file: BIOS Manager must show Invalid, leave it unchanged and show advisory startup evidence. Use Backup & remove to compare missing-file fallback. Do not restore fake dumps as a remedy.
6. Smoke-test PS1/GBA/Saturn (and other existing systems available), verify BIOS references/paths, game launch/audio/save reload. Check Diagnostics export after reopening and raw-trace consent. Check folded/unfolded and true 16 KiB hardware separately. A blank game window and complete process death are distinct outcomes.

## Primary references checked

- Legacy DS optional BIOS and sample timing: https://docs.libretro.com/library/melonds/
- DeSmuME optional files, external-BIOS setting and firmware hash variability: https://docs.libretro.com/library/desmume/
- melonDS DS optional standard files and required DSi mode files: https://docs.libretro.com/library/melonds_ds/
- Published PS1 references and alternatives: https://docs.libretro.com/library/beetle_psx/
- GBA reference: https://docs.libretro.com/library/mgba/
- Saturn reference/variants: https://docs.libretro.com/library/yabause/ and https://docs.libretro.com/library/kronos/
- Beetle Saturn paths/references: https://docs.libretro.com/library/beetle_saturn/
- PS2 directory/variant policy (not a universal MD5): https://github.com/ARMSX2/ARMSX2/blob/master/armsx2_libretro.info
- Legacy repository README distinguishes firmware sizes/direct versus firmware-menu boot: https://github.com/libretro/melonds (standalone README requirements must not be substituted for the Libretro optional-file contract).
