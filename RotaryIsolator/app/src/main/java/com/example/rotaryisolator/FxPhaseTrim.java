package com.example.rotaryisolator;

/**
 * Shared absolute time correction. Division wrapping is a projection for
 * the output tap, never a write back into the common correction.
 * HOLD freezes an independent manual correction, while route calibration
 * remains a separate common physical measurement. TIME uses the common trim.
 */
public final class FxPhaseTrim {
    private double commonMs;
    private final double[] heldMs = new double[10];
    private final boolean[] held = new boolean[10];
    // Session-local emergency phase correction, independent of HOLD and common trim.
    private final boolean[] flipped = new boolean[10];

    public synchronized boolean isFlipped(int index) { return flipped[index]; }
    public synchronized void toggleFlip(int index) { flipped[index] = !flipped[index]; }
    public synchronized void clearFlip(int index) { flipped[index] = false; }

    public static double wrap(double ms, double period) {
        if (!Double.isFinite(ms) || !Double.isFinite(period) || period <= 0) return 0;
        double r = ms % period;
        if (r > period * 0.5) r -= period;
        if (r < -period * 0.5) r += period;
        return r;
    }

    private boolean independent(int index, boolean manual) {
        return !manual && held[index];
    }
    private double trim(int index, boolean manual) {
        return independent(index, manual) ? heldMs[index] : commonMs;
    }

    public synchronized double offsetMs(int index, boolean manual, double autoMs, double period) {
        return wrap(autoMs + trim(index, manual), period);
    }

    /**
     * Keep the selected first repeat at its intended musical delay whenever
     * causally possible. Nearest-cycle wrapping can make beat 1 and beat 2
     * produce the same first audible repeat. For short divisions and TIME
     * retain the existing projection until their separate validation.
     */
    public synchronized double playbackOffsetMs(int index, boolean manual, double autoMs, double period) {
        double absolute = autoMs + trim(index, manual);
        if (!Double.isFinite(absolute) || !Double.isFinite(period) || period <= 0) return 0;
        if (!manual && flipped[index]) absolute += period * 0.5;
        if (manual || index < 5) return wrap(absolute, period);
        final double minimumTapMs = 1.0;
        double tap = period + absolute;
        if (tap < minimumTapMs) {
            tap += Math.ceil((minimumTapMs - tap) / period) * period;
        }
        return tap - period;
    }

    // The rail is independent of every beat division, including TIME.
    // Expand only for unusually large calibrated route delays.
    public static double railHalfRange(double autoMs) {
        return Math.max(500.0, Math.abs(autoMs) + 250.0);
    }
    public static final int RAIL_MAX = 4000;
    public static int railProgress(double absoluteMs, double autoMs) {
        double half = railHalfRange(autoMs);
        return (int)Math.round(Math.max(0, Math.min(RAIL_MAX,
            RAIL_MAX * 0.5 * (1.0 - absoluteMs / half))));
    }
    public static double railPositionMs(int progress, double autoMs) {
        return railHalfRange(autoMs) * (1.0 - 2.0 * Math.max(0, Math.min(RAIL_MAX, progress)) / RAIL_MAX);
    }
    public synchronized double absoluteMs(int index, boolean manual, double autoMs) {
        return autoMs + trim(index, manual);
    }
    public synchronized void setAbsolute(int index, boolean manual, double autoMs, double targetMs) {
        if (!Double.isFinite(autoMs) || !Double.isFinite(targetMs)) return;
        double half = railHalfRange(autoMs);
        double value = Math.max(-half, Math.min(half, targetMs)) - autoMs;
        if (independent(index, manual)) heldMs[index] = value;
        else commonMs = value;
    }
    public synchronized void nudgeAbsolute(int index, boolean manual, double autoMs, double deltaMs) {
        setAbsolute(index, manual, autoMs, absoluteMs(index, manual, autoMs) + deltaMs);
    }
    /** Shared one-beat phase reference; never use a division-wrapped tap.
     * The estimate is not a measurement of the sound at the speaker. */
    public synchronized double masterReferenceErrorMs(int index, boolean manual,
            double autoMs, double measuredLatencyMs, double syncMs, double masterPeriodMs) {
        double latency = Double.isFinite(measuredLatencyMs) ? measuredLatencyMs : 0.0;
        return wrap(latency + absoluteMs(index, manual, autoMs) + syncMs, masterPeriodMs);
    }
    public synchronized double commonMs() { return commonMs; }
    public synchronized boolean isHeld(int index) { return held[index]; }

    public synchronized void toggleHold(int index) {
        if (!held[index]) heldMs[index] = commonMs;
        held[index] = !held[index];
    }

    // Do not cycle the on-screen hand over the rail edge during a manual nudge.
    // The full unwrapped correction remains common in absolute milliseconds.
    public synchronized void adjust(int index, boolean manual, double autoMs, double period, double delta) {
        if (!Double.isFinite(period) || period <= 0 || !Double.isFinite(delta)) return;
        double before = offsetMs(index, manual, autoMs, period);
        double after = Math.max(-period * 0.5, Math.min(period * 0.5, before + delta));
        // Avoid numerical ambiguity at the exact +/- half-cycle boundary.
        double margin = Math.min(0.001, period * 0.00001);
        after = Math.max(-period * 0.5 + margin, Math.min(period * 0.5 - margin, after));
        applyDelta(index, manual, after - before);
    }

    public synchronized void align(int index, boolean manual, double autoMs, double period, double target) {
        if (!Double.isFinite(target) || !Double.isFinite(period) || period <= 0) return;
        // ALIGN requests a specific visible coordinate; do not silently change
        // the target marker or the master clock.
        double before = offsetMs(index, manual, autoMs, period);
        applyDelta(index, manual, target - before);
    }

    private void applyDelta(int index, boolean manual, double delta) {
        if (independent(index, manual)) heldMs[index] += delta;
        else commonMs += delta;
    }

    public synchronized void reset() {
        commonMs = 0;
        java.util.Arrays.fill(heldMs, 0);
        java.util.Arrays.fill(held, false);
        java.util.Arrays.fill(flipped, false);
    }
}
