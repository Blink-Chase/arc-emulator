#include "audio.h"
#include "audio_ring.h"
#include "audio_metrics.h"

std::atomic<bool> g_audioMetricsEnabled{false};
std::atomic<bool> g_firstAudioPending{false};
std::atomic<int64_t> g_audioDroppedFrames{0};
std::atomic<int64_t> g_audioMaxCallbackGapUs{0};
std::atomic<int64_t> g_audioMaxRunUs{0};
std::atomic<int64_t> g_audioLastCallbackUs{0};

void ResetAudioMetrics() {
  g_firstAudioPending.store(false);
  g_audioDroppedFrames.store(0);
  g_audioOverflows.store(0);
  g_audioMaxCallbackGapUs.store(0);
  g_audioMaxRunUs.store(0);
  g_audioLastCallbackUs.store(0);
}

void AudioSampleCallback(int16_t left, int16_t right) {
  const int16_t stereo[2] = {left, right};
  AudioSampleBatchCallback(stereo, 1);
}

size_t AudioSampleBatchCallback(const int16_t *data, size_t frames) {
  if (g_fastForward.load() || !data || frames == 0 || frames > 1048576) return 0;
  // No filesystem, JNI, logging, allocation or blocking mutex in this callback.
  // Per-sample callbacks deliberately skip clock sampling.
  if (g_audioMetricsEnabled.load(std::memory_order_relaxed) && frames > 1) {
    const int64_t now = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
    const int64_t previous = g_audioLastCallbackUs.exchange(now, std::memory_order_relaxed);
    if (previous) ArcRecordMaximum(g_audioMaxCallbackGapUs, now - previous);
  }
  const size_t accepted = ArcWriteStereoFrames(g_audioRingBuffer, AUDIO_BUFFER_SIZE,
      g_audioWritePos, g_audioReadPos, data, frames);
  if (accepted < frames) {
    g_audioOverflows.fetch_add(1, std::memory_order_relaxed);
    g_audioDroppedFrames.fetch_add(frames - accepted, std::memory_order_relaxed);
  }
  if (accepted && g_audioSamplesTotal.fetch_add(accepted * 2) == 0)
    g_firstAudioPending.store(true);
  return accepted;
}

void TriggerAudioPull() {}
