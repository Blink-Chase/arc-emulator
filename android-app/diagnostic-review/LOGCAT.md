# Arc Android Studio Logcat presets

Use Arc Development for day-to-day testing. It keeps all project-associated log priorities and hides the listed framework messages.

    package:mine -tag~:^VRI.* -tag:Kumiho-Kumiho -tag:InputTransport -tag:WindowOnBackDispatcher -message:"setRequestedFrameRate"

Add `name:Arc-Development` to save it under that name. Whole-tag exclusions hide warnings and errors from those tags too. Use Full Debug to inspect them. You can append `-tag:ImeTracker -tag:InsetsController -tag:InsetsSourceConsumer` if you also want to hide those tags.

For a minimal filter use `package:mine -tag~:^VRI.*`. For touch-message filtering alone use `package:mine -message:"ViewPostIme pointer"`.

## Gameplay

    name:Arc-Gameplay package:mine & (tag~:"^Arc(Native|Audio|Video|Input|Core|Save|Performance|GameError|DsError).*" | tag~:"^(Arc|GameScreen|GameLoader|CoreManager|SurfaceView|AudioTrack|AAudio|AudioFlinger|OpenGLRenderer|HWUI|libEGL|libGLESv2|Vulkan|vulkan|GraphicsEnvironment|Choreographer|AndroidRuntime|libc|DEBUG|libretro|RetroArch|PCSX2|Dolphin|Flycast|PPSSPP|Yabause|Mednafen|melonDS|DeSmuME|PicoDrive|PUAE|VICE|Mupen64Plus)$" | tag~:^Adreno.* | level:WARN | is:crash | is:stacktrace)

## Artwork

    name:Arc-Artwork package:mine & (tag~:^ArcArtwork.* | tag~:"^(ArcPlatform|ArcLibrary|ArcDatabase|ArcScanner)$")

## Full project output

    name:Arc-Full-Debug package:mine

## Optional system crash and GPU view

Use a second tab when the crash, GPU driver, or audio service is in another process.

    name:Arc-System-Crash is:crash | is:stacktrace | tag~:"^(AndroidRuntime|DEBUG|libc|crash_dump64|crash_dump32|tombstoned|SurfaceFlinger|AudioFlinger|Vulkan|vulkan)$" | tag~:^Adreno.*

For a completely unfiltered device view, clear the query field.

## Save and set the default

1. Open **View → Tool Windows → Logcat** and paste a named query into its filter field.
2. Open **Show history** and star the named query. Repeat for the other presets you use.
3. Open **File → Settings → Tools → Logcat** and paste Arc Development into the default filter for new Logcat windows. Existing tabs keep their current queries.

The package:mine term matches project-associated packages, including Android and Samsung code running inside Arc's process. It can miss GPU and crash messages emitted by external processes. The system crash view omits that restriction.

Arc's normal diagnostic export separately filters recognized routine messages by tag, message, and severity. Changing either viewer filter leaves device-wide Logcat, adaptive refresh rate, and gameplay rendering behavior intact.

[Android Studio Logcat reference](https://developer.android.com/studio/debug/logcat)
