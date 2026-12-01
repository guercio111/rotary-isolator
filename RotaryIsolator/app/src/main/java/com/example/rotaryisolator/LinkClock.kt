package com.example.rotaryisolator

/**
 * Local Ableton Link timeline bridged to FREQUALIZER's existing MASTER clock.
 * Link networking is intentionally never enabled: this is a private,
 * in-process musical timeline, not a peer-discovery feature.
 */
internal object LinkClock {
    private val quantumBeats = doubleArrayOf(
        1.0 / 16.0, 1.0 / 8.0, 1.0 / 4.0, 1.0 / 2.0, 3.0 / 4.0,
        1.0, 2.0, 4.0, 8.0, 16.0
    )

    private val nativeAvailable: Boolean = try {
        System.loadLibrary("frequalizer_link")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    @Volatile private var active = false
    @Volatile private var quantumPeriodsMs = FloatArray(10)
    private var lastNativeUpdateNs = 0L
    private var lastPhaseMs = Long.MIN_VALUE
    private var lastPeriodRefreshNs = 0L

    @Synchronized
    fun update(bpm: Float, masterPhaseMs: Long, nowElapsedRealtimeNs: Long) {
        if (!nativeAvailable || !bpm.isFinite() || bpm <= 0f || masterPhaseMs <= 0L) {
            active = false
            return
        }

        val phaseChanged = masterPhaseMs != lastPhaseMs
        if (phaseChanged || nowElapsedRealtimeNs - lastNativeUpdateNs >= 100_000_000L) {
            val updated = try {
                nativeUpdate(bpm.toDouble(), masterPhaseMs, nowElapsedRealtimeNs)
            } catch (_: Throwable) {
                false
            }
            active = updated
            if (!updated) return
            lastNativeUpdateNs = nowElapsedRealtimeNs
            lastPhaseMs = masterPhaseMs
        } else {
            active = true
        }

        if (active && nowElapsedRealtimeNs - lastPeriodRefreshNs >= 100_000_000L) {
            val refreshed = FloatArray(quantumBeats.size) { index ->
                try {
                    nativeQuantumDurationMs(quantumBeats[index]).toFloat()
                } catch (_: Throwable) {
                    Float.NaN
                }
            }
            if (refreshed.all { it.isFinite() && it > 0f }) {
                quantumPeriodsMs = refreshed
            }
            lastPeriodRefreshNs = nowElapsedRealtimeNs
        }
    }

    @Synchronized
    fun deactivate() {
        active = false
    }

    fun isActive(): Boolean = active

    fun periodMs(divisionIndex: Int): Float {
        if (!active) return 0f
        return quantumPeriodsMs.getOrNull(divisionIndex.coerceIn(0, 9)) ?: 0f
    }

    fun beatIndexAt(nowElapsedRealtimeNs: Long, phaseShiftMs: Double): Long? {
        if (!active || !phaseShiftMs.isFinite()) return null
        return try {
            val value = nativeBeatIndexAt(nowElapsedRealtimeNs, phaseShiftMs)
            if (value == Long.MIN_VALUE) null else value
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic private external fun nativeUpdate(
        bpm: Double,
        masterPhaseMs: Long,
        nowElapsedRealtimeNs: Long
    ): Boolean

    @JvmStatic private external fun nativeQuantumDurationMs(quantumBeats: Double): Double

    @JvmStatic private external fun nativeBeatIndexAt(
        nowElapsedRealtimeNs: Long,
        phaseShiftMs: Double
    ): Long
}
