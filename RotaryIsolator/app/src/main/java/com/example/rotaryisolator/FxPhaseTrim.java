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
    }
}
