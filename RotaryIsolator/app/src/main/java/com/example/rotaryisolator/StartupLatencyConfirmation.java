package com.example.rotaryisolator;

import java.util.Arrays;

/**
 * One optional confirmation of the early transport estimate after musical
 * phase acquisition. Only independent, valid timestamp observations enter
 * this window. It is not a measurement of dry-vs-wet acoustic latency.
 * Never retune a running effect indefinitely or override manual ownership.
 */
public final class StartupLatencyConfirmation {
    private final double[] window = new double[7];
    private final long[] times = new long[7];
    private final double[] sorted = new double[7];
    private int size, cursor;
    private long started = -1, last = -1;
    private boolean done;
    public void reset() {
        size = cursor = 0;
        started = last = -1;
        done = false;
    }

    /**
     * Runtime transport tracking. Keep the existing manual trim and phase flip
     * independent: return only a bounded change to the measured latency.
     * Seven independent readings on a stable plateau are required; never chase
     * timestamp jitter, gaps or isolated outliers.
     */
    public static final class Tracking {
        private final double[] readings = new double[7];
        private final double[] ordered = new double[7];
        private int count;
        private long first = -1, last = -1;
        public void reset() { count = 0; first = last = -1; }
        public double observe(double raw, long nowMs, double appliedMs) {
            if (!Double.isFinite(appliedMs)) { reset(); return Double.NaN; }
            if (!Double.isFinite(raw) || raw < 0 || raw > 2000) {
                reset(); return Double.NaN;
            }
            if (last >= 0 && nowMs - last < 150) return Double.NaN;
            if (last >= 0 && nowMs - last > 700) reset();
            if (count == 0) first = nowMs;
            last = nowMs;
            readings[count++] = raw;
            if (count < readings.length) return Double.NaN;
            System.arraycopy(readings, 0, ordered, 0, readings.length);
            Arrays.sort(ordered);
            boolean stable = nowMs - first >= 1000 && ordered[6]-ordered[0] <= 1.5;
            double error = ordered[3] - appliedMs;
            reset();
            if (!stable || Math.abs(error) < 0.75) return Double.NaN;
            // Small corrections avoid a sudden read-pointer movement. A larger
            // confirmed displacement converges over successive independent windows.
            return appliedMs + Math.max(-2.0, Math.min(2.0, error));
        }
    }

    /** Return a replacement estimate once, or NaN if no change is warranted. */
    public double observe(double raw, long nowMs, boolean ready,
                          boolean owned, double earlyEstimate) {
        if (done) return Double.NaN;
        if (owned) { done = true; return Double.NaN; }
        if (!ready || !Double.isFinite(earlyEstimate)) {
            size = cursor = 0;
            started = last = -1;
            return Double.NaN;
        }
        if (started < 0) started = nowMs;
        if (nowMs - started > 4000) { done = true; return Double.NaN; }
        if (!Double.isFinite(raw) || raw < 0 || raw > 2000 ||
                (last >= 0 && nowMs - last < 150)) return Double.NaN;
        if (last >= 0 && nowMs - last > 700) size = cursor = 0;
        last = nowMs;
        window[cursor] = raw;
        times[cursor] = nowMs;
        cursor = (cursor+1)%window.length;
        size = Math.min(size+1,window.length);
        if (size < 7 || nowMs - times[cursor] < 1000) return Double.NaN;
        System.arraycopy(window,0,sorted,0,size);
        Arrays.sort(sorted,0,size);
        // All seven readings must be close; reject a startup plateau ending
        // in a queue change, a mixed route, or a stale/outlying timestamp.
        if (sorted[6]-sorted[0] > 4.0) return Double.NaN;
        done = true;
        double median=sorted[3];
        return Math.abs(median-earlyEstimate)>2.0 ? median : Double.NaN;
    }
}
