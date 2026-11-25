#pragma once
#include <atomic>
#include <cstdint>

extern std::atomic<bool> g_audioMetricsEnabled;
extern std::atomic<bool> g_firstAudioPending;
extern std::atomic<int64_t> g_audioDroppedFrames;
extern std::atomic<int64_t> g_audioMaxCallbackGapUs;
extern std::atomic<int64_t> g_audioMaxRunUs;
extern std::atomic<int64_t> g_audioLastCallbackUs;
void ResetAudioMetrics();
inline void ArcRecordMaximum(std::atomic<int64_t> &maximum, int64_t value) {
    int64_t old = maximum.load(std::memory_order_relaxed);
    while (value > old && !maximum.compare_exchange_weak(old, value, std::memory_order_relaxed)) {}
}
