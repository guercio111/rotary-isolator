package com.example.rotaryisolator;

/**
 * Streaming tempo estimator for 48 kHz stereo PCM.
 * Uses spectral-flux onsets and multi-hypothesis tempo autocorrelation.
 * The estimator is deliberately independent from the master clock.
 */
public final class BeatEngine {
    public static final int SAMPLE_RATE = 48000;
    private static final int HOP = 256;
    private static final int FFT_SIZE = 1024;
    private static final int RING_SIZE = 2400;
    private static final float HOP_MS = 1000f * HOP / SAMPLE_RATE;

    private final float[] novelty = new float[RING_SIZE];
    // Separate low-frequency attack evidence used ONLY for phase acquisition.
    private final float[] kickNovelty = new float[RING_SIZE];
    private final float[] sampleWindow = new float[FFT_SIZE];
    private final float[] previousMagnitude = new float[FFT_SIZE / 2 + 1];
    private final float[] real = new float[FFT_SIZE];
    private final float[] imag = new float[FFT_SIZE];
    private int ringWrite, ringCount, sampleWrite, samplesFilled, hopCounter;
    private float detectedBpm, confidence;
    private long lastAnalysisMs, phaseMs;
    private double periodMs;
    private float pitchPercent;
    private boolean locked;
    private float candidateBpm;
    private int candidateStreak;
    private float lockedBpm;
    private double lockedPeriodMs;
    private boolean clockFrozen;

    public synchronized void reset() {
        ringWrite = ringCount = sampleWrite = samplesFilled = hopCounter = 0;
        detectedBpm = confidence = candidateBpm = 0f;
        candidateStreak = 0;
        lockedBpm = 0f;
        lockedPeriodMs = 0.0;
        clockFrozen = false;
        lastAnalysisMs = phaseMs = 0L;
        periodMs = 0.0;
        locked = false;
        // A reset is a complete new-track boundary, including any pitch trim.
        pitchPercent = 0f;
        for (int i = 0; i < sampleWindow.length; i++) sampleWindow[i] = 0f;
        for (int i = 0; i < previousMagnitude.length; i++) previousMagnitude[i] = 0f;
    }

    /** Symmetric turntable pitch control: -10% to +10%, zero at center. */
    private float effectiveClockBpm(float baseBpm) {
        if (baseBpm <= 0f) return 0f;
        // Keep the detector, LOCK clock, UI and delay DSP on the same supported
        // operating range. Previously the detector period could exceed 180 BPM
        // while the DSP input was clamped to 180, creating a split clock at PITCH.
        return Math.max(60f, Math.min(180f, baseBpm * (1f + pitchPercent / 100f)));
    }

    public synchronized void setPitchPercent(float percent) {
        pitchPercent = Math.max(-10f, Math.min(10f, percent));
        float baseBpm = clockFrozen && lockedBpm > 0f ? lockedBpm : detectedBpm;
        float effectiveBpm = effectiveClockBpm(baseBpm);
        if (effectiveBpm > 0f) {
            periodMs = 60000.0 / effectiveBpm;
            if (clockFrozen) lockedPeriodMs = periodMs;
        }
    }
    public synchronized float getDetectedBpm() { return detectedBpm; }
    public synchronized float getConfidence() { return confidence; }
    // AUTO phase must wait until the tempo candidate has remained consistent
    // across several analysis windows, not just reached a momentary confidence peak.
    public synchronized boolean isTempoStable() {
        return candidateStreak >= 8 && confidence >= 0.45f;
    }
    public synchronized float getClockBpm() {
        return effectiveClockBpm(clockFrozen && lockedBpm > 0f ? lockedBpm : detectedBpm);
    }
    public synchronized boolean isLocked() { return clockFrozen; }
    public synchronized long getPhaseMs() { return phaseMs; }
    public synchronized double getPeriodMs() { return periodMs; }

    /**
     * Acquire the beat phase from recurring onsets across several beats.
     * A single loud transient (fill, snare flam, or syncopation) must not
     * move the clock by half a beat. Tempo is left untouched.
     */
    public synchronized boolean sync(long nowMs) {
        if (periodMs <= 0.0 || ringCount < 3) return false;

        // Keep the master beat period fractional instead of rounding it to a
        // whole FFT hop. A 5.33 ms rounding error otherwise accumulates across
        // repetitions and weakens phase acquisition, especially at the edges
        // of the tempo range.
        double periodFramesExact = periodMs / HOP_MS;
        int periodFrames = Math.max(2, (int)Math.round(periodFramesExact));
        // Compare up to four repetitions. At least three are required so one
        // fill or syncopated accent cannot decide the phase by itself.
        int cycles = Math.min(4, (int)Math.floor(
                (ringCount - periodFramesExact - 3.0) / periodFramesExact));
        if (cycles < 3) return false;

        double[] phaseScores = new double[periodFrames + 1];
        double[] kickScores = new double[periodFrames + 1];
        int bestKickAge = -1;
        double bestKickScore = 0.0;
        int bestAge = -1;
        double bestScore = Double.NEGATIVE_INFINITY;

        // A centered weighted neighborhood avoids the broad plateaus created
        // by taking a flat maximum across +/-2 frames.
        for (int age = 1; age <= periodFrames; age++) {
            double score = 0.0;
            for (int beat = 0; beat < cycles; beat++) {
                double targetAge = age + beat * periodFramesExact;
                double local = 0.50 * atFromNewestInterpolated(targetAge);
                double weight = 0.50;
                if (targetAge - 1.0 >= 1.0) {
                    local += 0.20 * atFromNewestInterpolated(targetAge - 1.0);
                    weight += 0.20;
                }
                if (targetAge + 1.0 < ringCount - 1) {
                    local += 0.20 * atFromNewestInterpolated(targetAge + 1.0);
                    weight += 0.20;
                }
                if (targetAge - 2.0 >= 1.0) {
                    local += 0.05 * atFromNewestInterpolated(targetAge - 2.0);
                    weight += 0.05;
                }
                if (targetAge + 2.0 < ringCount - 1) {
                    local += 0.05 * atFromNewestInterpolated(targetAge + 2.0);
                    weight += 0.05;
                }
                score += local / weight;
            }
            score /= cycles;
            phaseScores[age] = score;
            double kickScore = 0.0;
            for (int b = 0; b < cycles; b++) {
                kickScore += weightedKickAt(age + b * periodFramesExact);
            }
            kickScore /= cycles;
            kickScores[age] = kickScore;
            if (kickScore > bestKickScore) {
                bestKickScore = kickScore;
                bestKickAge = age;
            }
            if (score > bestScore) {
                bestScore = score;
                bestAge = age;
            }
        }

        if (bestAge < 0 || bestScore <= 0.0) return false;

        // A persistent kick distinguishes the beat from a repeating hi-hat
        // or clap in the half-beat position. Use it as a phase discriminator,
        // not as a second tempo detector. Choose the broadband attack close
        // to the kick, because its leading transient can precede sub-bass rise.
        if (bestKickAge > 0 && bestKickScore >= 0.20) {
            int rivalAge = 1 + Math.floorMod(bestKickAge - 1
                    + (int)Math.round(periodFramesExact * 0.5), periodFrames);
            int supportedBeats = 0;
            for (int b = 0; b < cycles; b++) {
                if (weightedKickAt(bestKickAge + b * periodFramesExact)
                        >= Math.max(0.10, bestKickScore * 0.25)) supportedBeats++;
            }
            if (supportedBeats >= 3 &&
                    bestKickScore >= 1.6 * Math.max(0.001, kickScores[rivalAge])) {
                int supportedAge = -1;
                double supportedScore = -1.0;
                for (int age = 1; age <= periodFrames; age++) {
                    double distance = Math.abs(age - bestKickAge);
                    distance = Math.min(distance, Math.abs(periodFramesExact - distance));
                    if (distance <= 4.0 && phaseScores[age] > supportedScore) {
                        supportedScore = phaseScores[age];
                        supportedAge = age;
                    }
                }
                if (supportedAge > 0 && supportedScore > 0.0) bestAge = supportedAge;
            }
        }

        // Parabolic interpolation estimates the onset between 5.33 ms frames.
        int leftAge = bestAge == 1 ? periodFrames : bestAge - 1;
        int rightAge = bestAge == periodFrames ? 1 : bestAge + 1;
        double left = phaseScores[leftAge];
        double center = phaseScores[bestAge];
        double right = phaseScores[rightAge];
        double denominator = left - 2.0 * center + right;
        double fraction = 0.0;
        if (Math.abs(denominator) > 1.0e-9) {
            fraction = 0.5 * (left - right) / denominator;
            fraction = Math.max(-0.5, Math.min(0.5, fraction));
        }
        double phaseAge = bestAge + fraction;
        // FFT novelty is timestamped when the 1024-sample window is complete,
        // but its energy/onset estimate is centered half a window earlier.
        // Remove that fixed analysis-window group delay so AUTO aligns to the
        // actual musical transient rather than ~10.7 ms after it.
        long fftCenterDelayMs = Math.round(1000.0 * FFT_SIZE / (2.0 * SAMPLE_RATE));
        phaseMs = nowMs - Math.round(phaseAge * HOP_MS) - fftCenterDelayMs;
        locked = true;
        return true;
    }

    /** Freeze/unfreeze the tempo clock. Detection continues in the background. */
    public synchronized void setClockLocked(boolean value) {
        if (value && !clockFrozen && periodMs > 0.0) {
            lockedBpm = detectedBpm;
            lockedPeriodMs = 60000.0 / effectiveClockBpm(lockedBpm);
            periodMs = lockedPeriodMs;
        } else if (!value) {
            lockedBpm = 0f;
            lockedPeriodMs = 0.0;
            locked = false;
        }
        clockFrozen = value;
    }

    /** Fine phase nudge; positive moves the clock later, negative earlier. */
    public synchronized void nudgePhase(float milliseconds) {
        // Phase arrows stay active in AUTO and LOCK; tempo estimation/freeze
        // is untouched and only the shared clock anchor is moved.
        if (phaseMs > 0L && periodMs > 0.0) {
            phaseMs += Math.round(milliseconds);
            locked = true;
        }
    }

    public synchronized void resetPhase() {
        phaseMs = 0L;
        locked = false;
        clockFrozen = false;
        lockedBpm = 0f;
        lockedPeriodMs = 0.0;
    }

    public synchronized void process(short[] pcm, int length, long nowMs) {
        if (pcm == null) return;
        int usable = Math.min(length, pcm.length);
        for (int i = 0; i + 1 < usable; i += 2) {
            float mono = ((pcm[i] + pcm[i + 1]) * 0.5f) / 32768f;
            sampleWindow[sampleWrite] = mono;
            sampleWrite = (sampleWrite + 1) % FFT_SIZE;
            if (samplesFilled < FFT_SIZE) samplesFilled++;
            hopCounter++;
            if (samplesFilled == FFT_SIZE && hopCounter >= HOP) {
                hopCounter = 0;
                addSpectralFlux();
            }
        }
        if (nowMs - lastAnalysisMs >= 250L && ringCount >= 900) {
            analyse(nowMs);
            lastAnalysisMs = nowMs;
        }
    }

    /** Hann-windowed spectral flux, balanced across bass, mid and high bands. */
    private void addSpectralFlux() {
        for (int i = 0; i < FFT_SIZE; i++) {
            int index = sampleWrite + i;
            if (index >= FFT_SIZE) index -= FFT_SIZE;
            float hann = 0.5f - 0.5f * (float)Math.cos(2.0 * Math.PI * i / (FFT_SIZE - 1));
            real[i] = sampleWindow[index] * hann;
            imag[i] = 0f;
        }
        fft(real, imag);

        double lowFlux = 0, midFlux = 0, highFlux = 0;
        double kickFlux = 0;
        double lowEnergy = 0, midEnergy = 0, highEnergy = 0;
        for (int k = 1; k <= FFT_SIZE / 2; k++) {
            float mag = (float)Math.sqrt(real[k] * real[k] + imag[k] * imag[k]);
            float rise = Math.max(0f, mag - previousMagnitude[k]);
            previousMagnitude[k] = mag;
            if (k <= 3) kickFlux += rise;
            if (k <= 8) { lowFlux += rise; lowEnergy += mag; }
            else if (k <= 64) { midFlux += rise; midEnergy += mag; }
            else if (k <= 220) { highFlux += rise; highEnergy += mag; }
        }
        // Relative flux prevents bass-heavy recordings from masking snare/hat attacks.
        double low = lowFlux / (0.015 + lowEnergy);
        double mid = midFlux / (0.015 + midEnergy);
        double high = highFlux / (0.015 + highEnergy);
        float onset = (float)(0.55 * low + 1.00 * mid + 0.75 * high);
        onset = (float)Math.log1p(Math.max(0.0, onset));
        novelty[ringWrite] = onset;
        kickNovelty[ringWrite] = (float)Math.log1p(kickFlux);
        ringWrite = (ringWrite + 1) % RING_SIZE;
        if (ringCount < RING_SIZE) ringCount++;
    }

    /** In-place radix-2 Cooley-Tukey FFT. */
    private static void fft(float[] re, float[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                float tr = re[i]; re[i] = re[j]; re[j] = tr;
                float ti = im[i]; im[i] = im[j]; im[j] = ti;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double angle = -2.0 * Math.PI / len;
            float wLenR = (float)Math.cos(angle), wLenI = (float)Math.sin(angle);
            for (int i = 0; i < n; i += len) {
                float wr = 1f, wi = 0f;
                for (int j = 0; j < len / 2; j++) {
                    int u = i + j, v = u + len / 2;
                    float vr = re[v] * wr - im[v] * wi;
                    float vi = re[v] * wi + im[v] * wr;
                    re[v] = re[u] - vr; im[v] = im[u] - vi;
                    re[u] += vr; im[u] += vi;
                    float nextWr = wr * wLenR - wi * wLenI;
                    wi = wr * wLenI + wi * wLenR;
                    wr = nextWr;
                }
            }
        }
    }

    private void analyse(long nowMs) {
        int minLag = (int)(60000.0 / 200.0 / HOP_MS);
        int maxLag = (int)(60000.0 / 60.0 / HOP_MS);
        int window = Math.min(ringCount - maxLag - 1, 1400);
        if (window < 700) return;

        double mean = 0.0;
        for (int i = 0; i < window; i++) mean += atFromNewest(i);
        mean /= window;
        double[] scores = new double[maxLag + 1];
        double[] tempoScores = new double[maxLag + 1];
        for (int lag = minLag / 2; lag <= maxLag; lag++) {
            double xy = 0.0, xx = 0.0, yy = 0.0;
            for (int i = 0; i < window; i++) {
                double x = atFromNewest(i) - mean;
                double y = atFromNewest(i + lag) - mean;
                xy += x * y; xx += x * x; yy += y * y;
            }
            scores[lag] = xy / Math.sqrt(Math.max(1e-12, xx * yy));
        }

        int chosenLag = 0;
        double bestScore = -1.0;
        for (int lag = minLag; lag <= maxLag; lag++) {
            double direct = Math.max(0.0, scores[lag]);
            if (direct < 0.06) continue;
            double score = direct;
            if (lag * 2 <= maxLag) score += 0.50 * Math.max(0.0, scores[lag * 2]);
            if (lag * 3 <= maxLag) score += 0.20 * Math.max(0.0, scores[lag * 3]);

            // If a slower candidate has clear periodic evidence at twice its
            // tempo, penalize the half-time interpretation.
            if (lag / 2 >= minLag) score -= 0.55 * Math.max(0.0, scores[lag / 2]);

            float bpm = 60000f / (lag * HOP_MS);
            // Very gentle DJ-tempo prior, never enough to override real evidence.
            score += 0.025 * Math.exp(-Math.abs(bpm - 120.0) / 45.0);
            tempoScores[lag] = score;
            if (score > bestScore) { bestScore = score; chosenLag = lag; }
        }

        if (chosenLag == 0) {
            confidence *= 0.92f;
            if (confidence < 0.12f && !clockFrozen) locked = false;
            candidateStreak = 0;
            return;
        }

        // Parabolic interpolation around the autocorrelation peak estimates
        // a fractional FFT hop. This removes integer-lag BPM quantization, whose
        // timing error grows into a larger offset on long beat divisions.
        double fractionalLag = chosenLag;
        if (chosenLag > minLag && chosenLag < maxLag) {
            double left = tempoScores[chosenLag - 1];
            double center = tempoScores[chosenLag];
            double right = tempoScores[chosenLag + 1];
            double denominator = left - 2.0 * center + right;
            if (left > 0.0 && right > 0.0 && denominator < -1.0e-9) {
                double offset = 0.5 * (left - right) / denominator;
                fractionalLag += Math.max(-0.5, Math.min(0.5, offset));
            }
        }
        float rawBpm = (float)(60000.0 / (fractionalLag * HOP_MS));
        float quality = (float)Math.max(0.0, Math.min(1.0,
                (scores[chosenLag] - 0.05) / 0.42));

        if (candidateBpm == 0f || Math.abs(rawBpm - candidateBpm) > Math.max(1.5f, candidateBpm * 0.018f)) {
            candidateBpm = rawBpm;
            candidateStreak = 1;
        } else {
            candidateBpm += (rawBpm - candidateBpm) * 0.15f;
            candidateStreak = Math.min(24, candidateStreak + 1);
        }

        boolean octaveChange = detectedBpm > 0f &&
                (candidateBpm / detectedBpm > 1.80f || candidateBpm / detectedBpm < 0.56f);
        int confirmationsNeeded = octaveChange ? 16 : 4;
        if (candidateStreak < confirmationsNeeded) {
            confidence *= 0.985f;
            return;
        }

        if (detectedBpm == 0f) {
            detectedBpm = candidateBpm;
        } else if (octaveChange) {
            // Octave changes require sustained evidence; then switch cleanly.
            detectedBpm = candidateBpm;
        } else {
            float delta = candidateBpm - detectedBpm;
            detectedBpm += Math.max(-0.35f, Math.min(0.35f, delta)) * 0.18f;
        }

        float stability = Math.min(1f, candidateStreak / 8f);
        float measuredConfidence = quality * stability;
        confidence = confidence * 0.82f + measuredConfidence * 0.18f;

        if (!clockFrozen) {
            double newPeriod = 60000.0 / getClockBpm();
            if (periodMs <= 0.0) {
                periodMs = newPeriod;
                phaseMs = nowMs;
                locked = confidence > 0.25f;
            } else {
                periodMs += (newPeriod - periodMs) * 0.02;
                if (!locked && confidence > 0.35f) {
                    phaseMs = nowMs;
                    locked = true;
                }
            }
        }
    }

    private float atFromNewest(int age) {
        int index = ringWrite - 1 - age;
        while (index < 0) index += RING_SIZE;
        return novelty[index];
    }

    private double kickAt(double age) {
        double bounded = Math.max(0.0, Math.min(ringCount - 1.0, age));
        int lo = (int)Math.floor(bounded);
        int hi = Math.min(ringCount - 1, lo + 1);
        int i = Math.floorMod(ringWrite - 1 - lo, RING_SIZE);
        int j = Math.floorMod(ringWrite - 1 - hi, RING_SIZE);
        double f = bounded - lo;
        return kickNovelty[i] * (1.0 - f) + kickNovelty[j] * f;
    }

    private double weightedKickAt(double age) {
        double sum = 0.50 * kickAt(age), weight = 0.50;
        if (age - 1.0 >= 1.0) { sum += 0.20 * kickAt(age - 1.0); weight += 0.20; }
        if (age + 1.0 < ringCount - 1) { sum += 0.20 * kickAt(age + 1.0); weight += 0.20; }
        if (age - 2.0 >= 1.0) { sum += 0.05 * kickAt(age - 2.0); weight += 0.05; }
        if (age + 2.0 < ringCount - 1) { sum += 0.05 * kickAt(age + 2.0); weight += 0.05; }
        return sum / weight;
    }

    /** Linear interpolation keeps multi-beat phase scoring on the fractional-hop clock. */
    private double atFromNewestInterpolated(double age) {
        double boundedAge = Math.max(0.0, Math.min(ringCount - 1.0, age));
        int lower = (int)Math.floor(boundedAge);
        int upper = Math.min(ringCount - 1, lower + 1);
        double fraction = boundedAge - lower;
        return atFromNewest(lower) * (1.0 - fraction) + atFromNewest(upper) * fraction;
    }
}
