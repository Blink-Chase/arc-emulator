#pragma once
#include "libretro.h"
#include <cstring>
#include <string>

// Select only a pointer mode that the loaded build actually advertises.
inline const char *ArcDsTouchValue(const retro_core_option_value *values) {
    if (!values) return nullptr;
    for (unsigned i = 0; i < RETRO_NUM_CORE_OPTION_VALUES_MAX && values[i].value; ++i)
        if (std::strcmp(values[i].value, "Touch") == 0) return values[i].value;
    for (unsigned i = 0; i < RETRO_NUM_CORE_OPTION_VALUES_MAX && values[i].value; ++i)
        if (std::strcmp(values[i].value, "Touchscreen") == 0) return values[i].value;
    return nullptr;
}
inline std::string ArcDsLegacyTouchValue(const char *definition) {
    if (!definition) return {};
    std::string text(definition);
    auto begin = text.find(';');
    if (begin == std::string::npos) return {};
    text = text.substr(begin + 1);
    while (!text.empty() && text.front() == ' ') text.erase(0, 1);
    bool touchscreen = false;
    size_t start = 0;
    do {
        auto end = text.find('|', start);
        auto value = text.substr(start, end == std::string::npos ? end : end - start);
        if (value == "Touch") return value;
        if (value == "Touchscreen") touchscreen = true;
        if (end == std::string::npos) break;
        start = end + 1;
    } while (start < text.size());
    return touchscreen ? "Touchscreen" : "";
}

inline const char *ArcModernDsValue(const char *key, const retro_core_option_value *values) {
    if (!key || !values) return nullptr;
    const char *wanted = nullptr;
    if (!std::strcmp(key, "melonds_touch_mode")) wanted = "touch";
    if (!std::strcmp(key, "melonds_console_mode")) wanted = "ds";
    if (!std::strcmp(key, "melonds_number_of_screen_layouts")) wanted = "1";
    if (!std::strcmp(key, "melonds_screen_layout1")) wanted = "top-bottom";
    if (!std::strcmp(key, "melonds_screen_gap")) wanted = "0";
    if (!std::strcmp(key, "melonds_secondary_screen_scale")) wanted = "100";
    if (!wanted) return nullptr;
    for (unsigned i = 0; i < RETRO_NUM_CORE_OPTION_VALUES_MAX && values[i].value; ++i)
        if (!std::strcmp(values[i].value, wanted)) return values[i].value;
    return nullptr; // Never manufacture unsupported values.
}

inline int16_t ArcDsPointerY(int y, bool modern, bool swapped) {
    if (!swapped) return static_cast<int16_t>(y);
    // Frontend swaps halves, not scanline order within either screen.
    if (modern) return static_cast<int16_t>(y < 0 ? y + 32768 : y - 32768);
    return static_cast<int16_t>(-y); // Preserve existing legacy mapping.
}
