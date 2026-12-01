#include <jni.h>

#include <ableton/Link.hpp>

#include <cmath>
#include <cstdint>
#include <limits>
#include <memory>
#include <mutex>
#include <chrono>
#include <time.h>

namespace {
using Microseconds = std::chrono::microseconds;

// Android elapsedRealtime() and elapsedRealtimeNanos() use CLOCK_BOOTTIME.
// Give Ableton Link that exact same clock domain so the MASTER phase anchor,
// DSP timing, and Link timeline cannot drift because of epoch conversion.
class AndroidElapsedRealtimeClock {
public:
    Microseconds micros() const {
        timespec ts{};
        if (::clock_gettime(CLOCK_BOOTTIME, &ts) != 0) {
            return Microseconds(0);
        }
        const int64_t value = static_cast<int64_t>(ts.tv_sec) * 1000000LL
            + static_cast<int64_t>(ts.tv_nsec) / 1000LL;
        return Microseconds(value);
    }
};

using LocalLink = ableton::BasicLink<AndroidElapsedRealtimeClock>;

std::mutex gMutex;
std::unique_ptr<LocalLink> gLink;
double gLastTempo = 0.0;
jlong gLastMasterPhaseMs = 0;
bool gHasMasterPhase = false;
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_rotaryisolator_LinkClock_nativeUpdate(
    JNIEnv*, jclass, jdouble bpm, jlong masterPhaseMs) {
    if (!std::isfinite(bpm) || bpm < 1.0 || bpm > 400.0 || masterPhaseMs <= 0) {
        return JNI_FALSE;
    }

    try {
        std::lock_guard<std::mutex> lock(gMutex);
        if (!gLink) {
            gLink = std::make_unique<LocalLink>(bpm);
            // Do not call enable(true): this is a local clock, not a network session.
        }

        const auto linkNow = gLink->clock().micros();
        auto state = gLink->captureAppSessionState();
        bool changed = false;

        // Import MASTER phase only on first acquisition or an actual phase change.
        // Never force the timeline on every audio buffer: that would add jitter.
        if (!gHasMasterPhase || masterPhaseMs != gLastMasterPhaseMs) {
            const auto phaseTime = Microseconds(masterPhaseMs * 1000LL);
            state.forceBeatAtTime(0.0, phaseTime, 1.0);
            gLastMasterPhaseMs = masterPhaseMs;
            gHasMasterPhase = true;
            changed = true;
        }

        // A tempo update preserves the current beat position. MASTER remains
        // the only detector; Link is only the shared high-resolution timeline.
        if (!std::isfinite(gLastTempo) || std::abs(bpm - gLastTempo) > 0.001) {
            state.setTempo(bpm, linkNow);
            gLastTempo = bpm;
            changed = true;
        }

        if (changed) gLink->commitAppSessionState(state);
        return JNI_TRUE;
    } catch (...) {
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_example_rotaryisolator_LinkClock_nativeQuantumDurationMs(
    JNIEnv*, jclass, jdouble quantumBeats) {
    if (!std::isfinite(quantumBeats) || quantumBeats <= 0.0) return 0.0;

    try {
        std::lock_guard<std::mutex> lock(gMutex);
        if (!gLink) return 0.0;
        const auto state = gLink->captureAppSessionState();
        const double bpm = state.tempo();
        if (!std::isfinite(bpm) || bpm <= 0.0) return 0.0;
        // The Link session tempo is the single source for every quantum.
        // Keep the result in double precision until it reaches the DSP.
        const double milliseconds = 60000.0 * quantumBeats / bpm;
        return std::isfinite(milliseconds) && milliseconds > 0.0
            ? milliseconds : 0.0;
    } catch (...) {
        return 0.0;
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_rotaryisolator_LinkClock_nativeBeatIndexAt(
    JNIEnv*, jclass, jlong nowElapsedRealtimeNs, jdouble phaseShiftMs) {
    if (nowElapsedRealtimeNs <= 0 || !std::isfinite(phaseShiftMs)) {
        return std::numeric_limits<jlong>::min();
    }

    try {
        std::lock_guard<std::mutex> lock(gMutex);
        if (!gLink) return std::numeric_limits<jlong>::min();

        const auto queryUs = nowElapsedRealtimeNs / 1000LL
            - static_cast<int64_t>(std::llround(phaseShiftMs * 1000.0));
        const auto state = gLink->captureAppSessionState();
        const double beat = state.beatAtTime(Microseconds(queryUs), 1.0);
        if (!std::isfinite(beat)) return std::numeric_limits<jlong>::min();
        return static_cast<jlong>(std::floor(beat));
    } catch (...) {
        return std::numeric_limits<jlong>::min();
    }
}
