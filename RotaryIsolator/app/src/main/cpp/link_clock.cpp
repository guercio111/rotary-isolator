#include <jni.h>

#include <ableton/Link.hpp>

#include <cmath>
#include <cstdint>
#include <memory>
#include <mutex>
#include <chrono>

namespace {
std::mutex gMutex;
std::unique_ptr<ableton::Link> gLink;
double gLastTempo = 0.0;
jlong gLastMasterPhaseMs = 0;
bool gHasMasterPhase = false;

using Microseconds = std::chrono::microseconds;

Microseconds toLinkTime(ableton::Link& link, jlong elapsedRealtimeNs,
                        jlong referenceElapsedRealtimeNs) {
    const auto linkNow = link.clock().micros();
    const auto deltaUs = (elapsedRealtimeNs - referenceElapsedRealtimeNs) / 1000;
    return linkNow + Microseconds(deltaUs);
}
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_rotaryisolator_LinkClock_nativeUpdate(
    JNIEnv*, jclass, jdouble bpm, jlong masterPhaseMs, jlong nowElapsedRealtimeNs) {
    if (!std::isfinite(bpm) || bpm < 1.0 || bpm > 400.0 ||
        masterPhaseMs <= 0 || nowElapsedRealtimeNs <= 0) {
        return JNI_FALSE;
    }

    try {
        std::lock_guard<std::mutex> lock(gMutex);
        if (!gLink) {
            gLink = std::make_unique<ableton::Link>(bpm);
            // Do not call enable(true): FREQUALIZER uses Link only as a local clock.
        }

        const auto linkNow = gLink->clock().micros();
        auto state = gLink->captureAppSessionState();
        bool changed = false;

        // The MASTER detector supplies an external phase anchor. Force only when
        // that anchor actually changes (initial acquisition or a deliberate resync);
        // never force on every audio buffer, which would introduce phase jitter.
        if (!gHasMasterPhase || masterPhaseMs != gLastMasterPhaseMs) {
            const auto masterPhaseElapsedUs = masterPhaseMs * 1000;
            const auto javaNowElapsedUs = nowElapsedRealtimeNs / 1000;
            const auto phaseDeltaUs = masterPhaseElapsedUs - javaNowElapsedUs;
            const auto phaseTime = linkNow + Microseconds(phaseDeltaUs);
            state.forceBeatAtTime(0.0, phaseTime, 1.0);
            gLastMasterPhaseMs = masterPhaseMs;
            gHasMasterPhase = true;
            changed = true;
        }

        // Tempo changes take effect at the current Link time and preserve the
        // already-running beat position. The MASTER BPM estimator is untouched.
        if (!std::isfinite(gLastTempo) || std::abs(bpm - gLastTempo) > 0.001) {
            state.setTempo(bpm, linkNow);
            gLastTempo = bpm;
            changed = true;
        }

        if (changed) {
            gLink->commitAppSessionState(state);
        }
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
        const auto start = state.timeAtBeat(0.0, quantumBeats);
        const auto end = state.timeAtBeat(quantumBeats, quantumBeats);
        const auto duration = end - start;
        const double milliseconds =
            std::chrono::duration<double, std::milli>(duration).count();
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
        return static_cast<jlong>(INT64_MIN);
    }

    try {
        std::lock_guard<std::mutex> lock(gMutex);
        if (!gLink) return static_cast<jlong>(INT64_MIN);

        const auto linkNow = gLink->clock().micros();
        const auto shiftUs = static_cast<int64_t>(std::llround(phaseShiftMs * 1000.0));
        const auto queryTime = linkNow - Microseconds(shiftUs);
        const auto state = gLink->captureAppSessionState();
        const double beat = state.beatAtTime(queryTime, 1.0);
        if (!std::isfinite(beat)) return static_cast<jlong>(INT64_MIN);
        return static_cast<jlong>(std::floor(beat));
    } catch (...) {
        return static_cast<jlong>(INT64_MIN);
    }
}
