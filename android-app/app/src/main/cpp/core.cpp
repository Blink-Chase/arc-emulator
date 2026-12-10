#include <cmath>
#include "core.h"
#include "audio.h"
#include "audio_metrics.h"
#include "environment.h"
#include "input.h"
#include "video.h"
#include "vulkan_bridge.h"
#include <dlfcn.h>
#include <fstream>
#include <string>
#include <malloc.h>
#include <cerrno>
#include <cstdint>
#include <sys/mman.h>
#include <unistd.h>
#include <sys/stat.h>
#include <vector>
#include <cstring>

int64_t ArcSteadyUs() {
    return std::chrono::duration_cast<std::chrono::microseconds>(
            std::chrono::steady_clock::now().time_since_epoch())
            .count();
}

int64_t EmuCallBlockedMs() {
    const int64_t start = g_coreCallStartUs.load();
    if (start == 0)
        return 0;
    return (ArcSteadyUs() - start) / 1000;
}

namespace {
    bool g_coreGameLoaded = false;
    std::string g_coreLoadError;

    bool g_coreInitialized = false;

    bool g_modernSramWritable = false;
    bool ModernSram(void *&data, size_t &size) {
        auto getData = reinterpret_cast<void *(*)(unsigned)>(dlsym(g_coreHandle, "retro_get_memory_data"));
        auto getSize = reinterpret_cast<size_t (*)(unsigned)>(dlsym(g_coreHandle, "retro_get_memory_size"));
        if (!getData || !getSize) return false;
        size = getSize(RETRO_MEMORY_SAVE_RAM);
        data = getData(RETRO_MEMORY_SAVE_RAM);
        return data && size > 0 && size <= 64 * 1024 * 1024;
    }
    void LoadModernSram() {
        g_modernSramWritable = false;
        if (!g_isModernDsCore.load()) return;
        void *data = nullptr; size_t size = 0;
        if (!ModernSram(data, size)) { LOGW("Modern DS SRAM is unavailable"); return; }
        const std::string path = g_saveDir + "/cartridge.srm";
        struct stat existing{};
        if (stat(path.c_str(), &existing) != 0) {
            g_modernSramWritable = errno == ENOENT;
            return;
        }
        if (existing.st_size != static_cast<off_t>(size)) {
            LOGW("Modern DS SRAM size mismatch; preserving file without loading or replacing it");
            return;
        }
        FILE *file = fopen(path.c_str(), "rb");
        if (!file) return;
        std::vector<unsigned char> saved(size);
        const bool complete = fread(saved.data(), 1, size, file) == size && !ferror(file);
        fclose(file);
        if (complete) {
            memcpy(data, saved.data(), size);
            g_modernSramWritable = true;
            LOGI("Modern DS SRAM loaded: %zu bytes", size);
        }
    }
    void SaveModernSram() {
        if (!g_isModernDsCore.load() || !g_modernSramWritable) return;
        void *data = nullptr; size_t size = 0;
        if (!ModernSram(data, size)) return;
        const std::string path = g_saveDir + "/cartridge.srm";
        const std::string temp = path + ".tmp";
        FILE *file = fopen(temp.c_str(), "wb");
        if (!file) { LOGE("Could not stage modern DS SRAM"); return; }
        bool ok = fwrite(data, 1, size, file) == size;
        ok = fflush(file) == 0 && ok;
        ok = fsync(fileno(file)) == 0 && ok;
        ok = fclose(file) == 0 && ok;
        if (ok) ok = rename(temp.c_str(), path.c_str()) == 0;
        if (!ok) unlink(temp.c_str());
        LOGI("Modern DS SRAM shutdown write: %s (%zu bytes)", ok ? "saved atomically" : "failed; previous save preserved", size);
    }

    // Android owns fatal-signal handling. Jumping out of arbitrary C++/core
    // frames skips destructors and may leave mutexes/resources corrupted.
    template <typename Fn>
    bool InvokeGuardedCoreCall(int kind, Fn &&fn) {
        g_coreCallKind.store(kind);
        g_coreCallStartUs.store(ArcSteadyUs());
        fn();
        g_coreCallStartUs.store(0);
        g_coreCallKind.store(0);
        return true;
    }
} // namespace

const char *CoreLoadError() { return g_coreLoadError.c_str(); }

bool LoadCore(const char *libPath) {
    g_coreLoadError.clear();
    UnloadCore();
    g_isModernDsCore.store(false);

    g_useHwRender = false;
    g_useVulkan = false;
    g_hwRender = {};
    g_avInfo = {};
    g_reportedSampleRate.store(0);
    g_reportedFrameRate.store(0);
    g_pixelFormat.store(RETRO_PIXEL_FORMAT_0RGB1555);
    g_coreVariables.clear();
    ArcCheckpoint("core_library_load_begin");
    g_coreHandle = dlopen(libPath, RTLD_NOW | RTLD_LOCAL);
    if (!g_coreHandle) {
        const char *error = dlerror();
        g_coreLoadError = error ? error : "Unknown dlopen failure";
        LOGE("Failed to load core: %s", g_coreLoadError.c_str());
        ArcCheckpoint("core_library_load_failed");
        return false;
    }
    g_isDolphinCore.store(std::string(libPath).find("dolphin") != std::string::npos);
    g_isPcsx2Core.store(std::string(libPath).find("pcsx2") != std::string::npos);
    g_isDsCore.store(std::string(libPath).find("melonds") != std::string::npos ||
            std::string(libPath).find("desmume") != std::string::npos);
    g_isAmigaCore.store(std::string(libPath).find("puae") != std::string::npos);
    g_isN64Core.store(std::string(libPath).find("mupen64plus") != std::string::npos ||
            std::string(libPath).find("parallel_n64") != std::string::npos);
    g_isPs1Core.store(std::string(libPath).find("swanstation") != std::string::npos ||
            std::string(libPath).find("duckstation") != std::string::npos ||
            std::string(libPath).find("pcsx_rearmed") != std::string::npos);
    // SwanStation is tracked separately: it is the one PS1 core that needs a
    // DualShock announced on port 0, which is what makes it read input at all.
    g_isSwanStationCore.store(std::string(libPath).find("swanstation") != std::string::npos);

    ArcCheckpoint("core_library_loaded_ok");
    LOGI("Core opened successfully");

    core_init = (retro_init_t)dlsym(g_coreHandle, "retro_init");
    core_load_game = (retro_load_game_t)dlsym(g_coreHandle, "retro_load_game");
    core_run = (retro_run_t)dlsym(g_coreHandle, "retro_run");
    core_deinit = (retro_deinit_t)dlsym(g_coreHandle, "retro_deinit");
    core_unload_game = (retro_unload_game_t)dlsym(g_coreHandle, "retro_unload_game");
    core_reset = (retro_reset_t)dlsym(g_coreHandle, "retro_reset");
    core_serialize_size = (retro_serialize_size_t)dlsym(g_coreHandle, "retro_serialize_size");
    core_serialize = (retro_serialize_t)dlsym(g_coreHandle, "retro_serialize");
    core_unserialize = (retro_unserialize_t)dlsym(g_coreHandle, "retro_unserialize");
    core_set_environment = (retro_set_environment_t)dlsym(g_coreHandle, "retro_set_environment");
    core_set_video_refresh = (retro_set_video_refresh_t)dlsym(g_coreHandle, "retro_set_video_refresh");
    core_set_audio_sample = (retro_set_audio_sample_t)dlsym(g_coreHandle, "retro_set_audio_sample");
    core_set_audio_sample_batch = (retro_set_audio_sample_batch_t)dlsym(g_coreHandle, "retro_set_audio_sample_batch");
    core_set_input_poll = (retro_set_input_poll_t)dlsym(g_coreHandle, "retro_set_input_poll");
    core_set_input_state = (retro_set_input_state_t)dlsym(g_coreHandle, "retro_set_input_state");
    core_get_system_av_info = (retro_get_system_av_info_t)dlsym(g_coreHandle, "retro_get_system_av_info");
    core_get_system_info = (retro_get_system_info_t)dlsym(g_coreHandle, "retro_get_system_info");
    core_set_controller_port_device = (retro_set_controller_port_device_t)dlsym(g_coreHandle, "retro_set_controller_port_device");

    auto apiVersion = reinterpret_cast<unsigned (*)()>(dlsym(g_coreHandle, "retro_api_version"));
    if (!apiVersion || apiVersion() != RETRO_API_VERSION || !core_init || !core_deinit ||
        !core_load_game || !core_unload_game || !core_run || !core_get_system_info ||
        !core_get_system_av_info || !core_set_environment || !core_set_video_refresh ||
        !core_set_audio_sample || !core_set_audio_sample_batch || !core_set_input_poll || !core_set_input_state) {
        g_coreLoadError = "Invalid Libretro API or missing required core functions";
        LOGE("%s", g_coreLoadError.c_str());
        dlclose(g_coreHandle); g_coreHandle = nullptr;
        ArcCheckpoint("core_interface_failed");
        return false;
    }
    struct retro_system_info actual = {};
    core_get_system_info(&actual);
    g_isModernDsCore.store(actual.library_name && std::strcmp(actual.library_name, "melonDS DS") == 0);
    LOGI("IDENTITY name=%s version=%s extensions=%s fullpath=%d page_size=%ld",
         actual.library_name ? actual.library_name : "unknown",
         actual.library_version ? actual.library_version : "unknown",
         actual.valid_extensions ? actual.valid_extensions : "unknown",
         actual.need_fullpath, sysconf(_SC_PAGESIZE));
    ArcCheckpoint("core_interface_validated_ok");
    ArcCheckpoint("callbacks_registration_begin");
    if (core_set_environment) core_set_environment(EnvironmentCallback);
    if (core_set_video_refresh) core_set_video_refresh(VideoRefreshCallback);
    if (core_set_audio_sample) core_set_audio_sample(AudioSampleCallback);
    if (core_set_audio_sample_batch) core_set_audio_sample_batch(AudioSampleBatchCallback);
    if (core_set_input_poll) core_set_input_poll(InputPollCallback);
    if (core_set_input_state) core_set_input_state(InputStateCallback);

    // DIAG: SwanStation was observed calling retro_input_poll every frame while
    // never calling retro_input_state, which means it had no usable state
    // callback. Log the resolved pointers so a failed dlsym is visible instead
    // of silently leaving the core without input.
    LOGI("INPUT_DIAG: callbacks poll=%p state=%p controller_port_device=%p",
         (void *)core_set_input_poll, (void *)core_set_input_state,
         (void *)core_set_controller_port_device);
    if (!core_set_input_state)
        LOGE("INPUT_DIAG: retro_set_input_state MISSING - core cannot read buttons");
    if (!core_set_input_poll)
        LOGE("INPUT_DIAG: retro_set_input_poll MISSING");

    ArcCheckpoint("callbacks_registered_ok");
    LOGI("Core loaded: %s", libPath);
    return true;
}

void UnloadCore() {
    if (g_coreHandle) {
        LOGI("UNLOAD: starting core deinit");
        g_isRunning.store(false);
        std::this_thread::sleep_for(std::chrono::milliseconds(200));

        if (g_coreWedged.load()) {
            LOGW("UNLOAD: core is wedged - skipping unload_game/deinit/dlclose");
            g_coreHandle = nullptr;
        } else {
            if (g_coreGameLoaded && core_unload_game) {
                SaveModernSram();
                LOGI("UNLOAD: calling retro_unload_game");
                const bool unloadOk = InvokeGuardedCoreCall(3, [&]() {
                    core_unload_game();
                });
                if (!unloadOk) {
                    LOGE("COREFAULT: retro_unload_game() faulted");
                    g_coreWedged.store(true);
                    g_coreHandle = nullptr;
                }
            }
            if (g_coreHandle && core_deinit && g_coreInitialized) {
                LOGI("UNLOAD: calling retro_deinit");
                const bool deinitOk = InvokeGuardedCoreCall(4, [&]() {
                    core_deinit();
                });
                if (!deinitOk) {
                    LOGE("COREFAULT: retro_deinit() faulted");
                    g_coreWedged.store(true);
                    g_coreHandle = nullptr;
                }
            }
            if (g_coreHandle) {
                LOGI("UNLOAD: dlclose core");
                dlclose(g_coreHandle);
                g_coreHandle = nullptr;
            }
        }
    }
    g_coreGameLoaded = false;
    g_coreInitialized = false;
    g_isDolphinCore.store(false);
    g_isPcsx2Core.store(false);
    g_isDsCore.store(false);
    g_isAmigaCore.store(false);
    g_isN64Core.store(false);
    g_isPs1Core.store(false);
    g_isSwanStationCore.store(false);
    g_port0Device.store(RETRO_DEVICE_JOYPAD);

    if (g_vulkanInitialized) {
        deinitVulkan();
    }

    std::lock_guard<std::mutex> lock(g_stateMutex);
    if (g_stateBuffer) {
        LOGI("UNLOAD: freeing state buffer");
        free(g_stateBuffer);
        g_stateBuffer = nullptr;
        g_stateBufferCapacity = 0;
        g_stateBufferSize = 0;
    }
    LOGI("UNLOAD: complete");
}

void EmuThreadFunc() {
    LOGI("Emulation thread started");
    g_emuThreadId = std::this_thread::get_id();
    setpriority(PRIO_PROCESS, 0, -10);

    double targetFrameMs = 1000.0 / 60.0;
    auto lastFrameTime = std::chrono::steady_clock::now();
    auto lastFpsUpdate = lastFrameTime;
    int frameCount = 0;
    bool loggedFirstRun = false;
    bool dolphinStarted = false;
    bool dolphinControllerConfigured = false;
    bool swanStationControllerConfigured = false;
    bool eglInitialized = false;
    bool gameLoaded = false;
    bool firstRunCompleted = false;
    bool firstVideoCompleted = false;


    while (g_isRunning.load()) {
        g_lastEmuHeartbeatMs.load();

        // 1. ASYNC STATE HANDLING
        if (g_saveStateRequested.load()) {
            bool success = false;
            if (core_serialize && core_serialize_size) {
                std::this_thread::sleep_for(std::chrono::milliseconds(200));

                std::lock_guard<std::recursive_mutex> coreLock(g_emuMutex);
                size_t size = core_serialize_size();
                if (size > 0) {
                    if (size > g_stateBufferCapacity) {
                        ResizeStateBuffer(size + (16 * 1024 * 1024));
                    }

                    std::lock_guard<std::mutex> stateLock(g_stateMutex);
                    if (g_stateBuffer && core_serialize(g_stateBuffer, size)) {
                        FILE *f = fopen(g_stateFilePath.c_str(), "wb");
                        if (f) {
                            size_t written = fwrite(g_stateBuffer, 1, size, f);
                            fclose(f);
                            if (written == size) success = true;
                        }
                    }
                }
            }
            LOGI("STATE: save %s (size=%zu)", success ? "completed" : "failed", g_stateBufferSize);
            g_stateOperationSuccess.store(success);
            g_saveStateRequested.store(false);
        }

        if (g_loadStateRequested.load()) {
            bool success = false;
            if (core_unserialize) {
                std::this_thread::sleep_for(std::chrono::milliseconds(200));

                std::lock_guard<std::recursive_mutex> coreLock(g_emuMutex);

                FILE *f = fopen(g_stateFilePath.c_str(), "rb");
                if (f) {
                    if (core_serialize_size) {
                        size_t expectedSize = core_serialize_size();
                        if (expectedSize > 0) {
                            if (expectedSize > g_stateBufferCapacity) {
                                ResizeStateBuffer(expectedSize);
                            }

                            std::lock_guard<std::mutex> stateLock(g_stateMutex);
                            if (g_stateBuffer) {
                                size_t bytesRead = fread(g_stateBuffer, 1, expectedSize, f);
                                if (bytesRead == expectedSize) {
                                    g_stateBufferSize = bytesRead;
                                    bool restored = core_unserialize(g_stateBuffer, bytesRead);
                                    if (restored) {
                                        success = true;
                                        g_audioReadPos.store(0);
                                        g_audioWritePos.store(0);
                                        g_videoRefreshCount.store(0);
                                        g_forceOneRun.store(true);
                                    }
                                }
                            }
                        }
                    }
                    fclose(f);
                }
            }
            LOGI("STATE: load %s", success ? "completed" : "failed");
            g_stateOperationSuccess.store(success);
            g_loadStateRequested.store(false);
        }

        if (g_resetRequested.exchange(false)) {
            if (core_reset) {
                LOGI("CORE: executing reset on emulation thread");
                std::lock_guard<std::recursive_mutex> lock(g_emuMutex);
                const bool resetOk = InvokeGuardedCoreCall(2, [&]() {
                    core_reset();
                });
                if (!resetOk) {
                    LOGE("COREFAULT: retro_reset() faulted");
                    g_coreWedged.store(true);
                    g_isRunning.store(false);
                    g_loadRequested.store(false);
                    g_saveStateRequested.store(false);
                    g_loadStateRequested.store(false);
                    break;
                }
            }
            g_isPaused.store(false);
            g_forceOneRun.store(true);
        }

        // 2. GAME LOADING
        if (g_loadRequested.load()) {
            ResetDiskControl();
            ArcCheckpoint("core_init_begin");
            if (core_init) { core_init(); g_coreInitialized = true; }
            ArcCheckpoint("core_initialized_ok");
            struct retro_system_info system_info = {};
            if (core_get_system_info) core_get_system_info(&system_info);

            struct retro_game_info game_info = {};
            game_info.path = g_romPath.c_str();

            // Libretro data is valid through retro_load_game; persistent-content overrides are not advertised.
            std::vector<char> romData;
            ArcCheckpoint("game_data_prepare_begin");
            if (!system_info.need_fullpath) {
                std::ifstream file(g_romPath, std::ios::binary | std::ios::ate);
                if (file.is_open()) {
                    std::streamsize size = file.tellg();
                    file.seekg(0, std::ios::beg);
                    if (size > 0) {
                        try { romData.resize(size); } catch (const std::bad_alloc &) {
                            LOGE("ROM memory allocation failed");
                            g_gameLoadComplete.store(true); g_isRunning.store(false); break;
                        }
                        if (!file.read(romData.data(), size)) {
                            LOGE("ROM read failed or truncated");
                            g_gameLoadComplete.store(true); g_isRunning.store(false); break;
                        }
                        game_info.data = (const void *)romData.data();
                        game_info.size = size;
                    }
                }
            }

            if (!system_info.need_fullpath && (!game_info.data || !game_info.size)) {
                LOGE("ROM was empty or inaccessible; refusing retro_load_game");
                g_gameLoadComplete.store(true); g_isRunning.store(false); break;
            }
            LOGI("RENDERER hw=%d vulkan=%d", g_useHwRender ? 1 : 0, g_useVulkan ? 1 : 0);
            ArcCheckpoint("game_data_prepared_ok");

            // Pre-load controller assignment.
            //
            // ONLY SwanStation may be configured here, and that is load-bearing.
            //
            // SwanStation reads the port device during retro_load_game to decide
            // whether to expose DualShock axes, so it has to be set beforehand.
            // SwanStation also advertises DualShock as an ANALOG *subclass* (261)
            // rather than the base RETRO_DEVICE_ANALOG type (5); with the base
            // type it installs no PS1 controller at all and never calls our
            // input-state callback.
            //
            // Every other core must NOT be touched before retro_load_game.
            // Dolphin's retro_set_controller_port_device dereferences the emulated
            // system, which does not exist yet at this point: calling it here
            // crashes GameCube / Wii with SIGSEGV at fault address 0x18. The
            // post-load block further down assigns Dolphin's device after the
            // system exists, exactly as before.
            if (core_set_controller_port_device && g_isSwanStationCore.load()) {
                const unsigned deviceType =
                        RETRO_DEVICE_SUBCLASS(RETRO_DEVICE_ANALOG, 0);
                g_port0Device.store((int)deviceType);
                core_set_controller_port_device(0, deviceType);
                LOGI("INPUT: Set Port 0 to device type %u before retro_load_game "
                     "(swanstation=1)", deviceType);
            }

            ArcCheckpoint("rom_load_begin");
            LOGI("CORE: calling retro_load_game");
            g_coreGameLoaded = false;
            bool loaded = core_load_game && core_load_game(&game_info);
            if (!loaded && g_isPcsx2Core.load() && vulkanRequested()) {
                LOGW("CORE: Vulkan attempt failed; retrying with SW");
                core_deinit();
                if (g_vulkanInitialized)
                    deinitVulkan();
                vulkanSetRequested(false);
                g_useVulkan = false;
                g_vulkanFailed.store(true);
                g_coreVariables["pcsx2_renderer"] = "Software (SW)";
                if (core_init)
                    core_init();
                loaded = core_load_game && core_load_game(&game_info);
            }
            if (loaded) {
                LOGI("RENDERER after_load hw=%d vulkan=%d", g_useHwRender ? 1 : 0, g_useVulkan ? 1 : 0);
                ArcCheckpoint("rom_loaded_ok");
                LOGI("CORE: retro_load_game returned successfully");
                g_coreGameLoaded = true;
                LoadModernSram();
                gameLoaded = true;
                RefreshDiskControlState();

                // Setup EGL & invoke context_reset ONCE right after retro_load_game finishes
                if (g_useHwRender && !g_useVulkan && !eglInitialized) {
                    std::lock_guard<std::recursive_mutex> lock(g_emuMutex);
                    if (setupEGL()) {
                        eglInitialized = true;
                        if (g_hwRender.context_reset) {
                            LOGI("VIDEO: Executing context_reset post retro_load_game");
                            InvokeGuardedCoreCall(5, [&]() {
                                g_hwRender.context_reset();
                            });
                        }
                    }
                }

                if (g_isDolphinCore.load())
                    g_isPaused.store(false);

                // Reassert the selected controller once content has loaded.
                if (core_set_controller_port_device) {
                    unsigned deviceType;
                    if (g_isSwanStationCore.load()) {
                        deviceType = RETRO_DEVICE_SUBCLASS(RETRO_DEVICE_ANALOG, 0);
                    } else {
                        deviceType = (unsigned)g_pendingControllerType.load();
                        if (deviceType == 0) deviceType = RETRO_DEVICE_JOYPAD;
                    }
                    g_port0Device.store((int)deviceType);
                    core_set_controller_port_device(0, deviceType);
                    LOGI("INPUT: Reinforced Port 0 to device type %u post retro_load_game", deviceType);
                }

                if (core_get_system_av_info) {
                    core_get_system_av_info(&g_avInfo);
                    g_reportedSampleRate.store(g_avInfo.timing.sample_rate);
                    g_reportedFrameRate.store(g_avInfo.timing.fps);
                    if (g_avInfo.timing.fps > 0.0)
                        targetFrameMs = 1000.0 / g_avInfo.timing.fps;
                    LOGI("INPUT_DIAG: av_info fps=%.4f sample_rate=%.1f size=%ux%u",
                         g_avInfo.timing.fps, g_avInfo.timing.sample_rate,
                         g_avInfo.geometry.base_width, g_avInfo.geometry.base_height);
                }
            } else {
                LOGE("CORE: retro_load_game failed");
                ArcCheckpoint("rom_load_failed");
                g_isRunning.store(false);
            }
            // DIAG: SwanStation was observed to call retro_input_poll every frame
            // while never calling retro_input_state or video_refresh, which means
            // retro_run is being reached but the emulated system is not actually
            // executing. Report what the core said about the BIOS/system so a
            // silent boot failure is visible.
            if (g_isSwanStationCore.load()) {
                LOGI("INPUT_DIAG: swanstation boot report - systemDir='%s' "
                     "hwRender=%d vulkan=%d avInfoValid=%d",
                     g_systemDir.c_str(), g_useHwRender ? 1 : 0,
                     g_useVulkan ? 1 : 0, g_avInfo.timing.fps > 0.0 ? 1 : 0);
            }
            g_gameLoadResult.store(gameLoaded);
            g_gameLoadComplete.store(true);
            g_loadRequested.store(false);
            continue;
        }

        if (!gameLoaded) {
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
            continue;
        }

        ProcessDiskControlRequest();

        // A surface resize is rebuilt only once the size has stopped changing.
        // Compose reports several intermediate sizes during a rotation; acting on
        // each one tore the GL context down repeatedly and left Dolphin without a
        // usable one. g_surfaceInvalidated (real surface destruction) is still
        // handled immediately, since the window really is gone in that case.
        bool resizeSettled = false;
        if (g_surfaceResizePending.load()) {
            if (ArcNowMs() - g_surfaceResizeAtMs.load() >= g_surfaceResizeSettleMs) {
                g_surfaceResizePending.store(false);
                resizeSettled = true;
            }
        }

        if (g_surfaceInvalidated.exchange(false) || resizeSettled) {
            if (g_useVulkan) {
                LOGI("CORE: surface destroyed - tearing down Vulkan");
                vulkanContextDestroy();
            } else if (eglInitialized && g_useHwRender) {
                LOGI("CORE: retiring EGL window surface after surface change");
                std::lock_guard<std::recursive_mutex> lock(g_emuMutex);
                cleanupSurfaceEGL();
                eglInitialized = false;
            }
        }

        // 3. WINDOW & EGL SETUP FOR LATE-ATTACHED SURFACES
        bool hasWindow;
        { std::lock_guard<std::mutex> windowLock(g_windowMutex); hasWindow = g_nativeWindow != nullptr; }
        if (!hasWindow) {
            // DIAG: the loop spins here forever when no SurfaceView is attached,
            // which means retro_run() is never reached and the core never polls
            // input - the exact "no buttons work" symptom. Log once, loudly.
            static bool warnedNoWindow = false;
            if (!warnedNoWindow) {
                warnedNoWindow = true;
                LOGE("INPUT_DIAG: STALLED - no native window attached; "
                     "retro_run() is never called so the core never polls input "
                     "(isSurfaceActive=%d gameLoaded=%d)",
                     0, gameLoaded ? 1 : 0);
            }
            std::this_thread::sleep_for(std::chrono::milliseconds(16));
            lastFrameTime = std::chrono::steady_clock::now();
            continue;
        }

        if (g_useVulkan) {
            if (!vulkanContextActive() && !vulkanFailed())
                vulkanContextReset();
        } else if (g_useHwRender && !eglInitialized) {
            std::lock_guard<std::recursive_mutex> lock(g_emuMutex);
            if (setupEGL()) {
                eglInitialized = true;
                LOGI("CORE: EGL ready after late surface bind");
                // Only signal context_reset when setupEGL actually created a new
                // GL context. A rotation rebuilds just the window surface on the
                // existing context; signalling a reset there made Dolphin
                // recreate GPU objects that were still live, which is what
                // corrupted 3D rendering after rotating the device.
                if (g_hwRender.context_reset && g_eglContextCreated) {
                    LOGI("VIDEO: Executing context_reset on late EGL setup");
                    InvokeGuardedCoreCall(5, [&]() {
                        g_hwRender.context_reset();
                    });
                } else if (g_hwRender.context_reset) {
                    LOGI("VIDEO: window surface rebuilt on the existing GL context "
                         "- context_reset not signalled");
                }
            } else {
                std::this_thread::sleep_for(std::chrono::milliseconds(100));
                continue;
            }
        }

        // 4. PAUSE HANDLING
        if (g_isPaused.load() && !g_forceOneRun.load() &&
                (!g_isDolphinCore.load() || dolphinStarted)) {
            std::this_thread::sleep_for(std::chrono::milliseconds(16));
            lastFrameTime = std::chrono::steady_clock::now();
            continue;
        }

        // 5. CORE EXECUTION
        if (core_run) {
            if (!loggedFirstRun) {
                ArcCheckpoint("first_retro_run_begin");
                LOGI("CORE: entering first retro_run");
                loggedFirstRun = true;
            }
            std::lock_guard<std::recursive_mutex> lock(g_emuMutex);
            const auto runStarted = std::chrono::steady_clock::now();
            g_lastEmuHeartbeatMs.store(ArcNowMs());
            const bool runOk = InvokeGuardedCoreCall(1, [&]() {
                core_run();
            });
            if (!runOk) {
                LOGE("COREFAULT: retro_run() faulted");
                g_coreWedged.store(true);
                g_isRunning.store(false);
                break;
            }
            if (g_audioMetricsEnabled.load(std::memory_order_relaxed))
                ArcRecordMaximum(g_audioMaxRunUs,
                    std::chrono::duration_cast<std::chrono::microseconds>(
                        std::chrono::steady_clock::now() - runStarted).count());
            if (g_firstAudioPending.exchange(false)) ArcCheckpoint("first_audio_received_ok");
            if (!firstVideoCompleted && g_videoRefreshCount.load() > 0) {
                firstVideoCompleted = true;
                ArcCheckpoint("first_video_callback_completed_ok");
            }
            if (!firstRunCompleted) {
                firstRunCompleted = true;
                ArcCheckpoint("first_retro_run_completed_ok");
            }
            if (!dolphinStarted) {
                dolphinStarted = true;
            }
            if (dolphinStarted && !dolphinControllerConfigured &&
                    g_isDolphinCore.load() && core_set_controller_port_device) {
                unsigned device = (unsigned)g_pendingControllerType.load();
                if (!g_isWiiGame.load() && device >= 513)
                    device = RETRO_DEVICE_JOYPAD;
                if (g_isWiiGame.load() && device < 513)
                    device = 769;
                g_port0Device.store((int)device);
                core_set_controller_port_device(0, device);
                dolphinControllerConfigured = true;
            }
            // Reassert the SwanStation DualShock subclass after the first frame
            // in case the core recreates its controller while loading content.
            if (dolphinStarted && !swanStationControllerConfigured &&
                    g_isSwanStationCore.load() && core_set_controller_port_device) {
                const unsigned deviceType =
                        RETRO_DEVICE_SUBCLASS(RETRO_DEVICE_ANALOG, 0);
                g_port0Device.store(deviceType);
                core_set_controller_port_device(0, deviceType);
                swanStationControllerConfigured = true;
                LOGI("INPUT: re-asserted Port 0 as SwanStation DualShock (%u)",
                     deviceType);
            }
        }
        frameCount++;

        if (g_forceOneRun.load()) {
            g_forceOneRun.store(false);
        }

        // SET_SYSTEM_AV_INFO takes effect for this frame's pacing as soon as
        // the callback returns. Audio retains the accepted, unchanged rate.
        const double reportedFps = g_reportedFrameRate.load();
        if (std::isfinite(reportedFps) && reportedFps >= 1 && reportedFps <= 1000)
            targetFrameMs = 1000.0 / reportedFps;
        // 6. TIMING & FPS
        auto now = std::chrono::steady_clock::now();
        if (!g_fastForward.load()) {
            double elapsed = std::chrono::duration<double, std::milli>(now - lastFrameTime).count();
            double remaining = targetFrameMs - elapsed;
            if (remaining > 1.0)
                std::this_thread::sleep_for(std::chrono::milliseconds((int)(remaining - 1.0)));
            while (std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - lastFrameTime).count() < targetFrameMs) {
                std::this_thread::yield();
            }
        }
        lastFrameTime = std::chrono::steady_clock::now();

        const double fpsWindowSeconds =
                std::chrono::duration<double>(now - lastFpsUpdate).count();
        if (fpsWindowSeconds >= 0.5) {
            g_currentFps.store(static_cast<int>(frameCount / fpsWindowSeconds + 0.5));
            frameCount = 0;
            lastFpsUpdate = now;
        }
    }

    if (g_useHwRender && eglInitialized) deinitEGL();
    ArcCheckpoint("core_teardown_begin");
    UnloadCore();
    ArcCheckpoint("core_teardown_completed_ok");
    LOGI("Emulation thread exiting");
}

void *EmuThreadEntry(void *arg) {
    (void)arg;
    g_emuThreadActive.store(true);
    EmuThreadFunc();
    g_emuThreadActive.store(false);
    return nullptr;
}

bool EmuThreadResponsive() {
    if (!g_emuThreadActive.load())
        return true;
    const int64_t last = g_lastEmuHeartbeatMs.load();
    if (last == 0)
        return true;
    return (ArcNowMs() - last) <= 6000;
}
