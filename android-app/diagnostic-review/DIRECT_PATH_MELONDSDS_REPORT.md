# Arc Emulator 1.7.1 — Direct paths and melonDS DS integration

30 October 2026. Package `com.blinkchase.arc`, version **1.7.1 / build 8**. Existing signing and Gradle/JDK/AGP/Kotlin/NDK configuration retained.

## Delivered outcome

Both implementation stages compile and have been tested separately. A fresh, signed debug APK was built and installed in place on the connected **Galaxy S26 Ultra (SM-S948B)**. The final APK passed 63 JVM tests, five selected Android tests and four standalone native regression suites. No uninstall, application-data reset, BIOS replacement, legacy core update or save migration was performed.

This is a tested development APK, not a claim of release readiness on every device. S23 FE, Fold, older Android, 16 KiB runtime, prolonged interactive gameplay and audible audio quality remain external verification targets.

## 1. Direct filesystem scanning

Settings → ROM Scan Settings now shows Current ROM Directories, names, full selectable locations, readiness/last scan result and discovered counts. Add Folder opens a filesystem directory browser by default; users can browse parents/children or type a full absolute path. Change Folder, confirmed Remove and Rescan are available. Multiple directories and a persistent recursive-scanning switch are supported.

Directory listing, access checks, provider metadata and scanning run on IO dispatchers. Manual entries are verified as real readable directories before saving. Verified user-entered path spelling is preserved, avoiding Android canonical aliases changing the displayed location.

The existing Documents automatic mode and custom-path preference keys remain compatible. Editing the automatic selection materializes Documents before adding/removing individual folders. Missing or inaccessible directories produce a per-folder error rather than a successful empty scan.

Rescans no longer prune library rows merely because files, permissions or volumes are unavailable. Matching uses the existing title/platform deduplication policy across both direct and SAF sources, retaining the existing row, ID, path, favorites and artwork rather than inserting another row or migrating its source. Removing a scan directory does not remove ROMs or library rows. Existing unavailable library sources remain preserved; reselect/regrant their original location to regain access.

## 2. Git history and selective updates

Inspected the original path picker in `769f7c7`, the pre-`c282d04` settings code, and `c282d04` (custom-path/SAF changes). The older picker split arbitrary document URI text at a colon and appended it to primary storage. That behavior could invent paths for unrelated providers or removable storage.

No commit or file was wholesale reverted. Direct scanning in RomScanner was retained; the SAF-only picker/generic-label block was selectively replaced with a verified direct browser and the advanced alternative. Existing BIOS, audio, crash, touch, surface and artwork changes were retained.

## 3. Android permissions and SAF preservation

Settings → Advanced → Storage Access chooses **Direct File Path (default)** or **Storage Access Framework** for adding folders. Changing the choice does not filter, migrate or delete saved directories.

Android 11+ direct shared-storage access checks `Environment.isExternalStorageManager()`; an explicit Grant direct storage access action opens Android's app-specific all-files-access settings after explaining its scope. Android 6–10 uses an explicit READ_EXTERNAL_STORAGE request. Arc no longer launches unrestricted-storage settings automatically on startup. Protected folders can remain unavailable even with permission; SAF is offered directly in the picker.

The MANAGE_EXTERNAL_STORAGE declaration already existed and was not added in this pass. The interface identifies this as appropriate to direct APK distribution; a Google Play distribution still needs a separate eligibility/policy review. No Play eligibility claim is made.

Existing SAF URI identities and persisted grants remain in place. Removing a directory from scanning deliberately retains its grant. SAF scanning and ROM staging remain operational code paths, with the same default recursive behavior. For a primary ExternalStorageProvider tree only, Arc shows an accessible, verified filesystem location when one exists; otherwise it displays the real provider URI and name, not a fabricated absolute path.

Real-provider grant/revoke flows, fresh-install permission denial and older Android permission behavior were not exercised end to end in this pass. Policy tests, saved URI retention tests, UI switching and existing SAF regression tests passed.

## 4. Core Downloader

Added separate canonical catalogue entries, even if the remote manifest has not yet been updated:

| Core ID / installed filename | Display | Position |
|---|---|---|
| melondsds_libretro_android / melondsds_libretro_android.so | melonDS DS; Nintendo DS — Modern Core | Recommended guidance |
| melonds_libretro_android / melonds_libretro_android.so | melonDS Legacy; Nintendo DS — Classic Core | Fully retained alternative |

The requested descriptions are used. Both appear in the Recommended view; All Cores also retains DeSmuME. A subtle Recommended label accompanies melonDS DS. No RAM/Android-version/model threshold restricts selection, and no existing preferred core is changed. Existing default core priority remains unchanged; the modern recommendation is guidance, not a universal performance claim.

Settings → Nintendo DS Core explicitly selects either variant or DeSmuME, including not-yet-installed choices. Missing selected cores lead to Core Downloader instead of silently choosing another implementation. GameLoader also keeps the resolved explicit choice on startup failure. Bulk setup skips installed libraries, preventing an unrelated bulk download from replacing the existing legacy binary.

Install status recognizes canonical and lib-prefixed imported filenames. Installed cards provide Update and Remove; removal of either DS variant affects its library, not BIOS, saves, states or preferences. Runtime identity is captured from retro_get_system_info via the existing native diagnostic record and cached against file size/modification metadata for the downloader display. Catalogue text is never substituted for an actual runtime version.

## 5. Live Buildbot artifacts and identity

Verified on 30 October 2026 using actual HTTP responses and downloaded ZIP/ELF contents:

`https://buildbot.libretro.com/nightly/android/latest/{abi}/melondsds_libretro_android.so.zip`

| ABI | Availability | Downloaded ELF / runtime evidence |
|---|---|---|
| arm64-v8a | HTTP 200, downloaded and installed through Arc | ARM64; runtime melonDS DS 1.4.0; need_fullpath=false |
| armeabi-v7a | HTTP 200, downloaded and inspected | ARM32; 4 KiB LOAD alignment; runtime untested |
| x86_64 | HTTP 200, downloaded and inspected | x86-64; 16 KiB LOAD alignment; runtime untested |
| x86 | HTTP 404 | Omitted from modern-core URLs; clear unsupported-build error |

ARM64 modern core: 6,098,584 bytes; SHA-256
`9915df9386e7dec21ef1a9584e56d1fb1386ff60e5cc3b5ea411b5926a02d8a0`;
Build ID `509efe113955dd6eaf96cd6f83f51c833840fd6a`.
Dependencies are libc, libm and libdl; no external libc++ dependency.

Existing S26 legacy core remains **melonDS 0.9.3** with SHA-256
`3f954e5e28299eee8ec52ae1522ab8639cd0e7e1cb6a3ed47cacba71aa23730f`.
It was not overwritten by modern installation. Full URLs, hashes and build IDs for the three modern artifacts are in `melondsds-artifacts.json`.

These are rolling URLs, not pinned releases. Future downloads can differ; Arc records source, SHA, ABI, ELF audit and installation timestamp and captures runtime identity on launch. Current testing does not certify future nightly binaries.

## 6. Installation safety

CorePackage and CoreManager now:

- Download only the current ABI's package; never fall back to ARM64 on another architecture.
- Bound archive size, expanded data and ZIP entry count.
- Reject traversal entries, duplicate matching libraries, missing exact core names and wrong-variant packages.
- Validate ELF magic/type/class/machine, program-header audit and page alignment before publication.
- Obtain actual runtime page size with sysconf; reject an unaligned library on a page-size environment requiring alignment.
- Stage on the destination filesystem, sync the staged library and atomically publish with POSIX rename.
- Retain the installed core through download/extraction/validation failure and remove temporary files.
- Serialize installs, propagate cancellation and expose missing-build/network/architecture errors.

Actual official ARM64 installation through this implementation passed on S26. Cross-architecture and malformed archive rejection have JVM coverage. No loader constructors are executed merely to populate the catalogue.

## 7. Frontend capabilities actually implemented

Modern profile values are selected only from the binary's registered legal option lists:

- `melonds_console_mode=ds`
- `melonds_touch_mode=touch` (different from legacy's `Touch`)
- `melonds_number_of_screen_layouts=1`
- `melonds_screen_layout1=top-bottom`
- `melonds_screen_gap=0`
- `melonds_secondary_screen_scale=100`

Effective persisted diagnostics confirmed these values. Additional registered layouts remain unused rather than being exposed without matching touch transforms. Existing legacy presentation/options are unchanged. Modern screen-swap preference uses its own key; legacy preference keys remain intact.

The real ARM64 binary uses software video, XRGB8888, 256×384, pitch 1024. Its observed initial maximum is 1024×576; observed timing is approximately **59.8260982881 Hz / 32728.4980469 Hz audio**, rather than assuming the documentation's nominal values. Arc uses reported timing.

Modern frontend screen swapping exchanges framebuffer halves and maps touch Y by a half-frame translation, preserving scanline order. Existing legacy touch mapping is retained. Modern controller selection uses the advertised joypad port while the core polls pointer input separately.

SET_GEOMETRY now applies validated, same-aspect software geometry synchronously, respecting the command's ignored maximum-size fields. Existing AV32 validation and rejection of unsupported sample-rate/aspect/context changes remain. Rotation zero is supported; other rotations are rejected. Modern unsupported frame-time/audio-callback registration returns false rather than claiming unused callbacks are implemented. Missing microphone/VFS/network/power interfaces use the core's tested fallback paths; no security settings were changed.

No DS OpenGL/Vulkan renderer or internal-resolution control is advertised. The unrelated Vulkan toggle is hidden for DS; its menu accurately states Software. The full graphics overhaul was not started.

## 8. Firmware and save protection

GET_SYSTEM_DIRECTORY remains the existing Arc system root. The actual modern core checks its documented `melonDS DS` subdirectory before root files. No BIOS files are copied, renamed, synthesized or deleted by this integration. DS mode remains distinct from DSi; DSi is not exposed. Missing optional files booted with built-in firmware/FreeBIOS in both tested melonDS variants.

Legacy saves and states stay at their existing locations. Modern data uses:

- Cartridge resources: `saves/cores/melondsds/games/<hash-of-original-ROM-location>/`.
- Frontend cartridge RAM: `cartridge.srm` in that directory.
- States: `saves/cores/melondsds/states/<existing-safe-game-name>/`.
- Presentation preference: `melondsds_screen_layout`.

Original ROM location, not the transient SAF staging filename, determines cartridge namespace. Paths remain stable across restarts and staging metadata changes. Moving a ROM to a different source location creates a distinct cartridge namespace; automatic save migration is intentionally absent.

The modern core exposes cartridge RAM through Libretro memory APIs. Arc loads exact-size existing RAM before execution and writes it atomically on clean game shutdown. A mismatched/unreadable existing file is preserved rather than replaced; a warning is recorded. No periodic gameplay disk writes were added. **Quit Game normally to commit modern cartridge RAM; an abrupt process kill can lose progress since the previous clean shutdown.**

Tested normal shutdown writes were 524,288 bytes for Pokémon White and 262,144 bytes for Mario Kart DS. A synthetic marker round-trip in private fixtures proved frontend RAM reload and subsequent persistence. This is not a test of a complete in-game save workflow. Legacy state files are never offered to modern loading through its state directory.

There is no automatic cartridge-save migration/import in this pass. UI messages explain independent data and incompatible legacy states. A future migration must identify Arc's actual source save, verify a backup and copy explicitly; generic RetroArch rename instructions were not applied to Arc data.

## 9. Verification and limitations

| Check | Result |
|---|---|
| Stage 1 Gradle build + JVM tests | Passed, 59 tests at that stage |
| Final Gradle testDebugUnitTest / assembleDebug / assembleDebugAndroidTest | Passed; four native ABIs built |
| Final JVM XML | **63 tests, 0 failures/errors/skips** |
| Native audio ring/concurrency, AV policy, legacy DS options, modern options/swap tests | All four suites passed |
| S26 Compose scan UI | Full paths, manual Change Folder, Direct/SAF preference switching passed |
| S26 directory storage | Multiple paths, nested/nonrecursive scanning, deduplication and saved selections passed |
| S26 BIOS storage fixtures | Two existing atomic import/backup/cache tests passed |
| S26 actual Arc native frontend | Modern and legacy each launched Pokémon White and Mario Kart DS; repeated clean sessions, responsive loops, synthetic touch/swap, state serialize/unserialize passed |
| S26 modern SRAM reload | Private marker round-trip passed |
| Final selected Android run | **5 tests passed**, 22.049 seconds |
| Independent S26 probes | DeSmuME/Mario Kart DS, Snes9x/F-Zero, Genesis Plus GX/Aladdin, mGBA/Pokémon Emerald each completed 120 frames with video/audio and clean exit |
| Gambatte minimal probe | Rejected startup because this DS-oriented probe advertises no duplicate-frame support; not treated as an Arc regression or repaired speculatively |
| S23 FE / Fold | Not connected; untested in this pass |
| 16 KiB runtime | Not available; no complete compatibility claim |
| Long interactive play, audible crackle, target accuracy of touch, real in-game saves, fold/rotation stress | Pending manual tests |
| Lint | Not rerun/claimed passed |

The standalone probes are not the production frontend. Their successful non-DS results are core smoke checks, not full Arc UI/controller/save certification. Real ROMs were opened read-only on the phone; no ROM or copyrighted BIOS downloads were supplied.

The existing BIOS, FreeBIOS/placeholder guard, diagnostics/exit recovery/raw-trace consent, audio ring/worker ownership, surface lifetime, safe unload, controller and artwork safeguards remain. DiagnosticStorageTest, which clears history, was deliberately excluded from the real-user-device run.

## 10. APK, signing and symbols

Fresh APK:
`app/build/outputs/apk/debug/app-debug.apk`

- Version 1.7.1, build 8; package com.blinkchase.arc.
- SHA-256: **5a92ecf28e35cf0d2286b1d8b63ce08812c3524ee0f9618c4a5409ce064db3c3**.
- 42,034,949 bytes; built 30 October 2026, 01:53:40 UTC/London.
- APK v2 signature verified.
- Same development certificate as the earlier tested APK; in-place install succeeded on S26.
- Native arm64-v8a, armeabi-v7a, x86 and x86_64 frontend libraries verified in the APK.
- ARM64 frontend Build ID: `ab77f781d231859d781c71807bd9c0d97c83009e`.
- Matching unstripped frontend symbols for all four ABIs:
  `app/build/outputs/native-debug-symbols/v1.7.1-8-direct-path-melondsds-frontend-symbols.zip`.
- Downloaded third-party cores are separate installations, not bundled in the APK; their matching development symbols were not supplied by Buildbot.

Bundled ARM64 libc++ retains the previously reported 4 KiB ELF-alignment limitation. Modern ARM64 and x86-64 ELF LOAD segments are 16 KiB aligned; ARMv7 is 4 KiB aligned. Alignment does not prove JIT/runtime compatibility.

The successful route used the existing JDK 21.0.12 and cached Gradle 9.7.1 CLI JAR with its instrumentation agent, `--offline --no-daemon --console=plain --stacktrace`. Managed exec permission failures were bypassed by the already-working Node child-process execution route, without changing security protections or project toolchain versions. Full logs are `logs/direct-path-stage1-build.txt` and `logs/direct-path-melondsds-final-build.txt`.

## 11. Exact source files changed in this pass

Paths below are relative to app/src/main:

- java/com/blinkchase/arc/RomDirectories.kt — new preference/access/status policy.
- java/com/blinkchase/arc/RomScanSettings.kt — new directory browser, scan UI, advanced storage routes.
- java/com/blinkchase/arc/RomScanner.kt — recursive switch, read failures, cross-mode library matching.
- java/com/blinkchase/arc/SafRomStorage.kt — recursive switch; existing grants/staging retained.
- java/com/blinkchase/arc/Screens.kt — Settings/setup routes, explicit DS selection, safe bulk-install skipping.
- java/com/blinkchase/arc/MainActivity.kt — explicit permission flow, non-destructive scan, selected-core handling, modern state/controller/layout integration.
- java/com/blinkchase/arc/CorePackage.kt — new bounded ZIP/ELF validation.
- java/com/blinkchase/arc/CoreManager.kt — catalogue overlay, staged install/provenance, runtime identity, independent remove/update.
- java/com/blinkchase/arc/CoreManagementScreen.kt — names/subtitles/recommendation, runtime version, install aliases, Update.
- java/com/blinkchase/arc/DsCoreStorage.kt — new modern save/state/preference namespaces.
- java/com/blinkchase/arc/GameLoader.kt — independent save directory, explicit-core failure behavior, runtime identity capture.
- java/com/blinkchase/arc/ControlsOverlay.kt — independent modern swap preference.
- java/com/blinkchase/arc/GameScreen.kt — accurate DS software renderer menu.
- cpp/arc_common.h and cpp/arc_common.cpp — actual modern-core identity flag.
- cpp/core.cpp — actual identity detection, modern SRAM read/atomic shutdown write.
- cpp/environment.cpp — legal modern profile selection, geometry adoption, honest callback support.
- cpp/native-lib.cpp — modern swap/touch inverse mapping.
- cpp/ds_options.h — pure legal-value and pointer helpers.

Added tests: RomDirectoryPolicyTest.kt, ModernDsIntegrationTest.kt, RomDirectoryStorageTest.kt, RomScanUiTest.kt, ModernDsDeviceTest.kt and tools/test_modern_ds.cpp. Added developer-only tools/melondsds_probe.c. Existing build/signing/package configuration was not edited in this pass.

## 12. Device handoff checklist

1. Install this APK as an update; do not uninstall or clear data.
2. Open Settings → ROM Scan Settings. Verify existing directories, add a direct path and rescan. Long-press the full path to select/copy it.
3. If Android denies access, use Grant direct storage access or Settings → Advanced → Storage Access → SAF. Verify saved directories remain after restarting.
4. Open Core Downloader. Keep legacy installed; install melonDS DS separately. Choose it explicitly under Settings → Nintendo DS Core. No existing save is migrated.
5. On S23 FE, test each core with Pokémon White and Mario Kart DS for several minutes, including menus, actual gameplay, audio, touch, swap, pause, rotation, normal Quit Game and repeated relaunch.
6. Make a fresh in-game save under modern, quit normally, reopen and verify it. Confirm legacy save/state access remains unchanged when switching back.
7. Test an existing non-DS game through normal Arc UI. Fold transitions and true 16 KiB runtime testing remain separate.
8. If Arc closes unexpectedly, reopen → Settings → Diagnostics → inspect the preceding session → Export Diagnostic Report. Include raw traces only through the explicit consent option. Record actual core name/version/hash and report the selected variant.

Primary references checked:
- https://buildbot.libretro.com/nightly/android/latest/arm64-v8a/
- https://docs.libretro.com/library/melonds_ds/
- https://raw.githubusercontent.com/JesseTG/melonds-ds/main/src/libretro/input/pointer.cpp
- Existing checked-in Libretro API definitions and the actual downloaded Android binaries.

The original Fold crash is not declared fixed. This integration gives users a separate modern choice while retaining the evidence-backed legacy safeguards.
