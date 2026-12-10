# Arc Emulator v1.7.1 artwork and platform verification

The debug APK built successfully. All 122 JVM tests, 13 targeted Android emulator tests, and 18 public live artwork fixtures passed. Samsung acceptance is still open. ADB listed only the isolated emulator, so the 94-game device library, its 20 unresolved entries, and the previous Gran Turismo 4 image were unavailable for read-only inspection.

## Confirmed defects and changes

- A generic `Sega` directory overrode format detection and sent Saturn media to the Genesis group. Direct scans, Storage Access Framework scans and one-off imports now use disc or cartridge evidence first. CUE detection reads the referenced data track. CHD detection checks the container header and uses explicit system folders or narrowly identified titles. An ambiguously named CHD in a shared folder can remain unclassified. Arc does not decode arbitrary CHDs during a scan. Sega CD and 32X evidence is recognized and continues to use Arc’s Genesis-family grouping.
- On refresh, a verified Genesis-to-Saturn correction updates the existing row. The row ID, ROM path, name, favourites and play history are retained. Arc then resolves the Saturn core family. A manual cover survives. An obsolete automatic cover is eligible for replacement and an in-flight old-platform write is rejected. Arc does not relocate saves or states. The existing Saturn cores still determine which saves or states they can read.
- Primary cover lookup uses original Libretro `Named_Boxarts`, official Libretro GitHub `Named_Boxarts`, then ScreenScraper front-facing `box-2D`. Existing metadata and trusted source paths identify known screenshots, title screens, wrong-platform images and mismatched verified releases. Arc displays the placeholder while a replacement is pending, preserves manually assigned artwork, and retains the previous image file until the replacement commits. The Room update checks the expected row ID, path, platform, previous cover and provider. Room remains schema version 7.
- Known release aliases identify the Gran Turismo 4 retail covers and distinguish AfterBurner88 from AfterBurner89. The matching changes keep sequel numbers and reject conflicting regions and editions. Equivalent filename variants can be tried in a bounded order. Incomplete catalogues and temporary provider failures remain retryable. Persistent catalogue reuse, ETags, stale data, and GitHub tree recovery remain in place. A malformed HTTP 200 is rejected with a validation reason and the next eligible candidate can be tried.
- Typed cooldowns distinguish ambiguous matches, authentication, temporary failures, invalid images, confirmed absence, and rate limiting. Matching keys include policy, game identity and available catalogue revision. Retrying after a platform or matching-policy change keeps independent rate-limit protection. The automatic check still runs after startup, refresh, import and resumption. Home card dismissal stays tied to the operation. Progress and logs include deferred and cooldown-held entries in the unresolved total.

## Platform and release evidence

| Game | Reported Samsung assignment | Verified fixture result | Live cover |
| --- | --- | --- | --- |
| Sega Rally Championship | Genesis | Saturn with synthetic CUE/BIN and shared Sega folder | `Sega Rally Championship (USA).png` |
| Sega Touring Car Championship | Genesis | Saturn with a valid synthetic CHD header and the exact title | `Sega Touring Car Championship (USA).png` |
| Gran Turismo 4 | PS2, wrong-looking image | Retail serial `SCUS-97328`, `Named_Boxarts`, decoded at 512 × 725 | `Gran Turismo 4 (USA, Canada) (v1.01).png` |
| AfterBurner88 | Amiga, missing art reported | 1988 Argonaut/Activision release, including the WHDLoad package variant | `After Burner.png` |
| AfterBurner89 | Separate Amiga fixture | 1989 WeeBee/Sega release | `After Burner (USA) (Sega).png` |

The Samsung’s previous GT4 artwork type and source are unknown. Both the North American and European replacements were inspected visually and show genuine front covers. The Activision After Burner front and the Sega-branded front have different retail art. The two filenames are release-specific in Arc. [WHDLoad After Burner ’88](https://whdload.de/games/AfterBurner88.html) · [WHDLoad After Burner 2](https://whdload.de/games/AfterBurner89.html) · [Libretro Amiga index](https://thumbnails.libretro.com/Commodore%20-%20Amiga/Named_Boxarts/) · [1989 Sega release advertisement](https://www.commodore.ca/wp-content/uploads/2016/01/run_issue_72_1989_dec-1989.pdf)

## Live results

The final opt-in run sent public fixture names through the production downloader on a Pixel 4 AVD. All 18 returned validated and persisted box art from official GitHub raw repositories. The original server returned 404 for the tested requests. The GitHub Trees API was rate limited with HTTP 403. Bounded direct requests supplied the images. Live results establish the downloader and local store path for public fixtures. The separate Android regression suite exercises Room updates and the visible poster.

| Fixture | Exact GitHub file obtained |
| --- | --- |
| Pokémon White Version, DS | `Pokemon - White Version (USA, Europe) (NDSi Enhanced).png` |
| Gran Turismo, PS1 | `Gran Turismo (USA).png` |
| Gran Turismo 4, PS2 | `Gran Turismo 4 (USA, Canada) (v1.01).png` |
| Pokémon FireRed Version, GBA | `Pokemon - FireRed Version (USA, Europe) (Rev 1).png` |
| Mario Kart Double Dash, GameCube | `Mario Kart - Double Dash!! (USA).png` |
| Mario Kart Wii, Wii | `Mario Kart Wii (USA) (En,Fr,Es).png` |
| AfterBurner_v1.0_88_0095, Amiga | `After Burner.png` |
| Bonk 3, TurboGrafx-16 | `Bonk 3 - Bonk's Big Adventure (USA).png` |
| Final Fantasy, WonderSwan Color | `Final Fantasy (Japan).png` |
| Battlezone 2000 (1996), Lynx | `Battlezone 2000 (USA, Europe).png` |
| Cruis’n USA GoodTools revision 1.2, N64 | `Cruis'n USA (USA).png` |
| Kaze no Klonoa, WonderSwan | `Kaze no Klonoa - Moonlight Museum (Japan).png` |
| Pinball Jam (1992), Lynx | `Pinball Jam (USA, Europe).png` |
| Street Fighter II Turbo GoodTools, SNES | `Street Fighter II Turbo (Europe).png` |
| AfterBurner88, Amiga | `After Burner.png` |
| AfterBurner89, Amiga | `After Burner (USA) (Sega).png` |
| Sega Rally Championship, Saturn | `Sega Rally Championship (USA).png` |
| Sega Touring Car Championship, Saturn | `Sega Touring Car Championship (USA).png` |

The first pass exposed rate-limit-dependent failures for Battlezone 2000 and Pinball Jam. Narrow aliases for their known legacy filenames now resolve to the releases in Libretro’s index. Cruis’n USA returned a non-image HTTP 200 for its exact revision and Arc succeeded with the verified regional candidate. Relevant repository entries include `NEC_-_PC_Engine_-_TurboGrafx_16`, `Bandai_-_WonderSwan_Color`, `Sega_-_Saturn`, `Sega_-_Mega_Drive_-_Genesis`, `Atari_-_2600`, `Atari_-_7800`, and `Atari_-_Lynx`. The mapping source is Libretro’s submodule list, with individual raw results shown above. [Libretro repository mappings](https://github.com/libretro-thumbnails/libretro-thumbnails/blob/master/.gitmodules) · [Official Lynx box-art index](https://thumbnails.libretro.com/Atari%20-%20Lynx/Named_Boxarts/)

The Samsung counts were 94 library entries, 26 scheduled, six updated, 19 unavailable, one deferred, and 20 skipped on a later refresh. Its aggregate GitHub outcomes were 10 no matches, nine ambiguities and one invalid image, with ScreenScraper authentication required for 20 lookups. These totals cannot identify individual games, correlate causes across providers, or show which records now recover. No genuine provider absence has been established for those 20 games. ScreenScraper still requires its approved developer ID, developer password and application name. Optional user credentials are separate. Authentication and media retrieval remain unverified live. Mocked tests cover missing and rejected authentication, quota outcomes and the full fallback chain.

## Logging

`VRI`, `View`, input dispatch, IME, back navigation and insets messages originate in the Android window stack. `Kumiho-Kumiho` is Samsung-specific. Arc resolved Compose UI 1.12.0. Its `AndroidComposeView.dispatchDraw` can issue `Api35Impl.setRequestedFrameRate` requests and includes unchanged-vote guards. The captured stack identifies that path. It does not establish that recomposition alone generated every message. Arc now avoids the continuous decorative XMB wave and the animated indeterminate checking bar. It also removes per-ROM scan messages and routine native directory callbacks that printed full paths. High refresh rate, frame pacing, input and rendering settings were kept intact. [AndroidX frame-rate vote fix](https://android.googlesource.com/platform/frameworks/support/%2B/59e21467962fe232cad57ca257cd1715b84ba9b4)

Replaying the normal diagnostic exclusions against the archived Samsung capture from 11 September 2026 retained 596 of 1,334 Arc-associated lines, including all 26 warnings and errors. The 738 excluded lines included 537 VRI frame-rate votes. This measures filtering on the archived messages. A fresh Samsung trace is needed to measure changes to messages emitted by the device. Native crash and audio diagnostics remain available.

Advanced artwork output is bounded and uses per-game operation IDs. This excerpt is from the final emulator run.

```text
D ArcArtwork.Catalog: op=live/PS2/2 repo=Sony_-_PlayStation_2 cache=miss
D ArcArtwork.Storage: op=live/PS2/2 decoded=true committed=true type=Named_Boxarts dimensions=512x725 bytes=253911
D ArcArtwork.Storage: op=live/N64/10 rejected file=https://raw.githubusercontent.com/libretro-thumbnails/Nintendo_-_Nintendo_64/master/Named_Boxarts/Cruis%27n%20USA%20(USA)%20(Rev%202).png reason=non-image response
D ArcArtwork.Storage: op=live/N64/10 decoded=true committed=true type=Named_Boxarts dimensions=512x374 bytes=441851
```

[Android Studio Logcat presets](LOGCAT.md) includes Development, Gameplay, Artwork, Full Debug and a system crash view. Favourite the named queries using Logcat history. Set Arc Development under **File → Settings → Tools → Logcat** for new tabs. Query syntax was checked against the official reference. Applying the presets in the installed IDE remains a manual check.

## Changed areas and build

- Scan and reconciliation use `SegaDiscDetection.kt`, `RomScanner.kt`, `SafRomStorage.kt`, `Utils.kt`, `MainActivity.kt` and the conditional query in `db/GameDatabase.kt`.
- Cover policy, matching and queue changes use `ArtworkCoverPolicy.kt`, `ArtworkLookup.kt`, `ArtworkMatching.kt`, `LibretroArtworkCatalogue.kt`, `ArtworkStore.kt`, `ScraperService.kt`, `ArtworkTrace.kt`, `ArtworkUpdates.kt` and `ArtworkStatusCard.kt`. UI binding is in `Components.kt` and `Screens.kt`.
- Logging reductions include `DiagnosticPolicy.kt`, `Diagnostics.kt`, `CoreManagementScreen.kt` and `app/src/main/cpp/environment.cpp`.
- Added or extended tests in `ArtworkPlatformReliabilityTest.kt`, `ArtworkLookupTest.kt`, `ArtworkUpdateTest.kt`, `ArtworkStorageTest.kt` and `ArtworkLiveProviderTest.kt`. The existing `RomScanUiTest.kt` now exercises the current ROM folder controls. Its old `Change Folder` target had already been removed from the production UI.
- `:app:assembleDebug`, `:app:testDebugUnitTest`, and `:app:assembleDebugAndroidTest` succeeded. The [debug APK](../app/build/outputs/apk/debug/app-debug.apk) is 44,015,135 bytes. The emulator tests covered Room, scanner and storage, three layout widths, artwork status, dismissal, recovery and diagnostics. The JVM suite covers mocked provider outcomes, matching, suspension, cancellation and cooldowns. The live fixture run was separate. No APK was installed on the Samsung.

## Physical-device acceptance checklist

1. In the existing Samsung installation, capture the 20 outstanding game names, current platform and artwork metadata, and the GT4 cover with read-only diagnostics. Keep the export local.
2. With approval to install the candidate, refresh the same library. Verify that both racing games move into Saturn with the same entries, favourites and play history. Confirm Saturn core selection and inspect save and state availability from the existing names and paths.
3. Verify that GT4 displays the correct retail front for its region and that AfterBurner88 displays the Activision front. Check manually assigned covers before and after Repair Missing Artwork. For a replaced cover, confirm the new thumbnail appears without restarting.
4. Match all 20 entries to fresh queue summaries. Record which recovered, which are genuinely unavailable, and which remain ambiguous, rate limited, temporarily deferred, or authentication blocked.
5. Open Arc online, refresh, import a game, then repeat offline. Confirm the card reflects actual work, dismisses through navigation and rotation, and leaves the operation running. Start and exit gameplay during an active batch. Check that downloads pause, resume and leave offline covers accessible after restarting. Repeat on a narrow phone and folded and unfolded layouts.
6. Compare an equivalent idle and navigation sequence in Full Debug before and after the update. Verify Android Studio’s Development preset hides routine informational noise while preserving relevant audio, rendering and crash output. Where approved ScreenScraper credentials are available, verify an authenticated fallback request separately.

The dedicated Artwork Manager, advanced queue controls, artwork storage controls, alternative cover selection and expanded provider/account settings remain deferred to v1.8.0.
