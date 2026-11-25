# Stage E — graphics and performance implementation plan

Status: planning only, 29 October 2026. No preset/advanced graphics controls were added to production.

## Current implementation and constraints

- `environment.cpp` stores option defaults in a global `unordered_map<string,string>`. It handles legacy variables, v1, some v2 and v1 international definitions, but advertises option API version 1. It does not preserve a complete capability schema (labels, categories, legal values, restart requirements and visibility callbacks). Full v2 international handling must be added before claiming complete support.
- Several responses bypass that map. DS layouts are pinned to top/bottom because the frontend performs screen swapping; touch modes are hardcoded. Other consoles also have hardcoded compatibility profiles. A future resolver must explicitly incorporate these contracts, rather than letting the UI claim that an ignored value was applied.
- The existing Software/Vulkan switch is `KEY_PS2_VULKAN` and affects PCSX2. It is not a melonDS renderer switch. Arc currently rejects DS hardware-context requests. Android HWUI Vulkan messages do not establish the Libretro core's rendering backend.
- Diagnostics now captures effective queried option values, the library-reported identity, architecture and a file fingerprint. Requested-value capture is not yet a complete list of all supported options.
- Current DS presentation assumes two equal vertically stacked screens. A layout with a gap, single screen, hybrid layout or higher resolution cannot be enabled safely until rendering and inverse touch transforms share one layout model.
- Legacy melonDS and melonDS DS must have separate capability profiles. They can use overlapping option prefixes with different value vocabularies. Never select a profile using a display label alone.

## Capability and option mapping

These are candidate mappings, not promises that every binary exposes them. Validate exact registered keys/values against the installed binary and its fingerprint before exposing controls.

| Setting | Ownership / candidate mapping | Availability and restart rule |
|---|---|---|
| Emulation renderer | Core option schema. Legacy builds may expose `melonds_opengl_renderer`; melonDS DS uses different renderer definitions such as `melonds_render_mode` | Only advertise a renderer if this exact build offers it and Arc implements its requested context. Restart for renderer changes. Arc's current DS hardware rejection must be addressed before offering DS hardware rendering. |
| Internal resolution | Candidate `melonds_opengl_resolution`, mapped from the core's registered legal values | Hardware feature where supported; window resizing is not internal resolution. Do not show for software-only builds. Use restart unless the core documents safe live updates. |
| Threaded software rendering | Candidate `melonds_threaded_renderer` | Expose only when registered. Validate stability and savestate behavior per build. |
| Filtering | Frontend nearest/linear texture sampling when a texture presenter exists, or a separately named supported core filter | Current software `ANativeWindow` presenter has no selectable filter. Implement and test before showing this control. |
| Aspect / fit / integer scaling | Frontend presentation geometry, existing `KEY_SCREEN_SCALE` integration | Live update; preserve aspect and calculate from actual window bounds. Do not confuse with core resolution. |
| DS dual-screen layout | Shared frontend layout model plus a compatible, declared core layout | Live frontend screen swap already exists. Top/bottom, side-by-side, focus and hybrid arrangements need tested rendering/touch transforms before exposure. |
| DS gap / position | Frontend layout or exact supported core option (`melonds_screen_gap` is a candidate) | Never apply both frontend and core gaps. Live only after mapping is verified. |
| Performance counters | Existing FPS/audio counters (`KEY_SHOW_FPS`) | Optional overlay; use sampled counters. Never enable frame-by-frame persistent logging by default. |
| Other core options | Registered labels, categories, defaults, values and visibility | No generic guessed values, no options copied from standalone melonDS Android documentation. |

The standalone Android melonDS app, legacy Libretro melonDS, and melonDS DS are different integrations. Upstream melonDS DS supports Android ARM64, but its documented Android build configuration excludes desktop OpenGL. Its newer compute renderer availability on desktop does not imply Android support. Verify the selected Android build rather than promising OpenGL or resolution scaling based on the project name.

## Configuration model

Use one resolver with this exact precedence:

`Game overrides → Core overrides → Global defaults → Registered core defaults`

Persist a versioned JSON document or a Room-backed equivalent with atomic transactions:

```json
{
  "schemaVersion": 1,
  "global": {"frontend.aspect": "fit"},
  "cores": {
    "stable-core-id": {
      "profileVersion": 1,
      "validatedBinarySha256": "...",
      "frontend": {},
      "coreOptions": {}
    }
  },
  "games": {
    "stable-library-game-id": {
      "stable-core-id": {"frontend": {}, "coreOptions": {}}
    }
  }
}
```

- Use an existing stable library identity or a durable generated ID, not a title string or a transient SAF staging path.
- Identify cores independently of a human-readable version. Preserve reported name/version, binary fingerprint, profile revision and option-schema fingerprint as validation metadata.
- Store only explicit overrides. Missing keys inherit. Removing a game override must not mutate core/global configuration.
- Resolve on a serial owner of the emulation session; pass an immutable snapshot to the emulation thread. Apply changes there between core calls. UI threads must not write into the core option map.
- Distinguish frontend options from core options in storage, validation and exports.
- Handle removed/renamed options through explicit versioned mappings. Quarantine unknown/invalid values, show an explanation and inherit the current core default. Never guess a replacement value or delete unrelated preferences.
- Respect runtime visibility updates and the core's supported `GET_VARIABLE_UPDATE` contract.
- Capture requested, effective and inherited-source values separately. Show a restart indicator and apply pending restart changes only after a clean stop/relaunch.

## Presets

Presets expand into supported values through each capability profile. They are not labels stored in place of real settings.

| Preset | Policy |
|---|---|
| Compatibility | Use a validated renderer/profile, native internal resolution where selectable, conservative effects, and tested threading settings. No automatic JIT or driver changes without evidence. |
| Balanced | Core's validated defaults plus modest improvements only where measured and supported. Default preset for new configurations. |
| Quality | Higher internal resolution and selected supported enhancements. Warn about expected performance cost without promising a fixed frame rate. |

Different presets may resolve identically on a software-only core. Say so explicitly. Do not invent extra effects to make the choices look different. Manual edits produce a Custom state; resetting a preset removes only the appropriate scope's overrides.

## Proposed UI

- Settings → Graphics & Performance: global frontend defaults, default preset policy, scope explanation.
- Core details → Graphics & Performance: only the installed core's supported settings, actual binary identity and restart badges.
- In-game menu / game details → Graphics & Performance: game/core scope selector, inherited value and source on every row, Restore inherited action.
- Separate reset confirmations: Reset game overrides; Reset core overrides. State precisely which scope is affected; neither resets saves, controls or other cores.
- DS Layout: visual preview of the supported arrangement with tested pointer hit regions. No unsupported layout placeholders.

## Implementation order and acceptance gates

1. Ship and device-validate the diagnostic/crash pass first. Establish 4 KB and 16 KB baselines and retain matching symbols.
2. Capture the full option schema and context capabilities without executing a core merely to populate Settings. Cache schema from legitimate launches, tied to binary fingerprint.
3. Implement and unit-test the pure precedence resolver, validation, migrations and independent reset operations.
4. Replace ad-hoc option-map access with session snapshots and emulation-thread commands. Preserve existing compatibility profiles explicitly.
5. Implement frontend aspect/filter/layout capabilities and shared inverse touch transforms. Validate folded/unfolded bounds, orientation, letterboxing and screen swapping.
6. Add per-core mappings and real presets after measuring available devices. Validate restart transitions, failed renderer requests and clean resource ownership.
7. Add the scoped UI with inheritance/source labels, accessibility and compact mobile layouts.
8. Add game-specific overrides last, with two-games/same-core regression tests proving isolation and persistence across upgrades.

## melonDS DS adoption is a separate change

Recommend evaluating it as an independently installed opt-in core, not replacing legacy `melonds` during this crash pass. Requirements:

1. Separate core ID, destination filename, catalogue description, pinned Android artifact provenance and ABI/ELF audit.
2. Audit environment requirements (including option v2/visibility, save RAM, VFS/content callbacks, microphone and supported graphics contexts) against the exact build.
3. Separate settings and savestate namespaces. Libretro documents legacy savestates as incompatible with melonDS DS.
4. Back up cartridge saves before offering an explicit copy/import. Upstream describes `.sav` versus `.srm` migration, but Arc's own save paths and frontend SRAM serialization must be verified first; do not simply rename a folder.
5. Keep the legacy core, its saves and its states available for rollback. Default selection remains unchanged until an explicitly reviewed migration is implemented and tested.

Primary references checked during this pass:

- https://docs.libretro.com/library/melonds/
- https://docs.libretro.com/library/melonds_ds/
- https://github.com/JesseTG/melonds-ds/blob/main/README.md
- https://git.libretro.com/libretro/melonds-ds/-/tree/v1.1.8 (Android build and renderer constraints; verify again for the selected newer artifact)
