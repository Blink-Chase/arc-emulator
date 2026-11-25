#include "environment.h"
#include "ds_options.h"
#include "av_policy.h"
#include "vulkan_bridge.h"
#include <cctype>
#include <cstring>
#include <string>
#include <sys/stat.h>

uintptr_t GetCurrentFramebuffer() {
  return 0; // Default window framebuffer
}

retro_proc_address_t GetProcAddress(const char *sym) {
  return (retro_proc_address_t)eglGetProcAddress(sym);
}

namespace {

// True if a value string is a boolean-style "off" spelling. Used to pick the
// correct off value from the core's own option list rather than guessing.
    bool IsOffValue(const char *v) {
      if (!v)
        return false;
      std::string s(v);
      for (char &c : s)
        c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
      return s == "disabled" || s == "off" || s == "false" || s == "no" ||
              s == "0";
    }

// Resolved "off" value for pcsx2_fastmem, discovered from the core's own
// option value list so we never force a string the core does not recognise.
    std::string g_pcsx2FastmemValue;
// The exact Vulkan value string advertised by the core's renderer option,
// discovered at option-registration time (it only exists with ENABLE_VULKAN).
    std::string g_pcsx2VulkanValue;
    retro_disk_control_ext_callback g_diskControlCallbacks = {};
    std::atomic<int> g_diskChangeRequest{0};
    std::atomic<unsigned> g_diskCount{0};
    std::atomic<bool> g_diskControlAvailable{false};

// Scan a retro_core_option_value[] for the Vulkan renderer value. Doubles as
// the ENABLE_VULKAN capability probe: no value => no Vulkan in this build.
    void ResolveDsTouch(const retro_core_option_value *values, const char *key) {
      if (g_isModernDsCore.load()) {
        if (const char *value = ArcModernDsValue(key, values)) g_coreVariables[key] = value;
        return;
      }
      if (!g_isDsCore.load() || !key || std::strcmp(key, "melonds_touch_mode") != 0) return;
      if (const char *touch = ArcDsTouchValue(values)) g_coreVariables[key] = touch;
    }

    void ResolveRendererFromValues(const struct retro_core_option_value *values,
            const char *key) {
      if (!key || !values || std::string(key) != "pcsx2_renderer")
        return;
      for (unsigned i = 0; i < RETRO_NUM_CORE_OPTION_VALUES_MAX; ++i) {
        if (!values[i].value)
          break;
        std::string v(values[i].value);
        if (v.find("Vulkan") != std::string::npos &&
                v.find("paraLLEl") == std::string::npos) {
          g_pcsx2VulkanValue = v;
          vulkanSetCoreSupported(true);
          LOGI("PCSX2 renderer option advertises '%s'", v.c_str());
          return;
        }
      }
    }

// Applies the renderer preference at option-registration time: Vulkan when
// requested AND advertised, otherwise the safe software framebuffer path.
    void ApplyPcsx2Renderer() {
      auto it = g_coreVariables.find("pcsx2_renderer");
      if (it == g_coreVariables.end())
        return;
      if (vulkanRequested() && vulkanCoreSupportsVulkan() &&
              !g_pcsx2VulkanValue.empty()) {
        it->second = g_pcsx2VulkanValue;
        LOGI("PCSX2 renderer -> '%s' (user preference)", it->second.c_str());
      } else {
        it->second = "Software (SW)";
        LOGI("PCSX2 renderer forced to software framebuffer path");
      }
    }

// Scan a NULL-terminated retro_core_option_value[] for an "off" spelling.
    void ResolveFastmemFromValues(const struct retro_core_option_value *values,
            const char *key) {
      if (!key || !values || std::string(key) != "pcsx2_fastmem")
        return;
      for (unsigned i = 0; i < RETRO_NUM_CORE_OPTION_VALUES_MAX; ++i) {
        if (!values[i].value)
          break;
        if (IsOffValue(values[i].value)) {
          g_pcsx2FastmemValue = values[i].value;
          LOGI("PCSX2 fastmem: core offers off value '%s'", values[i].value);
          return;
        }
      }
    }

// Parse a legacy "Description; a|b|c" value string and find an off spelling.
    void ResolveFastmemFromLegacy(const char *rawValue) {
      if (!rawValue)
        return;
      std::string v(rawValue);
      auto semi = v.find(';');
      std::string list = (semi == std::string::npos) ? std::string() : v.substr(semi + 1);
      size_t start = 0;
      while (!list.empty() && start <= list.size()) {
        auto bar = list.find('|', start);
        std::string token =
                list.substr(start, bar == std::string::npos ? std::string::npos
                        : bar - start);
        while (!token.empty() && (token.front() == ' ' || token.front() == '\t'))
          token.erase(token.begin());
        while (!token.empty() && (token.back() == ' ' || token.back() == '\t' ||
                token.back() == '\r' || token.back() == '\n'))
          token.pop_back();
        if (IsOffValue(token.c_str())) {
          g_pcsx2FastmemValue = token;
          LOGI("PCSX2 fastmem: core offers off value '%s'", token.c_str());
          return;
        }
        if (bar == std::string::npos)
          break;
        start = bar + 1;
      }
    }

    void ApplyAmigaCompatibilityProfile() {
      if (!g_isAmigaCore.load())
        return;
      g_coreVariables["puae_model"] = "A1200";
      g_coreVariables["puae_cpu_model"] = "68020";
      g_coreVariables["puae_cpu_compatibility"] = "compatible";
      g_coreVariables["puae_use_whdload"] = "files";

      static const char *a1200Kickstarts[] = {
              "kick40068.A1200",
              "kick39106.A1200",
      };
      bool kickstartSelected = false;
      for (const char *filename : a1200Kickstarts) {
        const std::string path = g_systemDir + "/" + filename;
        struct stat fileInfo;
        if (stat(path.c_str(), &fileInfo) == 0 && S_ISREG(fileInfo.st_mode) &&
                fileInfo.st_size > 0) {
          g_coreVariables["puae_kickstart"] = filename;
          LOGI("PUAE: selecting A1200 Kickstart '%s' from system directory",
                  filename);
          kickstartSelected = true;
          break;
        }
      }
      if (!kickstartSelected) {
        LOGW("PUAE: no supported A1200 Kickstart found at '%s' (tried "
                "kick40068.A1200 and kick39106.A1200)",
                g_systemDir.c_str());
      }

      LOGI("PUAE: using A1200/68020 compatible profile and WHDLoad Files mode");
    }

} // namespace

void ResetDiskControl() {
  g_diskControlCallbacks = {};
  g_diskChangeRequest.store(0);
  g_diskCount.store(0);
  g_diskControlAvailable.store(false);
}

void RefreshDiskControlState() {
  if (!g_diskControlAvailable.load() || !g_diskControlCallbacks.get_num_images ||
          !g_diskControlCallbacks.get_image_index) {
    g_diskCount.store(0);
    return;
  }
  const unsigned count = g_diskControlCallbacks.get_num_images();
  g_diskCount.store(count);
  if (count > 0) {
    LOGI("DISK: core exposes %u images; current image is %u", count,
         g_diskControlCallbacks.get_image_index());
  }
}

bool QueueDiskChange(int direction) {
  if (!g_diskControlAvailable.load() || g_diskCount.load() < 2 || direction == 0)
    return false;
  g_diskChangeRequest.fetch_add(direction > 0 ? 1 : -1);
  return true;
}

void ProcessDiskControlRequest() {
  int request = g_diskChangeRequest.exchange(0);
  if (request == 0 || !g_diskControlAvailable.load() ||
          !g_diskControlCallbacks.get_num_images ||
          !g_diskControlCallbacks.get_image_index ||
          !g_diskControlCallbacks.set_image_index ||
          !g_diskControlCallbacks.set_eject_state) {
    return;
  }

  const unsigned count = g_diskControlCallbacks.get_num_images();
  if (count < 2) {
    g_diskCount.store(count);
    LOGW("DISK: ignoring disk change because the core exposes fewer than two images");
    return;
  }
  g_diskCount.store(count);

  const bool wasEjected = g_diskControlCallbacks.get_eject_state &&
          g_diskControlCallbacks.get_eject_state();
  if (!wasEjected && !g_diskControlCallbacks.set_eject_state(true)) {
    LOGE("DISK: core refused to eject the current image");
    return;
  }

  const int direction = request > 0 ? 1 : -1;
  unsigned index = g_diskControlCallbacks.get_image_index();
  int remaining = request > 0 ? request : -request;
  while (remaining-- > 0) {
    index = direction > 0 ? (index + 1) % count : (index + count - 1) % count;
  }

  const bool changed = g_diskControlCallbacks.set_image_index(index);
  const bool reinserted = wasEjected || g_diskControlCallbacks.set_eject_state(false);
  if (!changed || !reinserted) {
    LOGE("DISK: failed to change image to %u (changed=%d reinserted=%d)",
         index, changed ? 1 : 0, reinserted ? 1 : 0);
    return;
  }
  LOGI("DISK: switched to image %u of %u", index + 1, count);
}

bool EnvironmentCallback(unsigned cmd, void *data) {
  switch (cmd) {
    case RETRO_ENVIRONMENT_GET_DISK_CONTROL_INTERFACE_VERSION:
      if (!data)
        return false;
      *static_cast<unsigned *>(data) = 1;
      return true;
    case RETRO_ENVIRONMENT_SET_DISK_CONTROL_INTERFACE:
      g_diskControlCallbacks = {};
      if (data) {
        const auto *legacy =
                static_cast<retro_disk_control_callback *>(data);
        g_diskControlCallbacks.set_eject_state = legacy->set_eject_state;
        g_diskControlCallbacks.get_eject_state = legacy->get_eject_state;
        g_diskControlCallbacks.get_image_index = legacy->get_image_index;
        g_diskControlCallbacks.set_image_index = legacy->set_image_index;
        g_diskControlCallbacks.get_num_images = legacy->get_num_images;
      }
      g_diskControlAvailable.store(
              g_diskControlCallbacks.get_num_images &&
              g_diskControlCallbacks.get_image_index &&
              g_diskControlCallbacks.set_image_index &&
              g_diskControlCallbacks.set_eject_state);
      LOGI("DISK: legacy disk control interface %s",
           g_diskControlAvailable.load() ? "registered" : "incomplete");
      return true;
    case RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE:
      g_diskControlCallbacks = data
              ? *static_cast<retro_disk_control_ext_callback *>(data)
              : retro_disk_control_ext_callback{};
      g_diskControlAvailable.store(
              g_diskControlCallbacks.get_num_images &&
              g_diskControlCallbacks.get_image_index &&
              g_diskControlCallbacks.set_image_index &&
              g_diskControlCallbacks.set_eject_state);
      LOGI("DISK: extended disk control interface %s",
           g_diskControlAvailable.load() ? "registered" : "incomplete");
      return true;
    case 69:
    case 8388611:
    case (4 | RETRO_ENVIRONMENT_EXPERIMENTAL):
      return true;
    case RETRO_ENVIRONMENT_SHUTDOWN:
      LOGI("Core requested orderly shutdown");
      g_isRunning.store(false);
          return true;
    case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO: {
      // The contract requires synchronous adoption before subsequent callbacks
      // in this same retro_run; never queue reconfiguration and return true.
      const auto *requested = static_cast<const retro_system_av_info *>(data);
      const bool inRun = g_coreCallKind.load() == 1 &&
          std::this_thread::get_id() == g_emuThreadId;
      if (requested) {
        char value[256];
        snprintf(value, sizeof(value), "base=%ux%u max=%ux%u aspect=%.9g fps=%.12g sample=%.12g",
            requested->geometry.base_width, requested->geometry.base_height,
            requested->geometry.max_width, requested->geometry.max_height,
            requested->geometry.aspect_ratio, requested->timing.fps, requested->timing.sample_rate);
        ArcOption("frontend_av_request", value); // deduplicated bounded snapshot
      }
      const char *reason = ArcApplySystemAvInfo(g_avInfo, requested,
          !g_useHwRender && !g_useVulkan, inRun);
      ArcOption("frontend_av_result", reason ? reason : "accepted synchronously");
      if (reason) return false;
      g_reportedSampleRate.store(g_avInfo.timing.sample_rate);
      g_reportedFrameRate.store(g_avInfo.timing.fps);
      return true;
    }
    case RETRO_ENVIRONMENT_SET_ROTATION:
      return data && *static_cast<unsigned *>(data) == 0;
    case RETRO_ENVIRONMENT_GET_MESSAGE_INTERFACE_VERSION:
      if (!data) return false;
      *static_cast<unsigned *>(data) = 0; // SET_MESSAGE only; no extended message promises.
      return true;
    case RETRO_ENVIRONMENT_SET_GEOMETRY: {
      if (!data)
        return false;
      if (std::this_thread::get_id() != g_emuThreadId || g_useHwRender || g_useVulkan) return false;
      const auto *geometry = static_cast<const retro_game_geometry *>(data);
      auto requested = g_avInfo;
      // SET_GEOMETRY ignores max dimensions by contract.
      requested.geometry.base_width = geometry->base_width;
      requested.geometry.base_height = geometry->base_height;
      requested.geometry.aspect_ratio = geometry->aspect_ratio;
      const char *reason = ArcApplySystemAvInfo(g_avInfo, &requested, true, true);
      return reason == nullptr;
    }
    case RETRO_ENVIRONMENT_GET_OVERSCAN:
      if (data) {
        LOGD("GET_OVERSCAN");
        *(bool *)data = false;
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_GET_CAN_DUPE:
      if (data) {
        *(bool *)data = false; // Disable frame dupe for now to force rendering
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
      if (data) {
        LOGD("SET_PIXEL_FORMAT: %d", *(int *)data);
        if (*(int *)data < RETRO_PIXEL_FORMAT_0RGB1555 || *(int *)data > RETRO_PIXEL_FORMAT_RGB565) return false;
        g_pixelFormat.store(*(int *)data);
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
      if (data && !g_systemDir.empty()) {
        *(const char **)data = g_systemDir.c_str();
        ArcOption("frontend_system_directory", g_systemDir.c_str());
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
      if (data && !g_saveDir.empty()) {
        *(const char **)data = g_saveDir.c_str();
        LOGD("GET_SAVE_DIRECTORY: %s", g_saveDir.c_str());
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_GET_CORE_ASSETS_DIRECTORY:
      if (data && !g_systemDir.empty()) {
        *(const char **)data = g_systemDir.c_str();
        LOGD("GET_CORE_ASSETS_DIRECTORY: %s", g_systemDir.c_str());
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_GET_USERNAME:
      if (data) {
        LOGD("GET_USERNAME");
        *(const char **)data = "ArcUser";
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_GET_LANGUAGE:
      if (data) {
        LOGD("GET_LANGUAGE");
        *(unsigned *)data = 0; // RETRO_LANGUAGE_ENGLISH
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
      LOGD("GET_LOG_INTERFACE");
          if (data) {
            struct retro_log_callback *log_cb = (struct retro_log_callback *)data;
            log_cb->log = LogCallback;
            return true;
          }
          return false;
    case RETRO_ENVIRONMENT_SET_FRAME_TIME_CALLBACK:
    case RETRO_ENVIRONMENT_SET_AUDIO_CALLBACK:
      return g_isModernDsCore.load() ? false : data != nullptr;
    case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:
      if (data) {
        LOGD("GET_CORE_OPTIONS_VERSION");
        *(unsigned *)data = 1;
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_SET_HW_RENDER: {
      if (!data)
        return false;

      // Reject HW render ONLY for software-only DS cores
      if (g_isDsCore.load()) {
        LOGW("SET_HW_RENDER rejected: DS hardware context type=%u unsupported by frontend; core must use software",
             static_cast<retro_hw_render_callback *>(data)->context_type);
        return false;
      }

      struct retro_hw_render_callback *hw =
              (struct retro_hw_render_callback *)data;
      LOGI("SET_HW_RENDER called by core (cmd 14), type: %u", hw->context_type);

      if (hw->context_type == RETRO_HW_CONTEXT_VULKAN &&
              !vulkanAcceptHwRenderRequest()) {
        LOGW("SET_HW_RENDER: Vulkan unavailable; core must fall back");
        return false;
      }

      if (hw->context_type != RETRO_HW_CONTEXT_VULKAN &&
          hw->context_type != RETRO_HW_CONTEXT_OPENGLES2 &&
          hw->context_type != RETRO_HW_CONTEXT_OPENGLES3 &&
          hw->context_type != RETRO_HW_CONTEXT_OPENGLES_VERSION) {
        LOGW("Unsupported hardware context type %u", hw->context_type);
        return false;
      }

      // Explicitly copy fields
      g_hwRender = *hw;
      g_useHwRender = true;

      if (hw->context_type == RETRO_HW_CONTEXT_VULKAN) {
        g_useVulkan = true;
      }

      // Provide frontend function pointers to core
      hw->get_proc_address = GetProcAddress;
      hw->get_current_framebuffer = GetCurrentFramebuffer;
      g_hwRender.get_proc_address = GetProcAddress;
      g_hwRender.get_current_framebuffer = GetCurrentFramebuffer;

      // GLES version handshake.
      //
      // This must stay byte-identical to the last known-good build for every
      // core EXCEPT PS1. Previously this block forced GLES 3.2 on *all* GLES
      // cores unconditionally, and Dolphin (GameCube / Wii) depends on that -
      // Dolphin dies with SIGSEGV inside retro_init if it is handed anything
      // lower. Scoping the force to PS1 only left Dolphin with whatever version
      // it asked for, which is the regression that broke GameCube / Wii.
      //
      // So: PS1 cores get pinned down to 3.0 for Adreno compatibility, and
      // every other GLES core keeps the 3.2 the working build always gave it.
      if (hw->context_type == RETRO_HW_CONTEXT_OPENGLES2 ||
              hw->context_type == RETRO_HW_CONTEXT_OPENGLES3 ||
              hw->context_type == RETRO_HW_CONTEXT_OPENGLES_VERSION) {
        const unsigned minor = g_isPs1Core.load() ? 0u : 2u;
        hw->version_major = 3;
        hw->version_minor = minor;
        g_hwRender.version_major = 3;
        g_hwRender.version_minor = minor;
        LOGI("SET_HW_RENDER: GLES 3.%u (ps1=%d)", minor,
             g_isPs1Core.load() ? 1 : 0);
      }

      return true;
    }
    case RETRO_ENVIRONMENT_SET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE: {
      if (!data)
        return false;
      const auto *interfaceInfo =
              static_cast<const retro_hw_render_context_negotiation_interface *>(data);
      LOGI("SET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE: type=%d version=%u",
              static_cast<int>(interfaceInfo->interface_type),
              interfaceInfo->interface_version);
      if (g_useVulkan && interfaceInfo->interface_type ==
              RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN) {
        return vulkanBeginNegotiation(
                reinterpret_cast<const retro_hw_render_context_negotiation_interface_vulkan *>(
                        interfaceInfo));
      }
      return true;
    }
    case RETRO_ENVIRONMENT_SET_HW_SHARED_CONTEXT:
      LOGI("SET_HW_SHARED_CONTEXT: unavailable");
          return false;
    case RETRO_ENVIRONMENT_GET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_SUPPORT: {
      if (!data)
        return false;
      auto *interfaceInfo =
              static_cast<retro_hw_render_context_negotiation_interface *>(data);
      interfaceInfo->interface_version = 0;
      return true;
    }
    case RETRO_ENVIRONMENT_SET_SUBSYSTEM_INFO:
    case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO:
    case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
    case RETRO_ENVIRONMENT_SET_MEMORY_MAPS:
      // Deliberately a plain acknowledgement. An earlier revision returned false
      // for a NULL payload here, which changed the contract for cores (Dolphin
      // calls SET_CONTROLLER_INFO during init) with no benefit, so this is back
      // to always returning true.
      return true;
      return true;
    case RETRO_ENVIRONMENT_GET_PERF_INTERFACE:
    case RETRO_ENVIRONMENT_GET_SENSOR_INTERFACE:
    case RETRO_ENVIRONMENT_GET_CAMERA_INTERFACE:
      return false;
    case RETRO_ENVIRONMENT_SET_SERIALIZATION_QUIRKS:
      if (data) {
        *(uint64_t *)data = 0;
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS:
      if (!data)
        return false;
          for (const auto *option =
                  static_cast<const retro_core_option_definition *>(data);
               option->key != nullptr; ++option) {
            if (g_coreVariables.find(option->key) == g_coreVariables.end() &&
                    option->default_value != nullptr) {
              g_coreVariables.emplace(option->key, option->default_value);
            }
            ResolveFastmemFromValues(option->values, option->key);
            ResolveRendererFromValues(option->values, option->key);
            ResolveDsTouch(option->values, option->key);
          }
          ApplyAmigaCompatibilityProfile();
          if (g_isDolphinCore.load()) {
            g_coreVariables["dolphin_shader_compilation_mode"] = "aot";
            g_coreVariables["dolphin_wait_for_shaders"] = "false";
            g_coreVariables["dolphin_main_cpu_thread"] = "False";
            g_coreVariables["dolphin_fastmem"] = "Enabled";
            g_coreVariables["dolphin_cpu_core"] = "JIT ARM64";
          }
          ApplyPcsx2Renderer();
          if (g_coreVariables.find("pcsx2_fastmem") != g_coreVariables.end()) {
            if (!g_pcsx2FastmemValue.empty()) {
              g_coreVariables["pcsx2_fastmem"] = g_pcsx2FastmemValue;
            } else {
              g_coreVariables["pcsx2_fastmem"] = "disabled";
            }
          }
          return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2: {
      if (!data)
        return false;
      const auto *options =
              static_cast<const retro_core_options_v2 *>(data);
      if (options->definitions) {
        for (const auto *option = options->definitions; option->key != nullptr;
             ++option) {
          if (g_coreVariables.find(option->key) == g_coreVariables.end() &&
                  option->default_value != nullptr) {
            g_coreVariables.emplace(option->key, option->default_value);
          }
          ResolveFastmemFromValues(option->values, option->key);
          ResolveRendererFromValues(option->values, option->key);
            ResolveDsTouch(option->values, option->key);
        }
      }
      ApplyAmigaCompatibilityProfile();
      if (g_isDolphinCore.load()) {
        g_coreVariables["dolphin_shader_compilation_mode"] = "aot";
        g_coreVariables["dolphin_wait_for_shaders"] = "false";
        g_coreVariables["dolphin_main_cpu_thread"] = "False";
        g_coreVariables["dolphin_fastmem"] = "Enabled";
        g_coreVariables["dolphin_cpu_core"] = "JIT ARM64";
      }
      ApplyPcsx2Renderer();
      if (g_coreVariables.find("pcsx2_fastmem") != g_coreVariables.end()) {
        if (!g_pcsx2FastmemValue.empty()) {
          g_coreVariables["pcsx2_fastmem"] = g_pcsx2FastmemValue;
        } else {
          g_coreVariables["pcsx2_fastmem"] = "disabled";
        }
      }
      return true;
    }
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_INTL: {
      if (!data)
        return false;
      const auto *options =
              static_cast<const retro_core_options_intl *>(data);
      const auto *definitions = options->us ? options->us : options->local;
      if (definitions) {
        for (const auto *option = definitions; option->key != nullptr; ++option) {
          if (g_coreVariables.find(option->key) == g_coreVariables.end() &&
                  option->default_value != nullptr) {
            g_coreVariables.emplace(option->key, option->default_value);
          }
          ResolveDsTouch(option->values, option->key);
        }
      }
      ApplyAmigaCompatibilityProfile();
      return true;
    }
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_DISPLAY:
      return data != nullptr;
    case RETRO_ENVIRONMENT_SET_VARIABLES: {
      if (!data)
        return false;
      const struct retro_variable *received = (const struct retro_variable *)data;
      unsigned count = 0;
      while (received[count].key != nullptr) {
        std::string key(received[count].key);
        std::string value(received[count].value ? received[count].value : "");
        if (key == "pcsx2_renderer" && value.find("Vulkan") != std::string::npos) {
          vulkanSetCoreSupported(true);
          if (g_pcsx2VulkanValue.empty())
            g_pcsx2VulkanValue = "Vulkan";
        }

        auto firstValueStart = value.find(';');
        if (firstValueStart != std::string::npos) {
          firstValueStart += 2;
          auto firstValueEnd = value.find('|', firstValueStart);
          if (firstValueEnd == std::string::npos)
            firstValueEnd = value.length();
          value = value.substr(firstValueStart, firstValueEnd - firstValueStart);
        }

        if (g_coreVariables.find(key) == g_coreVariables.end()) {
          g_coreVariables[key] = value;
        }
        if (key == "pcsx2_fastmem") {
          ResolveFastmemFromLegacy(received[count].value);
        }
        if (g_isDsCore.load() && key == "melonds_touch_mode") {
          auto touch = ArcDsLegacyTouchValue(received[count].value);
          if (!touch.empty()) g_coreVariables[key] = touch;
        }

        count++;
      }

      ApplyAmigaCompatibilityProfile();

      // Parallel N64 Overrides
      g_coreVariables["parallel-n64-gfxplugin"] = "gliden64";
      g_coreVariables["parallel-n64-rspplugin"] = "hle";
      g_coreVariables["parallel-n64-cpucore"] = "cached_interpreter";
      g_coreVariables["parallel-n64-ExpansionPak"] = "enabled";
      g_coreVariables["parallel-n64-parallel-rdp-synchronous"] = "false";
      g_coreVariables["parallel-n64-screensize"] = "640x480";
      g_coreVariables["parallel-n64-frameduping"] = "True";
      g_coreVariables["parallel-n64-CountPerOp"] = "1";
      g_coreVariables["parallel-n64-virefresh"] = "1500";
      g_coreVariables["parallel-n64-native-texture-lod"] = "True";
      g_coreVariables["parallel-n64-native-tex-rect"] = "True";
      g_coreVariables["parallel-n64-EnableFBEmulation"] = "True";
      g_coreVariables["parallel-n64-ThreadedVideo"] = "True";

      // Mupen64Plus-Next Overrides (Android ARM64 Optimized)
      g_coreVariables["mupen64plus-cpucore"] = "dynamic_recompiler";
      g_coreVariables["mupen64plus-rsp-hle"] = "hle";
      g_coreVariables["mupen64plus-ExpansionPak"] = "enabled";
      g_coreVariables["mupen64plus-CountPerOp"] = "0";
      g_coreVariables["mupen64plus-EnableFBEmulation"] = "True";

      // SwanStation Overrides
      g_coreVariables["swanstation_controller_1_type"] = "analog";
      g_coreVariables["swanstation_controller_1_analog_toggle"] = "enabled";
      g_coreVariables["swanstation_Pad1_Type"] = "Analog Controller";
      g_coreVariables["swanstation_Pad1Type"] = "Analog Controller";
      g_coreVariables["swanstation_Controller1_Type"] = "Analog Controller";
      g_coreVariables["swanstation_ControllerPorts_Pad1Type"] = "Analog Controller";
      g_coreVariables["swanstation_Controller_AnalogCombo"] = "Disabled";
      g_coreVariables["swanstation_Controller_EnableRumble"] = "Enabled";
      g_coreVariables["swanstation_ControllerPorts_MultitapMode"] = "Disabled";

      if (g_isDolphinCore.load()) {
        g_coreVariables["dolphin_shader_compilation_mode"] = "aot";
        g_coreVariables["dolphin_wait_for_shaders"] = "false";
        g_coreVariables["dolphin_main_cpu_thread"] = "False";
        g_coreVariables["dolphin_fastmem"] = "Enabled";
        g_coreVariables["dolphin_cpu_core"] = "JIT ARM64";
      }
      ApplyPcsx2Renderer();
      if (g_coreVariables.find("pcsx2_fastmem") != g_coreVariables.end()) {
        if (!g_pcsx2FastmemValue.empty()) {
          g_coreVariables["pcsx2_fastmem"] = g_pcsx2FastmemValue;
        } else {
          g_coreVariables["pcsx2_fastmem"] = "disabled";
        }
      }
      return true;
    }
    case RETRO_ENVIRONMENT_GET_VARIABLE: {
      if (!data) return false;
      struct retro_variable *var = (struct retro_variable *)data;
      var->value = nullptr;
      struct EffectiveOptionLog {
        retro_variable *variable;
        ~EffectiveOptionLog() { ArcOption(variable->key, variable->value); }
      } effectiveLog{var};
      if (var->key) {
        std::string key(var->key);

        // SwanStation Intelligent Fallback for any swanstation_ key
        if (key.rfind("swanstation_", 0) == 0) {
          if (g_coreVariables.find(key) != g_coreVariables.end()) {
            var->value = g_coreVariables[key].c_str();
          } else {
            if (key.find("Type") != std::string::npos || key.find("type") != std::string::npos) {
              static const char *defaultType = "Analog Controller";
              var->value = defaultType;
            } else if (key.find("Enable") != std::string::npos || key.find("Mode") != std::string::npos) {
              static const char *defaultEnabled = "Enabled";
              var->value = defaultEnabled;
            } else {
              static const char *defaultVal = "Disabled";
              var->value = defaultVal;
            }
            LOGI("GET_VARIABLE swanstation dynamic fallback: %s -> %s", key.c_str(), var->value);
          }
          return true;
        }

        // SwanStation Rendering Intercepts (Fixes Adreno Shader Error)
        if (key == "swanstation_gpu_renderer") {
          static const char *swanRenderer = "OpenGL";
          var->value = swanRenderer;
          return true;
        }
        if (key == "swanstation_gpu_backend") {
          static const char *swanBackend = "OpenGLES";
          var->value = swanBackend;
          return true;
        }
        if (key != "pcsx2_renderer" && key != "pcsx2_fastmem" &&
                key != "melonds_screen_layout" && key != "desmume_screens_layout" &&
                key != "desmume_pointer_type" &&
                key != "desmume_pointer_mouse") {
          if (g_coreVariables.find(key) != g_coreVariables.end()) {
            var->value = g_coreVariables[key].c_str();
            return true;
          }
        }
        if (std::string(var->key) == "pcsx2_renderer") {
          static std::string chosen;
          if (vulkanRequested() && vulkanCoreSupportsVulkan() &&
                  !g_pcsx2VulkanValue.empty()) {
            chosen = g_pcsx2VulkanValue;
          } else {
            chosen = "Software (SW)";
          }
          var->value = chosen.c_str();
          return true;
        }
        if (std::string(var->key) == "pcsx2_fastmem") {
          static const std::string fallback = "disabled";
          const std::string &off =
                  g_pcsx2FastmemValue.empty() ? fallback : g_pcsx2FastmemValue;
          var->value = off.c_str();
          return true;
        }
        if (std::string(var->key) == "melonds_screen_layout") {
          static const char *dsCoreLayout = "Top/Bottom";
          var->value = dsCoreLayout;
          return true;
        }
        if (std::string(var->key) == "desmume_screens_layout") {
          static const char *dsCoreLayout = "top/bottom";
          var->value = dsCoreLayout;
          return true;
        }
        if (std::string(var->key) == "melonds_boot_directly") {
          static const char *dsBootDirect = "enabled";
          var->value = dsBootDirect;
          return true;
        }
        if (std::string(var->key) == "melonds_username") {
          static const char *dsUsername = "Player";
          var->value = dsUsername;
          return true;
        }
        if (std::string(var->key) == "desmume_pointer_type") {
          static const char *dsPointerType = "touch";
          var->value = dsPointerType;
          return true;
        }
        if (std::string(var->key) == "desmume_pointer_mouse") {
          static const char *dsPointerMouse = "enabled";
          var->value = dsPointerMouse;
          return true;
        }
        auto found = g_coreVariables.find(std::string(var->key));
        if (found != g_coreVariables.end()) {
          var->value = found->second.c_str();
          return true;
        }
        if (std::string(var->key) == "pcsx2_bios") {
          static const char *pcsx2BiosAuto = "Auto";
          var->value = pcsx2BiosAuto;
          return true;
        }
      }
      var->value = nullptr;
      return false;
    }
    case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:
      if (data) {
        *(bool *)data = g_variablesUpdated.load();
        if (*(bool *)data)
          g_variablesUpdated.store(false);
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_GET_RUMBLE_INTERFACE:
      if (data) {
        struct retro_rumble_interface *rumble =
                (struct retro_rumble_interface *)data;
        rumble->set_rumble_state = set_rumble_state;
        return true;
      }
          return true;
    case RETRO_ENVIRONMENT_GET_TARGET_REFRESH_RATE:
      if (data) {
        *(float *)data = 60.0f;
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_GET_FASTFORWARDING:
      if (data) {
        *(bool *)data = g_fastForward.load();
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_GET_PREFERRED_HW_RENDER:
      if (data) {
        *(unsigned *)data = g_isDsCore.load() ? RETRO_HW_CONTEXT_NONE : RETRO_HW_CONTEXT_OPENGLES3;
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_GET_INPUT_DEVICE_CAPABILITIES:
      if (data) {
        *(uint64_t *)data = (1ULL << RETRO_DEVICE_JOYPAD) |
                (1ULL << RETRO_DEVICE_ANALOG) |
                (1ULL << RETRO_DEVICE_MOUSE) |
                (1ULL << RETRO_DEVICE_POINTER);
        return true;
      }
          return false;
    case RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE:
      if (g_useVulkan && vulkanInterface()) {
        *reinterpret_cast<void **>(data) = vulkanInterface();
        return true;
      }
          return false;
    default:
      // Silently ignore experimental queries (0x10000 bit set)
      if (cmd >= 0x10000) {
        return false;
      }
          static unsigned lastUnhandledCmd = 0;
          if (cmd != lastUnhandledCmd) {
            LOGD("EnvironmentCallback Unhandled cmd: %u", cmd);
            lastUnhandledCmd = cmd;
          }
          return false;
  }
}