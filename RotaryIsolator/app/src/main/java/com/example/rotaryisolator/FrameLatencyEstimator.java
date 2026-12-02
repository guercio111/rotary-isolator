package com.example.rotaryisolator;

import java.util.Arrays;

/**
 * Estimates transport delay for corresponding PCM frame ordinals.
 * Requires fresh streams with one output frame per input frame and no dropped
 * frames. Not a measurement of the dry signal at the physical speaker.
 * A stable initial estimate drives compensation; subsequent observations
 * are diagnostic until reset, so measurement jitter cannot move phase.
 */
public final class FrameLatencyEstimator {
    private static final long MASK = 0xffffffffL;
    private static final long MOD = 1L << 32;
    private final int rate;
    private final double[] window = new double[7];
    private final double[] sorted = new double[7];
    private int size, cursor;
    private long previousIn = -1, previousOut = -1;
    private long previousInTime = -1, previousOutTime = -1;
    private double estimate = Double.NaN;

    public FrameLatencyEstimator(int sampleRate) {
        if (sampleRate <= 0) throw new IllegalArgumentException("sampleRate");
        rate = sampleRate;
    }

    public void reset() {
        size = cursor = 0;
        previousIn = previousOut = previousInTime = previousOutTime = -1;
        estimate = Double.NaN;
    }

    public double estimateMs() { return estimate; }

    // AudioTrack can expose a wrapping 32-bit playback frame counter.
    static long unwrapOutput(long position, long written) {
        long candidate = (written & ~MASK) | (position & MASK);
        if (candidate > written) candidate -= MOD;
        return candidate;
    }

    public double observe(long inFrame, long inNs, long outPosition,
                          long outNs, long read, long written, long nowNs) {
        if (read != written || read <= 0 || inFrame <= 0 || inNs <= 0 || outNs <= 0)
            return Double.NaN;
        long outFrame = unwrapOutput(outPosition, written);
        if (outFrame <= 0 || outFrame > written
                || written - outFrame > 2L * rate
                || Math.abs(inFrame - read) > 2L * rate)
            return Double.NaN;
        // Reject repeated, regressing and stale timestamp reports.
        if (inFrame <= previousIn || outFrame <= previousOut
                || inNs <= previousInTime || outNs <= previousOutTime
                || nowNs - inNs > 2_000_000_000L || nowNs - outNs > 2_000_000_000L
                || inNs - nowNs > 2_000_000_000L || outNs - nowNs > 2_000_000_000L)
            return Double.NaN;
        previousIn = inFrame;
        previousOut = outFrame;
        previousInTime = inNs;
        previousOutTime = outNs;
        // Project both timestamps to the SAME ordinal, using the nominal rate.
        // The frame-position difference is essential, not a phase offset.
        double ms = (outNs - inNs) / 1_000_000.0
                - (outFrame - inFrame) * (1000.0 / rate);
        if (!Double.isFinite(ms) || ms < 0.0 || ms > 2000.0)
            return Double.NaN;
        if (!Double.isFinite(estimate)) {
            window[cursor] = ms;
            cursor = (cursor + 1) % window.length;
            size = Math.min(size + 1, window.length);
            if (size >= 5) {
                System.arraycopy(window, 0, sorted, 0, size);
                Arrays.sort(sorted, 0, size);
                // At least five readings must agree within four milliseconds.
                int best = 0;
                double spread = Double.POSITIVE_INFINITY;
                for (int i = 0; i + 4 < size; i++) {
                    double width = sorted[i + 4] - sorted[i];
                    if (width < spread) { spread = width; best = i; }
                }
                if (spread <= 4.0) estimate = sorted[best + 2];
            }
        }
        return ms;
    }
}
