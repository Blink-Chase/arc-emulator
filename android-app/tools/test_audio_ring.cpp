#include "../app/src/main/cpp/audio_ring.h"
#include <cassert>
#include <iostream>
#include <thread>

int main() {
    {
        int16_t ring[8]{};
        std::atomic<int> write{0}, read{0};
        const int16_t source[] = {1,101,2,102,3,103,4,104};
        // Four stereo frames cannot fit in a ring with one reserved slot.
        assert(ArcWriteStereoFrames(ring, 8, write, read, source, 4) == 3);
        assert(write.load() == 6); // Old implementation published 7 (a split frame).
        assert(ArcWriteStereoFrames(ring, 8, write, read, source + 6, 1) == 0);
        int16_t out[8]{};
        assert(ArcReadStereoSamples(ring, 8, write, read, out, 1) == 0);
        assert(ArcReadStereoSamples(ring, 8, write, read, out, 3) == 2);
        assert(out[0] == 1 && out[1] == 101);
        assert(ArcWriteStereoFrames(ring, 8, write, read, source + 6, 1) == 1);
        assert(write.load() == 0);
        assert(ArcReadStereoSamples(ring, 8, write, read, out, 8) == 6);
        for (int i = 0; i < 6; ++i) assert(out[i] == source[i + 2]);
        assert(ArcReadStereoSamples(ring, 8, write, read, out, 8) == 0);
        assert(ArcWriteStereoFrames(ring, 8, write, read, nullptr, 4) == 0);
    }
    {
        constexpr int frames = 100000;
        int16_t ring[32]{};
        std::atomic<int> write{0}, read{0};
        std::thread producer([&] {
            for (int frame = 0; frame < frames;) {
                const int16_t pair[] = {static_cast<int16_t>(frame % 30000),
                    static_cast<int16_t>(-(frame % 30000))};
                if (ArcWriteStereoFrames(ring, 32, write, read, pair, 1)) ++frame;
                else std::this_thread::yield();
            }
        });
        int consumed = 0;
        while (consumed < frames) {
            int16_t out[17]{};
            const size_t samples = ArcReadStereoSamples(ring, 32, write, read, out, 17);
            assert(samples % 2 == 0);
            for (size_t i = 0; i < samples; i += 2, ++consumed) {
                assert(out[i] == consumed % 30000);
                assert(out[i + 1] == -(consumed % 30000));
            }
            if (!samples) std::this_thread::yield();
        }
        producer.join();
        assert(write.load() == read.load());
    }
    std::cout << "PASS: full-ring stereo integrity, accepted-frame count, odd read bounds, wraparound, "
                 "empty input and 100000 concurrent stereo frames\n";
}
