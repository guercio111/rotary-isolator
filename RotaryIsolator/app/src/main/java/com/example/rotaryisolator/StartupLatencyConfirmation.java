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
