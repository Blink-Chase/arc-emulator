#pragma once
#include <algorithm>
#include <atomic>
#include <cstddef>
#include <cstdint>

// Single producer / single consumer. Positions and published lengths stay on
// stereo-frame boundaries, including a full ring and wraparound.
inline size_t ArcWriteStereoFrames(int16_t *ring, size_t capacity,
        std::atomic<int> &writePosition, std::atomic<int> &readPosition,
        const int16_t *data, size_t frames) {
    if (!data || capacity < 4 || capacity % 2) return 0;
    const size_t write = writePosition.load(std::memory_order_relaxed);
    const size_t read = readPosition.load(std::memory_order_acquire);
    const size_t freeSamples = (read + capacity - write - 1) % capacity;
    const size_t accepted = std::min(frames, freeSamples / 2);
    for (size_t i = 0; i < accepted * 2; ++i) ring[(write + i) % capacity] = data[i];
    writePosition.store((write + accepted * 2) % capacity, std::memory_order_release);
    return accepted;
}

inline size_t ArcReadStereoSamples(const int16_t *ring, size_t capacity,
        std::atomic<int> &writePosition, std::atomic<int> &readPosition,
        int16_t *destination, size_t maxSamples) {
    if (!destination || capacity < 4 || capacity % 2) return 0;
    const size_t write = writePosition.load(std::memory_order_acquire);
    const size_t read = readPosition.load(std::memory_order_relaxed);
    const size_t available = (write + capacity - read) % capacity;
    const size_t samples = std::min(available, maxSamples) & ~size_t(1);
    for (size_t i = 0; i < samples; ++i) destination[i] = ring[(read + i) % capacity];
    readPosition.store((read + samples) % capacity, std::memory_order_release);
    return samples;
}
