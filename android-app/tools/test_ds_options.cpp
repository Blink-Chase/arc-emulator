#include "../app/src/main/cpp/ds_options.h"
#include <cassert>
#include <iostream>
int main() {
    retro_core_option_value current[RETRO_NUM_CORE_OPTION_VALUES_MAX] = {{"Mouse", nullptr}, {"Touch", nullptr}, {"Joystick", nullptr}, {"disabled", nullptr}};
    retro_core_option_value alternate[RETRO_NUM_CORE_OPTION_VALUES_MAX] = {{"Mouse", nullptr}, {"Touchscreen", nullptr}};
    retro_core_option_value unsupported[RETRO_NUM_CORE_OPTION_VALUES_MAX] = {{"Mouse", nullptr}};
    assert(std::string(ArcDsTouchValue(current)) == "Touch");
    assert(std::string(ArcDsTouchValue(alternate)) == "Touchscreen");
    assert(ArcDsTouchValue(unsupported) == nullptr);
    assert(ArcDsTouchValue(nullptr) == nullptr);
    assert(ArcDsLegacyTouchValue("Touch Mode; Mouse|Touch|Joystick|disabled") == "Touch");
    assert(ArcDsLegacyTouchValue("Mode; Mouse|Touchscreen") == "Touchscreen");
    assert(ArcDsLegacyTouchValue("Touch is in the label; Mouse|Joystick").empty());
    assert(ArcDsLegacyTouchValue("invalid").empty());
    assert(ArcDsLegacyTouchValue(nullptr).empty());
    std::cout << "DS option capability regressions passed\n";
}
