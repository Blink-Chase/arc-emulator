#pragma once
#include "libretro.h"
#include <cmath>

inline bool ArcValidAvInfo(const retro_system_av_info &av) {
    const auto &g = av.geometry;
    return g.base_width && g.base_height && g.max_width >= g.base_width &&
        g.max_height >= g.base_height && g.max_width <= 16384 && g.max_height <= 16384 &&
        std::isfinite(g.aspect_ratio) && g.aspect_ratio >= 0 &&
        std::isfinite(av.timing.fps) && av.timing.fps >= 1 && av.timing.fps <= 1000 &&
        std::isfinite(av.timing.sample_rate) && av.timing.sample_rate >= 1000 && av.timing.sample_rate <= 384000;
}
inline double ArcAvAspect(const retro_game_geometry &g) {
    return g.aspect_ratio > 0 ? g.aspect_ratio : static_cast<double>(g.base_width) / g.base_height;
}
/** Apply synchronously or leave the entire state unchanged. Dynamic AudioTrack
 * rate changes and hardware-context rebuilds are deliberately not advertised. */
inline const char *ArcApplySystemAvInfo(retro_system_av_info &current,
        const retro_system_av_info *requested, bool software, bool inRun) {
    if (!inRun) return "request outside retro_run";
    if (!requested || !ArcValidAvInfo(*requested)) return "invalid AV information";
    if (!ArcValidAvInfo(current)) return "initial AV state unavailable";
    if (requested->timing.sample_rate != current.timing.sample_rate)
        return "sample-rate change requires synchronous AudioTrack reconfiguration";
    if (std::abs(ArcAvAspect(requested->geometry) - ArcAvAspect(current.geometry)) > 0.000001)
        return "aspect change requires frontend layout reconfiguration";
    if (!software && (requested->geometry.base_width != current.geometry.base_width ||
            requested->geometry.base_height != current.geometry.base_height ||
            requested->geometry.max_width != current.geometry.max_width ||
            requested->geometry.max_height != current.geometry.max_height))
        return "hardware geometry change requires context reconfiguration";
    // Software presentation uses each callback's checked dimensions/pitch and
    // owns no fixed-size texture/FBO. Same-aspect changes need no driver rebuild.
    current = *requested;
    return nullptr;
}
