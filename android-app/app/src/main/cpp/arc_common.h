#ifndef ARC_COMMON_H
#define ARC_COMMON_H

#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <GLES3/gl3.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <atomic>
#include <chrono>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <dlfcn.h>
#include <jni.h>
#include <mutex>
#include <pthread.h>
#include <string>
#include <sys/resource.h>
#include <thread>
#include <unordered_map>
#include <vector>
#include <vulkan/vulkan.h>
#include "libretro.h"
#include "libretro_vulkan.h"

#ifndef EGL_OPENGL_ES3_BIT
#define EGL_OPENGL_ES3_BIT 0x00000040
#endif

#define TAG "ArcNative"
#include "diagnostics.h"
#define LOGD(...) ArcLog(ANDROID_LOG_DEBUG, __VA_ARGS__)
#define LOGE(...) ArcLog(ANDROID_LOG_ERROR, __VA_ARGS__)
#define LOGI(...) ArcLog(ANDROID_LOG_INFO, __VA_ARGS__)
#define LOGW(...) ArcLog(ANDROID_LOG_WARN, __VA_ARGS__)

// Interleaved stereo samples. This provides over 600 ms at 48 kHz, absorbing
// Android scheduler and surface-transition jitter without dropping samples.
#define AUDIO_BUFFER_SIZE 32768

// Shared Global Variables (extern)
extern int16_t g_audioRingBuffer[AUDIO_BUFFER_SIZE];
extern std::atomic<int> g_audioWritePos;
extern std::atomic<int> g_audioReadPos;
extern std::atomic<int> g_audioOverflows;

extern JavaVM *g_vm;
extern jobject g_activity;
extern void *g_coreHandle;

extern bool g_useHwRender;
extern struct retro_hw_render_callback g_hwRender;
extern EGLDisplay g_eglDisplay;
extern EGLContext g_eglContext;
extern EGLSurface g_eglSurface;
// True when the most recent setupEGL() call created a brand new GL context, as
// opposed to rebuilding only the EGL window surface on an existing one.
// Libretro's context_reset contract only applies in the former case.
extern bool g_eglContextCreated;
extern ANativeWindow *g_nativeWindow;

extern int32_t g_prevWidth;
extern int32_t g_prevHeight;
extern int32_t g_prevFormat;
// Size the current native window was last created/changed with. An EGL window
// surface takes its dimensions at eglCreateWindowSurface time and does not
// follow the window afterwards, so a surface resize (a device rotation, for
// example) has to retire and rebuild that surface or the core's frames are
// stretched into the stale size. Tracked here so nativeOnSurfaceChanged can
// tell a real resize from a redundant callback.
extern int32_t g_surfaceWidth;
extern int32_t g_surfaceHeight;
// True when a resize has been observed but has not yet been acted on. The
// emulation thread only rebuilds the EGL surface once this has stayed set for
// g_surfaceResizeSettleMs, because a rotation makes Compose re-lay-out the
// SurfaceView several times with different intermediate sizes. Rebuilding on
// every one of those tore down the GL context repeatedly and left Dolphin
// without a usable context ("GPU: OGL ERROR: Need OpenGL version 3").
extern std::atomic<bool> g_surfaceResizePending;
// ArcNowMs() of the most recent resize observation.
extern std::atomic<int64_t> g_surfaceResizeAtMs;
// How long the size must stay unchanged before the surface is rebuilt.
// constexpr (not extern) so each translation unit gets its own copy; an extern
// constexpr would emit a duplicate symbol in every object file at link time.
constexpr int64_t g_surfaceResizeSettleMs = 300;

extern std::atomic<bool> g_isRunning;
extern std::atomic<bool> g_isPaused;
extern std::atomic<bool> g_fastForward;
extern std::atomic<uint16_t> g_joypadBits;
extern std::atomic<int16_t> g_analogX;
extern std::atomic<int16_t> g_analogY;
extern std::atomic<int16_t> g_analogRightX;
extern std::atomic<int16_t> g_analogRightY;
extern std::atomic<int16_t> g_touchX;
extern std::atomic<int16_t> g_touchY;
extern std::atomic<bool> g_touchPressed;
extern std::atomic<int> g_touchMouseDeltaX;
extern std::atomic<int> g_touchMouseDeltaY;
extern std::atomic<int> g_pendingControllerType;
extern std::atomic<bool> g_isWiiGame;
extern std::atomic<bool> g_isDolphinCore;
extern std::atomic<bool> g_isPcsx2Core;
extern std::atomic<bool> g_isDsCore;
extern std::atomic<bool> g_isAmigaCore;
extern std::atomic<bool> g_isN64Core;
extern std::atomic<bool> g_isPs1Core;
// True only for the SwanStation core. SwanStation needs a DualShock on port 0,
// so the frontend has to answer analog queries and announce the port device as
// RETRO_DEVICE_ANALOG before retro_load_game runs. Detected separately from
// g_isPs1Core because PCSX ReARMed wants the plain joypad instead.
extern std::atomic<bool> g_isSwanStationCore;
// Device type most recently assigned to port 0 with
// retro_set_controller_port_device. InputStateCallback consults this to tell an
// analog-axis query apart from a digital-button query on the same device id.
extern std::atomic<int> g_port0Device;
extern std::atomic<int> g_pixelFormat;
extern std::string g_dsScreenLayout;
// True when the DS screens should be presented bottom-first ("Bottom/Top").
// The frontend owns this flip in the blit path: melonDS's libretro core only
// reads melonds_screen_layout at boot, so a runtime change is ignored there.
extern std::atomic<bool> g_dsSwapScreens;

// Vulkan Globals
extern struct retro_hw_render_interface_vulkan g_vulkanInterface;
extern bool g_vulkanInitialized;
extern bool g_useVulkan;

// Emulation thread. It is created with a large stack (see nativeLoadGame) and
// is the ONLY thread allowed to call into the core; it unloads the core itself
// before it exits.
extern pthread_t g_emuPthread;
extern std::atomic<bool> g_emuThreadActive;
// Set when the emulation thread will not stop: the core is wedged inside a call
// of its own and must never be called into again in this process.
extern std::atomic<bool> g_coreWedged;
// Steady-clock ms touched by the emulation loop. A stale heartbeat means the
// loop is blocked inside a core call (a hung game), which is the state that
// used to crash the app when the user pressed Reset or Quit.
extern std::atomic<int64_t> g_lastEmuHeartbeatMs;

extern std::mutex g_activityMutex;
extern std::mutex g_windowMutex;
extern std::recursive_mutex g_emuMutex;

// Function pointer types for dynamically loaded core functions
typedef void (*retro_init_t)(void);
typedef bool (*retro_load_game_t)(const struct retro_game_info *game);
typedef void (*retro_run_t)(void);
typedef void (*retro_deinit_t)(void);
typedef void (*retro_unload_game_t)(void);
typedef void (*retro_reset_t)(void);
typedef size_t (*retro_serialize_size_t)(void);
typedef bool (*retro_serialize_t)(void *data, size_t size);
typedef bool (*retro_unserialize_t)(const void *data, size_t size);
typedef void (*retro_set_environment_t)(retro_environment_t cb);
typedef void (*retro_set_video_refresh_t)(retro_video_refresh_t cb);
typedef void (*retro_set_audio_sample_t)(retro_audio_sample_t cb);
typedef void (*retro_set_audio_sample_batch_t)(retro_audio_sample_batch_t cb);
typedef void (*retro_set_input_poll_t)(retro_input_poll_t cb);
typedef void (*retro_set_input_state_t)(retro_input_state_t cb);
typedef void (*retro_get_system_av_info_t)(struct retro_system_av_info *info);
typedef void (*retro_get_system_info_t)(struct retro_system_info *info);
typedef void (*retro_set_controller_port_device_t)(unsigned port, unsigned device);

// Core functions
extern retro_init_t core_init;
extern retro_load_game_t core_load_game;
extern retro_run_t core_run;
extern retro_deinit_t core_deinit;
extern retro_unload_game_t core_unload_game;
extern retro_reset_t core_reset;
extern retro_serialize_size_t core_serialize_size;
extern retro_serialize_t core_serialize;
extern retro_unserialize_t core_unserialize;

extern retro_set_environment_t core_set_environment;
extern retro_set_video_refresh_t core_set_video_refresh;
extern retro_set_audio_sample_t core_set_audio_sample;
extern retro_set_audio_sample_batch_t core_set_audio_sample_batch;
extern retro_set_input_poll_t core_set_input_poll;
extern retro_set_input_state_t core_set_input_state;
extern retro_get_system_av_info_t core_get_system_av_info;
extern retro_get_system_info_t core_get_system_info;
extern retro_set_controller_port_device_t core_set_controller_port_device;

extern struct retro_system_av_info g_avInfo; // emulation-thread-owned
extern std::atomic<double> g_reportedSampleRate;
extern std::atomic<double> g_reportedFrameRate;
extern std::string g_systemDir;
extern std::string g_saveDir;

extern std::atomic<int> g_currentFps;
extern std::atomic<int64_t> g_audioSamplesTotal;
extern std::atomic<int64_t> g_audioStartTime;
extern std::atomic<bool> g_resetDebugCounters;
extern std::atomic<int> g_videoRefreshCount;

extern std::string g_romPath;
extern std::atomic<bool> g_loadRequested;
extern std::atomic<bool> g_gameLoadComplete;
extern std::atomic<bool> g_gameLoadResult;
extern std::atomic<bool> g_forceOneRun;
extern std::atomic<bool> g_resetRequested;
extern std::atomic<bool> g_surfaceInvalidated;
extern std::atomic<bool> g_saveStateRequested;
extern std::atomic<bool> g_loadStateRequested;
extern std::atomic<bool> g_stateOperationSuccess;
extern std::string g_stateFilePath; // New: Path to read/write from emu thread
bool QueueDiskChange(int direction);
void ResetDiskControl();
void RefreshDiskControlState();
void ProcessDiskControlRequest();

extern uint8_t* g_stateBuffer;
extern size_t g_stateBufferCapacity;
extern size_t g_stateBufferSize;
extern std::mutex g_stateMutex;

extern std::thread::id g_emuThreadId;
extern std::atomic<bool> g_variablesUpdated;
extern std::unordered_map<std::string, std::string> g_coreVariables;
// Steady-clock timestamps for the current core call. runStartedUs is stamped
// immediately BEFORE retro_run()/retro_reset() and cleared right after it
// returns; a stale (non-zero, old) value is unambiguous proof the thread is
// *blocked inside that core call* - unlike the loop heartbeat, this cannot be
// faked by a stale write from before the call. checked by resetGame/quit.
extern std::atomic<int64_t> g_coreCallStartUs;
extern std::atomic<int> g_coreCallKind; // 0 = none, 1 = run, 2 = reset

// Shared Utility Functions
void LogCallback(enum retro_log_level level, const char *fmt, ...);
JNIEnv *GetJNIEnv();
void ResizeStateBuffer(size_t newCapacity);
int64_t ArcNowMs();

// Shared Forward Declarations (Implemented in specific modules)
bool setupEGL();
bool set_rumble_state(unsigned port, enum retro_rumble_effect effect,
                      uint16_t strength);

#endif

extern std::atomic<bool> g_isModernDsCore;
