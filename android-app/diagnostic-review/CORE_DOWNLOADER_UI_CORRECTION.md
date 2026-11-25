# Core Downloader UI correction

30 October 2026. Arc 1.7.1 build 8.

- Restored the original gold star icon in place of the Recommended badge text.
- Installed cards show Delete only while update state is current or unknown.
- Update is offered only after an official current-ABI download is validated and its extracted library SHA-256 differs from the installed library. Catalogue version labels and timestamps alone do not trigger updates. Rolling build updates may keep the same reported emulation version.
- Checks run off the UI thread, at most two at once. Verified remote hashes are cached with strong HTTP ETags for conditional requests. Failed/offline checks never manufacture an update.
- Update uses the existing safe installer, fetching the latest archive afresh. Successful installation records its hash/validator, clears the Update action and leaves Delete.
- No installed core was updated or removed during testing.

Verification: 67 JVM tests passed, zero failures/errors/skips. Two S26 Ultra Android tests passed: star/Update/Delete transitions and a live official-artifact comparison (current, altered private fixture, matching fixture). The real installed library remained unchanged.

Fresh APK: app/build/outputs/apk/debug/app-debug.apk
SHA-256: d42ee2f8dc8c1a32fb4b08510f1c8c2734c79c37b863251f5c56cb7775a92013
Built: 2026-10-30T02:12:24.887Z
Package com.blinkchase.arc, version 1.7.1/build 8. APK signature verified; existing development certificate retained. In-place installation on S26 succeeded.

Changed production files: CoreManagementScreen.kt, CoreManager.kt, new CoreUpdateChecker.kt. Tests: CoreUpdatePolicyTest.kt, CoreCardActionsTest.kt, CoreUpdateLiveTest.kt. No native, BIOS, scanning, save or emulator changes.
