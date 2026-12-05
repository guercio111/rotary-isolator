package com.example.rotaryisolator

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan
import kotlin.math.pow

/**
 * Dense, diffuse algorithmic reverb return.
 *
 * An eight-line feedback-delay network (orthogonal Hadamard feedback matrix)
 * replaces the audible parallel-comb character of the previous experiment.
 * Input and output all-pass diffusion soften the onset and merge the late tail.
 */
internal class SchroederReverb(private val sampleRate: Int, private val legacySpectralCleanup: Boolean = false, private val sendToneV10: Boolean = false, private val historicalSelectableSend: Boolean = false, private val historicalVoicing1174: Boolean = false, private val isolateHistoricalMemory: Boolean = false, private val restored1506Audio: Boolean = false, private val restored1404Audio: Boolean = false) {
    // Experimental SEND tone: two stable, topology-preserving Butterworth
    // sections. The wet return alone is filtered; the delay loop never sees TONE.
    internal class SendTone(private val rate: Int) {
        private class Section {
            private var z1 = 0.0
            private var z2 = 0.0
            fun tick(x: Double, g: Double, high: Boolean): Double {
                val k = 1.4142135623730951
                val a = 1.0 / (1.0 + g * (g + k))
                val v1 = a * (z1 + g * (x - z2))
                val v2 = z2 + g * v1
                z1 = 2.0 * v1 - z1
                z2 = 2.0 * v2 - z2
                return if (high) x - k * v1 - v2 else v2
            }
            fun clear() { z1 = 0.0; z2 = 0.0 }
        }
        private val lp = Section()
        private val hp = Section()
        private fun coefficient(hz: Double) = tan(PI * hz.coerceIn(10.0, rate * 0.45) / rate)
        private val smoothing = 1.0 - exp(-1.0 / (rate * 0.008))
        private val neutralLp = coefficient(20000.0)
        private val neutralHp = coefficient(20.0)
        private var lpG = neutralLp
        private var hpG = neutralHp
        private var targetLpG = neutralLp
        private var targetHpG = neutralHp
        private var lpMix = 0.0
        private var hpMix = 0.0
        private var targetLpMix = 0.0
        private var targetHpMix = 0.0
        fun prepare(percent: Int) {
            val p = percent.coerceIn(0,100)
            val left = ((50 - p) / 50.0).coerceIn(0.0,1.0)
            val right = ((p - 50) / 50.0).coerceIn(0.0,1.0)
            targetLpG = coefficient(20000.0 * (250.0 / 20000.0).pow(left))
            targetHpG = coefficient(20.0 * (6000.0 / 20.0).pow(right))
            // Short neutral transition keeps the center genuinely bypassed.
            val l = (left * 10).coerceIn(0.0,1.0)
            val h = (right * 10).coerceIn(0.0,1.0)
            targetLpMix = l*l*(3-2*l)
            targetHpMix = h*h*(3-2*h)
        }
        fun tick(x: Float): Float {
            lpG += (targetLpG - lpG) * smoothing
            hpG += (targetHpG - hpG) * smoothing
            lpMix += (targetLpMix - lpMix) * smoothing
            hpMix += (targetHpMix - hpMix) * smoothing
            val l = lp.tick(x.toDouble(), lpG, false)
            val h = hp.tick(x.toDouble(), hpG, true)
            if (lpMix < 1e-7 && hpMix < 1e-7) return x
            return (x + lpMix * (l - x) + hpMix * (h - x)).toFloat()
        }
        fun clear() {
            lp.clear(); hp.clear()
            lpG = targetLpG; hpG = targetHpG
            lpMix = targetLpMix; hpMix = targetHpMix
        }
    }
    private val sendTone = SendTone(sampleRate)
    private class AllPass(delay: Int, private val coefficient: Float) {
        private val data = FloatArray(delay.coerceAtLeast(1))
        private var index = 0

        fun tick(input: Float): Float {
            val delayed = data[index]
            val output = delayed - coefficient * input
            data[index] = input + coefficient * output
            index++
            if (index == data.size) index = 0
            return output
        }

        fun clear() {
            data.fill(0f)
            index = 0
        }
    }

    /**
     * Fourth-order Linkwitz-Riley crossover (two Butterworth sections per
     * branch). LOW and HIGH are phase-aligned at the crossover and have no
     * resonant-Q boost. The two branches sum to a flat, unity-gain response.
     */
    private class Biquad(sampleRate: Int, cutoffHz: Float, highPass: Boolean) {
        private val b0: Float
        private val b1: Float
        private val b2: Float
        private val a1: Float
        private val a2: Float
        private var z1 = 0f
        private var z2 = 0f

        init {
            val w0 = (2.0 * PI * cutoffHz / sampleRate).coerceIn(0.0001, PI - 0.0001)
            val c = cos(w0)
            val alpha = sin(w0) / (2.0 * 0.7071067811865476)
            val a0 = 1.0 + alpha
            val bb0 = if (highPass) (1.0 + c) * 0.5 else (1.0 - c) * 0.5
            val bb1 = if (highPass) -(1.0 + c) else 1.0 - c
            val bb2 = bb0
            b0 = (bb0 / a0).toFloat()
            b1 = (bb1 / a0).toFloat()
            b2 = (bb2 / a0).toFloat()
            a1 = (-2.0 * c / a0).toFloat()
            a2 = ((1.0 - alpha) / a0).toFloat()
        }

        fun process(input: Float): Float {
            val output = b0 * input + z1
            z1 = b1 * input - a1 * output + z2
            z2 = b2 * input - a2 * output
            return output
        }

        fun clear() { z1 = 0f; z2 = 0f }
    }

    /**
     * Fixed, broad presence cut for the wet delay return only. No resonant
     * boost, moving filter, saturation or additional delay buffer.
     * Unity response at DC and Nyquist leaves the bottom and air intact.
     */
    private class PresenceCut(sampleRate: Int, gainDb: Double = -3.0, q: Double = 0.85) {
        private val a = Math.pow(10.0, gainDb / 40.0)
        private val w = 2.0 * PI * 3200.0.coerceAtMost(sampleRate * 0.4) / sampleRate
        private val alpha = sin(w) / (2.0 * q)
        private val norm = 1.0 / (1.0 + alpha / a)
        private val b0 = ((1.0 + alpha * a) * norm).toFloat()
        private val b1 = (-2.0 * cos(w) * norm).toFloat()
        private val b2 = ((1.0 - alpha * a) * norm).toFloat()
        private val a1 = b1
        private val a2 = ((1.0 - alpha / a) * norm).toFloat()
        private var z1 = 0f
        private var z2 = 0f
        fun process(input: Float): Float {
            val y = b0 * input + z1
            z1 = b1 * input - a1 * y + z2
            z2 = b2 * input - a2 * y
            return y
        }
        fun clear() { z1 = 0f; z2 = 0f }
    }

    internal class LinkwitzRileySplit(sampleRate: Int, cutoffHz: Float) {
        private val low1 = Biquad(sampleRate, cutoffHz, false)
        private val low2 = Biquad(sampleRate, cutoffHz, false)
        private val high1 = Biquad(sampleRate, cutoffHz, true)
        private val high2 = Biquad(sampleRate, cutoffHz, true)

        fun processLow(input: Float): Float = low2.process(low1.process(input))
        fun processHigh(input: Float): Float = high2.process(high1.process(input))
        fun clear() {
            low1.clear(); low2.clear(); high1.clear(); high2.clear()
        }
    }

    private class DelayLine(delay: Int) {
        private val data = FloatArray(delay.coerceAtLeast(1))
        private var index = 0
        var damped = 0f
            private set

        fun read(damping: Float): Float {
            val delayed = data[index]
            damped = delayed * (1f - damping) + damped * damping
            return damped
        }

        fun write(value: Float) {
            data[index] = value
            index++
            if (index == data.size) index = 0
        }

        fun clear() {
            data.fill(0f)
            index = 0
            damped = 0f
        }
    }

    // Incommensurate delay lengths reduce obvious periodic ringing.
    // Longer incommensurate delays disperse the tail and reduce the
    // beat-like, metallic comb pattern.
    private val delayTimes = floatArrayOf(
        0.0531f, 0.0617f, 0.0709f, 0.0823f,
        0.0957f, 0.1091f, 0.1237f, 0.1391f
    )
    private val lines = delayTimes.map { DelayLine((sampleRate * it).toInt()) }.toTypedArray()
    private val inputDiffusers = arrayOf(
        AllPass((sampleRate * 0.0037f).toInt(), 0.62f),
        AllPass((sampleRate * 0.0053f).toInt(), 0.62f),
        AllPass((sampleRate * 0.0079f).toInt(), 0.62f),
        AllPass((sampleRate * 0.0113f).toInt(), 0.62f)
    )
    private val outputDiffusers = arrayOf(
        AllPass((sampleRate * 0.0041f).toInt(), 0.66f),
        AllPass((sampleRate * 0.0067f).toInt(), 0.66f),
        AllPass((sampleRate * 0.0097f).toInt(), 0.66f),
        AllPass((sampleRate * 0.0131f).toInt(), 0.66f),
        AllPass((sampleRate * 0.0173f).toInt(), 0.66f),
        AllPass((sampleRate * 0.0217f).toInt(), 0.66f),
        AllPass((sampleRate * 0.0263f).toInt(), 0.66f)
    )

    // Use independent injection and pickup codes with full Hadamard spectra.
    // The previous codes each had four zero Walsh components, leaving half of
    // the FDN modes unexcited or unheard. These codes couple to and pick up all
    // eight modes, reducing modal holes that can make the tail pulse on hits.
    private val inputPattern = intArrayOf(1, 1, -1, 1, -1, -1, 1, -1)
    private val outputPattern = intArrayOf(1, -1, -1, 1, 1, -1, 1, -1)
    private val matrix = FloatArray(8)
    private var hpX = 0f
    private var hpY = 0f
    private var hp2X = 0f
    private var hp2Y = 0f
    private var lpY = 0f
    // Restore the proven independent return envelopes from Build 907.
    // Delay/Echo peaks must never duck the Reverb return.
    private var reverbLimiter = 1f
    private var delayLimiter = 1f
    // Optional read-only trace of the existing audible scheduler. No change
    // to the normal delay coordinates, smoothing, feedback or output.
    internal var diagnosticTapTrace: RawTapTrace? = null
    private var observingAudio = false
    private var limiterTestMode = 0
    private var limiterTestPad = 1f
    private var limiterTestBypass = 0f
    internal var observedSafetySamples = 0
        private set
    internal fun setLimiterTestMode(mode: Int) { limiterTestMode = mode.coerceIn(0,2) }
    internal var observedMinGain = 1f
        private set
    internal var observedLimited = 0
        private set
    internal var observedPrePeak = 0f
        private set
    internal var observedRegenPeak = 0f
        private set
    internal fun beginAudioCheck(enabled: Boolean) {
        observingAudio = enabled
        if (enabled) {
            observedMinGain = 1f; observedLimited = 0
            observedPrePeak = 0f; observedRegenPeak = 0f; observedSafetySamples = 0
        }
    }
    // Do not release peak attenuation between successive waveform crests.
    // The old fast release caused gain modulation of loud regenerated tails.
    private var delayPeakHoldRemaining = 0
    private val delayPeakHoldSamples = (sampleRate * 0.035f).toInt().coerceAtLeast(1)
    private val delayPeakRelease = (1.0 - exp(-1.0 / (sampleRate * 0.18))).toFloat()
    private var smoothedSend = 0f
    private val reverbPreDelayBuffer = FloatArray(sampleRate * 2)
    private var reverbPreDelayWriteIndex = 0
    private var smoothedReverbPreDelaySamples = 0f
    private var smoothedReverbFilterHz = 14000f
    // The FILTER control also damps the recirculating FDN tail, not just its input.
    // This one-pole coefficient maps the selected cutoff to a stable feedback low-pass.
    private var smoothedReverbDamping = exp((-2.0 * PI * 14000.0 / sampleRate).toFloat())
    // A separate, low-feedback quarter-note echo return. The reverb network
    // above is left unchanged so a zero delay setting is bit-for-bit equivalent.
    // Preserve original send history independently of regeneration. A new
    // division must never regenerate echoes made under the previous interval.
    private val delayBuffer = FloatArray(sampleRate * 34)
    // Keep both original-send voicings warm. Switching to or from DUB can
    // immediately read the correct send history, even on a 16-beat tap.
    private val dubDirectBuffer = FloatArray(delayBuffer.size)
    private val delayRegeneration = FloatArray(delayBuffer.size)
    private val delayRegenerationEpoch = IntArray(delayBuffer.size)
    private var feedbackEpoch = 1
    private var previousFeedbackEpoch = 1
    // High-feedback spectral damping belongs only to regenerated audio.
    // The original send and the first echo retain their established voicing.
    private var regenerationLowState = 0f
    // Additional non-resonant attenuation inside regeneration only.
    private val feedbackPresenceCut = PresenceCut(sampleRate, -5.0, 1.15)
    private var delayWriteIndex = 0

    private fun beginFeedbackEpoch() {
        previousFeedbackEpoch = feedbackEpoch
        if (feedbackEpoch == Int.MAX_VALUE) {
            delayRegenerationEpoch.fill(0)
            feedbackEpoch = 1
            previousFeedbackEpoch = 1
        } else feedbackEpoch++
        delayFeedbackToneState = 0f
        dubHighPassX = 0f
        dubHighPassY = 0f
        dubFeedbackSoftY = 0f
        regenerationLowState = 0f
        feedbackPresenceCut.clear()
    }
    // FX phase trim is applied to the incoming send before it enters the
    // feedback loop. The feedback tap itself keeps its exact beat period.
    // Signed trim is applied to the audible delay tap, not as a pre-delay.
    @Volatile private var smoothedFxPhaseOffsetSamples = 0f
    private var smoothedDelayMix = 0f

    /** Actual smoothed FX send delay, in milliseconds, as applied by the audio thread. */
    fun getFxPhaseDelayMs(): Float = smoothedFxPhaseOffsetSamples * 1000f / sampleRate
    // Beat-division changes use a short dual-tap crossfade. This avoids
    // abruptly moving the read head through the circular buffer (zipper/click noise).
    private var delayTransitionFromSamples = sampleRate * 0.5f
    private var delayTransitionToSamples = sampleRate * 0.5f
    private var delayTransitionPosition = 0
    // A long-beat correction can exceed half a cycle. During a handoff
    // keep the previous audible tap fixed rather than applying the new
    // correction to the old, possibly much shorter, read head.
    private var fixedPhaseHandoff = false
    private var previousHandoffPhaseSamples = 0f
    private var activeDelayDivision = -1
    // Keep the handoff shorter than the shortest 1/16-beat delay; a 120 ms
    // transition smeared the subdivisions and could mask the selected rhythm.
    private var delayTransitionLength = (sampleRate * 0.012f).toInt().coerceAtLeast(1)
    // Division changes use a very short 12 ms handoff. The previous delay
    // history remains available, so changing a long beat never creates a silent
    // wait for the full new beat interval.
    private var delayDivisionSwitch = false
    private var delayToneState = 0f
    private val delayPresenceCut = PresenceCut(sampleRate)
    private var delayFeedbackToneState = 0f
    // Keep different delay lengths out of the same regeneration sample.
    // The audible output keeps its existing complementary crossfade.
    private fun singleFeedbackTap(old: Float, fresh: Float, blend: Float): Float {
        val gain = abs(2f * blend - 1f)
        val eased = gain * gain * (3f - 2f * gain)
        return (if (blend < 0.5f) old else fresh) * eased
    }
    // Dub shares the single beat-locked read head. Its identity comes from
    // progressively colored feedback, not parallel time-offset taps.
    private var activeDelayMode = -1
    private var previousDelayMode = -1
    private var modeSmoothingRemaining = 0
    private val modeSmoothingSamples = (sampleRate * 0.016f).toInt().coerceAtLeast(1)
    private val modeParameterSmoothing = (1.0 - exp(-1.0 / (sampleRate * 0.004))).toFloat()
    private var dubHighPassX = 0f
    private var dubHighPassY = 0f
    // Additional gentle low-pass in the Dub feedback path removes upper-mid
    // resonant edge on long rhythmic divisions without changing the beat tap.
    private var dubFeedbackSoftY = 0f
    // Dub spectral focus: a separate input high-pass moves from near-full-band
    // toward a mid/high and then high-focused echo as TONE is raised.
    private var dubSendHighPassX = 0f
    private var dubSendHighPassY = 0f
    // Coalesce continuous BPM/TIME/phase adjustments. A delay tap is moved only
    // after the requested time has settled, avoiding repeated 120 ms mute ramps
    // while the user is turning a control or the clock is making small corrections.
    private var delayTargetCandidateSamples = sampleRate * 0.5f
    private var delayTargetStableSamples = 0
    private val delayTargetStabilitySamples = (sampleRate * 0.075f).toInt().coerceAtLeast(1)
    // BPM tracking must scale with the selected delay: a fixed 2 ms deadband
    // hides meaningful tempo corrections on short divisions (especially 1/16 and 1/8).
    // Smooth mode/feedback/tone changes so coefficient jumps cannot excite the loop.
    private var smoothedDelayFeedback = 0f
    private var smoothedDelayInputGain = 0.68f
    private var smoothedDelayToneAlpha = 0f
    private var smoothedDelayFeedbackToneAlpha = 0f
    private var smoothedDelayOutputGain = 1f
    private val delayParameterSmoothing = (1.0 - exp(-1.0 / (sampleRate * 0.03))).toFloat()
    // A clock re-sync must discard repeats created under the previous phase.
    // The request is consumed only by the audio thread, never by the UI thread.
    @Volatile private var delayResetRequested = false
    private val delayResetFadeSamples = (sampleRate * 0.008f).toInt().coerceAtLeast(1)
    private var delayResetFadeOutRemaining = 0
    private var delayResetFadeInRemaining = 0

    fun requestDelayReset() {
        delayResetRequested = true
    }

    private fun readDelayTap(delaySamples: Float, epoch: Int = feedbackEpoch): Float =
        readDelayTap(delaySamples, epoch, activeDelayMode)

    private fun readDelayTap(delaySamples: Float, epoch: Int, mode: Int): Float {
        // Use Double for circular-buffer position math. Float loses sub-sample
        // precision near this 1,632,000-sample buffer boundary and can round a
        // negative wrapped position up to exactly size, causing index == size.
        val size = delayBuffer.size
        var position = (delayWriteIndex.toDouble() - delaySamples.toDouble()) % size.toDouble()
        if (position < 0.0) position += size.toDouble()
        val indexA = position.toInt().coerceIn(0, size - 1)
        val fraction = (position - indexA.toDouble()).toFloat().coerceIn(0f, 1f)
        val indexB = if (indexA >= size - 1) 0 else indexA + 1
        // Original 1174 signal storage: one mixed, bounded delay history.
        // Keep the modern read coordinates, phase correction and transition scheduler.
        if (historicalVoicing1174) {
            // Preserve the exact historical mixed PCM on its original epoch.
            // Other epochs read only the original send, never a previous loop.
            val a = if (!isolateHistoricalMemory || delayRegenerationEpoch[indexA] == epoch)
                delayBuffer[indexA] else dubDirectBuffer[indexA]
            val b = if (!isolateHistoricalMemory || delayRegenerationEpoch[indexB] == epoch)
                delayBuffer[indexB] else dubDirectBuffer[indexB]
            return a + (b - a) * fraction
        }
        val direct = if (mode == 2) dubDirectBuffer else delayBuffer
        val a = direct[indexA] +
            if (delayRegenerationEpoch[indexA] == epoch) delayRegeneration[indexA] else 0f
        val b = direct[indexB] +
            if (delayRegenerationEpoch[indexB] == epoch) delayRegeneration[indexB] else 0f
        return a + (b - a) * fraction
    }

    // Three-band V10-style Beat FX send. Both LR4 crossovers run continuously,
    // even when a band is not selected, so their filter states never go stale.
    // The second split is applied only to the remainder above the LOW crossover:
    // LOW + MID + HIGH therefore reconstruct the original full-band signal.
    private val fxLowMidSplit = LinkwitzRileySplit(sampleRate, 250f)
    private val fxMidHighSplit = LinkwitzRileySplit(sampleRate, 2500f)
    // Fast but click-safe V10-style band switching: ~6 ms time constant.
    // At 48 kHz this reaches ~95% of the new selection in about 18 ms.
    private val fxBandSmoothing = (1.0 - exp(-1.0 / (sampleRate * (if (historicalVoicing1174) 0.035 else 0.006)))).toFloat()
    private var smoothedFxLow = 1f
    private var smoothedFxMid = 1f
    private var smoothedFxHigh = 1f

    // Independent crossover instances for the Reverb spectral selectors.
    private val reverbLowMidSplit = LinkwitzRileySplit(sampleRate, 250f)
    private val reverbMidHighSplit = LinkwitzRileySplit(sampleRate, 2500f)
    private val reverbBandSmoothing = (1.0 - exp(-1.0 / (sampleRate * 0.035))).toFloat()
    private var smoothedReverbLow = 1f
    private var smoothedReverbMid = 1f
    private var smoothedReverbHigh = 1f

    fun clear() {
        lines.forEach { it.clear() }
        inputDiffusers.forEach { it.clear() }
        outputDiffusers.forEach { it.clear() }
        matrix.fill(0f)
        hpX = 0f
        hpY = 0f
        hp2X = 0f
        hp2Y = 0f
        lpY = 0f
        reverbLimiter = 1f
        delayLimiter = 1f
        delayPeakHoldRemaining = 0
        smoothedSend = 0f
        reverbPreDelayBuffer.fill(0f)
        reverbPreDelayWriteIndex = 0
        smoothedReverbPreDelaySamples = 0f
        smoothedReverbFilterHz = 14000f
        smoothedReverbDamping = exp((-2.0 * PI * 14000.0 / sampleRate).toFloat())
        delayBuffer.fill(0f)
        dubDirectBuffer.fill(0f)
        beginFeedbackEpoch()
        previousFeedbackEpoch = feedbackEpoch
        delayWriteIndex = 0
        delayResetRequested = false
        delayResetFadeOutRemaining = 0
        delayResetFadeInRemaining = 0
        smoothedFxPhaseOffsetSamples = 0f
        smoothedDelayMix = 0f
        delayTransitionFromSamples = sampleRate * 0.5f
        delayTransitionToSamples = sampleRate * 0.5f
        delayTransitionPosition = 0
        fixedPhaseHandoff = false
        previousHandoffPhaseSamples = 0f
        activeDelayDivision = -1
        delayDivisionSwitch = false
        delayToneState = 0f
        delayPresenceCut.clear()
        delayFeedbackToneState = 0f
        activeDelayMode = -1
        previousDelayMode = -1
        modeSmoothingRemaining = 0
        dubHighPassX = 0f
        dubHighPassY = 0f
        dubFeedbackSoftY = 0f
        dubSendHighPassX = 0f
        dubSendHighPassY = 0f
        delayTargetCandidateSamples = sampleRate * 0.5f
        delayTargetStableSamples = 0
        smoothedDelayFeedback = 0f
        smoothedDelayInputGain = 0.68f
        smoothedDelayToneAlpha = 0f
        smoothedDelayFeedbackToneAlpha = 0f
        smoothedDelayOutputGain = 1f
        sendTone.clear()
        fxLowMidSplit.clear()
        fxMidHighSplit.clear()
        smoothedFxLow = 1f
        smoothedFxMid = 1f
        smoothedFxHigh = 1f
        reverbLowMidSplit.clear()
        reverbMidHighSplit.clear()
        smoothedReverbLow = 1f
        smoothedReverbMid = 1f
        smoothedReverbHigh = 1f
    }

    // Normalized 8-point Hadamard transform: an energy-preserving feedback matrix.
    private fun hadamard(v: FloatArray) {
        var step = 1
        while (step < 8) {
            var base = 0
            while (base < 8) {
                for (j in 0 until step) {
                    val a = v[base + j]
                    val b = v[base + j + step]
                    v[base + j] = a + b
                    v[base + j + step] = a - b
                }
                base += step * 2
            }
            step *= 2
        }
        val norm = 0.35355339f
        for (i in 0 until 8) v[i] *= norm
    }

    fun process(
        input: ShortArray,
        output: ShortArray,
        count: Int,
        mixPercent: Int,
        roomSize: Int,
        hpHz: Int,
        lpHz: Int,
        freeze: Boolean,
        inputEnabled: Boolean,
        fadeMs: Int,
        delayMixPercent: Int = 0,
        delayBpm: Float = 120f,
        delayEnabled: Boolean = false,
        delayFadeMs: Int = 1400,
        delayDivision: Int = 2,
        delayManualTimeMs: Float = 500f,
        delayManualMode: Boolean = false,
        delayMode: Int = 2,
        delayFeedbackPercent: Int = 0,
        delayTonePercent: Int = 50,
        fxLowEnabled: Boolean = false,
        fxMidEnabled: Boolean = false,
        fxHighEnabled: Boolean = false,
        reverbLowEnabled: Boolean = true,
        reverbMidEnabled: Boolean = true,
        reverbHighEnabled: Boolean = true,
        reverbFeedbackPercent: Int = 50,
        reverbDecayPercent: Int = 50,
        reverbColorPercent: Int = 50,
        delaySyncOffsetMs: Float = 0f,
        fxPhaseOffsetMs: Float = 0f,
        reverbBeatPercent: Int = 50
    ) {
        if (delayResetRequested) {
            delayResetRequested = false
            delayResetFadeOutRemaining = delayResetFadeSamples
            delayResetFadeInRemaining = 0
        }
        // Build 861: SEND controls the signal entering the FDN; closing SEND leaves the existing tail audible.
        val sendTarget = if (inputEnabled) (mixPercent.coerceIn(0, 100) / 100f) else 0f
        val delayTarget = if (delayEnabled) delayMixPercent.coerceIn(0, 100) / 100f * 1.36f else 0f
        val beatFraction = floatArrayOf(1f / 16f, 1f / 8f, 1f / 4f, 1f / 2f, 3f / 4f, 1f, 2f, 4f, 8f, 16f)[delayDivision.coerceIn(0, 9)]
        // Three deliberately contrasting Beat FX voicings. The beat division
        // and clock remain shared, while feedback, spectral character and return
        // level make each mode audibly distinct.
        val requestedMode = delayMode.coerceIn(0, 2)
        // A mode change is a live handoff, not a destructive RST.
        // Keep the latest request queued while a click-safe handoff finishes.
        if (activeDelayMode == -1) {
            activeDelayMode = requestedMode
            previousDelayMode = requestedMode
        }
        val mode = if (delayDivisionSwitch) activeDelayMode else requestedMode
        val modeChanged = mode != activeDelayMode
        // FEEDBACK is continuous and independent from TIME. At zero the
        // feedback path is exactly silent: the delay produces one repeat only.
        // Each voicing has its own monotonic response and a bounded maximum,
        // with extra headroom at the upper end for a clearly audible adjustment.
        // FEEDBACK starts at true zero. SHORT uses a gentler early response
        // so small knob movements are useful, while retaining its restrained cap.
        val feedbackControl = delayFeedbackPercent.coerceIn(0, 90) / 90f
        val modeFeedback = if (historicalVoicing1174) when (mode) {
            0 -> 0f
            1 -> (0.42f + feedbackControl * 0.25f).coerceIn(0.42f, 0.67f)
            else -> (0.28f + feedbackControl * 0.48f).coerceIn(0.28f, 0.76f)
        } else when (mode) {
            // SHORT: restrained regeneration with a more usable lower half of the dial.
            0 -> (0.20f * Math.pow(feedbackControl.toDouble(), 1.35).toFloat())
                .coerceIn(0f, 0.20f)
            // LONG: clean, sustained repeats with a controlled, nearly linear
            // FEEDBACK sweep. Its higher ceiling gives it the longest repeat train.
            1 -> (0.90f * Math.pow(feedbackControl.toDouble(), 1.05).toFloat())
                .coerceIn(0f, 0.90f)
            // DUB: RMX-1000-style continuous adaptation of MILD / DEFAULT / WILD.
            // The three regions remain smooth so the FEEDBACK control never jumps.
            else -> when {
                feedbackControl < (1f / 3f) ->
                    (0.32f * Math.pow((feedbackControl * 3f).toDouble(), 1.05).toFloat())
                feedbackControl < (2f / 3f) ->
                    (0.32f + 0.34f * ((feedbackControl - 1f / 3f) * 3f))
                else ->
                    (0.66f + 0.20f * ((feedbackControl - 2f / 3f) * 3f))
            }.coerceIn(0f, 0.86f)
        }
        // Preserve the original effect-specific voicing at its midpoint,
        // including every feedback coefficient. TONE now acts on the return only.
        if (sendToneV10) sendTone.prepare(delayTonePercent)
        val tone = if (sendToneV10) 0.5f else delayTonePercent.coerceIn(0, 100) / 100f
        // Perceptual TONE travel: gentle at the beginning and end, with the
        // strongest spectral movement through the middle of the knob.
        // Smoothstep keeps the response continuous (including at both limits).
        val toneResponse = tone * tone * (3f - 2f * tone)
        // Shared nominal injection and output calibration across all voicings.
        // Feedback and spectrum define their character, not compensating boosts.
        val delayInputGain = if (historicalVoicing1174) 0.68f else 0.70f
        val delayToneHz = if (historicalVoicing1174) when (mode) {
            0 -> 14000f + tone * 4000f
            1 -> 6500f + tone * 8000f
            else -> 700f + tone * 6000f
        } else if (restored1404Audio) when (mode) {
            0 -> 15000f + tone * 3000f
            1 -> 8000f + tone * 7500f
            else -> 4200f + tone * 7800f
        } else when (mode) {
            // SHORT remains bright, but has enough cutoff range to make the
            // whole TONE travel clearly useful without changing its midpoint.
            0 -> 12000f + toneResponse * 9000f
            // LONG gets a wider, darker-to-brighter sweep around its old midpoint.
            1 -> 5000f + toneResponse * 13500f
            // DUB: keep the first repeat clear; the RMX-style filter colors
            // the regenerating repeats rather than merely lowering their level.
            else -> 4200f + toneResponse * 7800f
        }
        val targetModeOutputGain = if (historicalVoicing1174 && mode == 1) 1.16f else 1.00f
        val delayToneAlpha = (1f - exp((-2.0 * PI * delayToneHz / sampleRate).toFloat())).coerceIn(0.001f, 1f)
        // DUB TONE adapts the RMX filter-width range: narrow/darker at the
        // bottom of the control, normal through its middle, wide/brighter at top.
        // The first repeat stays more open than the recirculating feedback.
        // Apply the progressive TONE curve only inside the regeneration path.
        // The first audible beat-locked tap keeps Build 1404's exact filter.
        val delayFeedbackToneHz = if (historicalVoicing1174) delayToneHz else if (restored1404Audio) {
            if (mode == 2) 1300f + tone * 6500f else delayToneHz
        } else when (mode) {
            0 -> 15000f + toneResponse * 3000f
            1 -> 8000f + toneResponse * 7500f
            else -> 1300f + toneResponse * 6500f
        }
        // Keep subsonic energy out without sacrificing the LOW band selected
        // by the existing LOW / MID / HIGH Beat FX buttons.
        val dubHighPassHz = 45f + tone * 35f
        val dubHighPassAlpha = exp((-2.0 * PI * dubHighPassHz / sampleRate).toFloat())
        // RMX-style filter pass-width adaptation. The existing three band
        // buttons determine which frequency ranges enter this echo; TONE sets
        // how open the repeated spectrum remains from NARROW to WIDE.
        val dubFeedbackSoftHz = 1200f + tone * 7200f
        val dubFeedbackSoftAlpha = (1f - exp((-2.0 * PI * dubFeedbackSoftHz / sampleRate).toFloat()))
            .coerceIn(0.001f, 1f)
        val dubSendHighPassHz = 45f + tone * 35f
        val dubSendHighPassAlpha = exp((-2.0 * PI * dubSendHighPassHz / sampleRate).toFloat())
        val delayFeedbackToneAlpha = (1f - exp((-2.0 * PI * delayFeedbackToneHz / sampleRate).toFloat()))
            .coerceIn(0.001f, 1f)
        // A broad, non-resonant high shelf in the feedback loop only.
        // TONE still sets the original filters; the added shelf progressively
        // controls upper-mid accumulation without touching the kick or delay time.
        val regenerationShelfHz = 1800f + toneResponse * 2200f
        val regenerationShelfAlpha = (1f - exp((-2.0 * PI * regenerationShelfHz / sampleRate).toFloat()))
            .coerceIn(0.001f, 1f)
        // Phase trim from the clock arrows is applied to the audible delay
        // read head as well as the beat lamps; the transition below crossfades it.
        val beatPeriodMs = 60000f / delayBpm.coerceIn(60f, 180f)
        // Output-latency phase correction is expressed in the selected FX
        // cycle for every division. Wrap to the nearest equivalent phase rather
        // than clamping long subdivisions or leaving short ones uncorrected.
        val fxPhasePeriodMs = if (delayManualMode) delayManualTimeMs.coerceIn(30f, if (mode == 0) 500f else 8000f) else beatPeriodMs * beatFraction
        var divisionSyncOffsetMs = delaySyncOffsetMs % fxPhasePeriodMs
        if (divisionSyncOffsetMs > fxPhasePeriodMs * 0.5f) divisionSyncOffsetMs -= fxPhasePeriodMs
        if (divisionSyncOffsetMs < -fxPhasePeriodMs * 0.5f) divisionSyncOffsetMs += fxPhasePeriodMs
        val requestedDelayMs = if (delayManualMode) {
            // Manual SHORT DELAY is capped at 500 ms. The shared Beat division
            // mode deliberately keeps the complete original 1/16..16 range.
            val manualMaximumMs = if (mode == 0) 500f else 8000f
            delayManualTimeMs.coerceIn(30f, manualMaximumMs)
        } else {
            beatPeriodMs * beatFraction + divisionSyncOffsetMs
        }
        val targetDelaySamples = (sampleRate * requestedDelayMs / 1000f)
            .coerceIn(1f, (delayBuffer.size - 2).toFloat())
        // Keep the jog as a signed time correction. The audible read tap moves
        // earlier/later by this amount; a separate unshifted tap feeds feedback.
        // Keep division handoffs short relative to the selected FX cycle.
        // A fixed 12 ms handoff consumes too much of a 1/16 or 1/8 beat and
        // audibly smears its onset. Update only between handoffs so an active
        // transition never changes duration halfway through.
        if (!delayDivisionSwitch) {
            // Short subdivisions need a tighter handoff: at 1/16, even a
            // 2 ms crossfade occupies a noticeable part of the complete cycle.
            // Keep the smoothstep crossfade, but shorten it only for 1/16 and
            // 1/8; longer divisions retain the established transition curve.
            val handoffFraction = if (delayDivision <= 1) 0.05f else 0.08f
            val minimumHandoffMs = if (delayDivision == 0) 1.0f else 1.25f
            val maximumHandoffMs = if (delayDivision <= 1) 6.0f else 12.0f
            delayTransitionLength = (sampleRate * (fxPhasePeriodMs / 1000f * handoffFraction))
                .coerceIn(sampleRate * minimumHandoffMs / 1000f,
                    sampleRate * maximumHandoffMs / 1000f)
                .toInt().coerceAtLeast(1)
        }
        val causalLongBeat = !delayManualMode && delayDivision >= 5
        val boundedPhaseMs = if (causalLongBeat) {
            fxPhaseOffsetMs.coerceIn(
                1000f / sampleRate - requestedDelayMs,
                (delayBuffer.size - 2) * 1000f / sampleRate - requestedDelayMs
            )
        } else {
            fxPhaseOffsetMs.coerceIn(-fxPhasePeriodMs * 0.5f, fxPhasePeriodMs * 0.5f)
        }
        val targetFxPhaseOffsetSamples = boundedPhaseMs * sampleRate / 1000f
        // During a division handoff, settle the new phase correction within the
        // same crossfade that changes the delay tap. Four smoothing time constants
        // fit inside the handoff, avoiding a second audible phase movement afterward.
        // Outside a handoff, retain division-scaled smoothing for steady operation.
        // The shortest divisions need phase corrections to settle faster:
        // the former 1.5 ms minimum consumed over 7% of a 1/16 cycle at
        // 180 BPM. Use dedicated sub-millisecond response there while keeping
        // the proven smoothing curve for all other divisions.
        val steadyPhaseSmoothingSeconds = when (delayDivision) {
            0 -> 0.00035f
            1 -> 0.00060f
            else -> (fxPhasePeriodMs / 1000f * 0.08f).coerceIn(0.0015f, 0.025f)
        }
        val handoffSeconds = delayTransitionLength.toFloat() / sampleRate
        val fxPhaseSmoothingSeconds = if (delayDivisionSwitch) {
            (handoffSeconds * 0.25f).coerceIn(0.0005f, 0.01f)
        } else {
            steadyPhaseSmoothingSeconds
        }
        val fxPhaseDelaySmoothing =
            (1.0 - exp(-1.0 / (sampleRate * fxPhaseSmoothingSeconds))).toFloat()
        val requestedDivision = delayDivision.coerceIn(0, 9)
        if (requestedDivision != activeDelayDivision || modeChanged) {
            // Beat-division changes are discrete. If another handoff is already
            // running, queue the newest target instead of restarting mid-fade:
            // restarting would jump the gain and create an audible thump.
            if (!delayDivisionSwitch) {
                val progress = (delayTransitionPosition.toFloat() / delayTransitionLength).coerceIn(0f, 1f)
                val currentTap = if (delayTransitionPosition < delayTransitionLength) {
                    val eased = progress * progress * (3f - 2f * progress)
                    delayTransitionFromSamples +
                        (delayTransitionToSamples - delayTransitionFromSamples) * eased
                } else {
                    delayTransitionToSamples
                }
                delayTransitionFromSamples = currentTap
                delayTransitionToSamples = targetDelaySamples
                delayTransitionPosition = 0
                // Keep the old regenerated tail ONLY on the fading old tap.
                // New feedback is generated solely from this division's history.
                beginFeedbackEpoch()
                previousDelayMode = activeDelayMode
                activeDelayMode = mode
                if (modeChanged) modeSmoothingRemaining = modeSmoothingSamples
                fixedPhaseHandoff = causalLongBeat || activeDelayDivision >= 5
                if (fixedPhaseHandoff) {
                    previousHandoffPhaseSamples = smoothedFxPhaseOffsetSamples
                    smoothedFxPhaseOffsetSamples = targetFxPhaseOffsetSamples
                }
                delayDivisionSwitch = true
                // Do not acknowledge a queued division before its tap is installed.
                activeDelayDivision = requestedDivision
                delayTargetCandidateSamples = targetDelaySamples
                delayTargetStableSamples = 0
            }
        } else {
            // Do not restart the fade for every small BPM/TIME update. Wait until
            // the target has been stable for 75 ms, then perform one clean handoff.
            val targetJitterSamples = (targetDelaySamples * 0.002f).coerceAtLeast(sampleRate * 0.0005f)
            if (abs(targetDelaySamples - delayTargetCandidateSamples) > targetJitterSamples) {
                delayTargetCandidateSamples = targetDelaySamples
                delayTargetStableSamples = 0
            } else {
                delayTargetStableSamples =
                    (delayTargetStableSamples + count).coerceAtMost(delayTargetStabilitySamples)
            }
            val intervalChanged = delayTargetStableSamples >= delayTargetStabilitySamples &&
                abs(targetDelaySamples - delayTransitionToSamples) > targetJitterSamples
            // Long-beat phase changes use two stationary audible taps as well.
            // Never slew a read pointer through recorded music.
            val longPhaseChanged = causalLongBeat &&
                abs(targetFxPhaseOffsetSamples - smoothedFxPhaseOffsetSamples) >= 4f
            if (!delayDivisionSwitch && (intervalChanged || longPhaseChanged)) {
                delayTransitionFromSamples = delayTransitionToSamples
                // A tempo/phase adjustment within one division is not a new
                // feedback session. Both taps may use the same history.
                previousFeedbackEpoch = feedbackEpoch
                previousDelayMode = activeDelayMode
                // A phase-only correction must not bypass the tempo debounce.
                delayTransitionToSamples = if (intervalChanged) targetDelaySamples else delayTransitionFromSamples
                delayTransitionPosition = 0
                fixedPhaseHandoff = causalLongBeat
                if (fixedPhaseHandoff) {
                    previousHandoffPhaseSamples = smoothedFxPhaseOffsetSamples
                    smoothedFxPhaseOffsetSamples = targetFxPhaseOffsetSamples
                }
                delayDivisionSwitch = true
                delayTargetStableSamples = 0
            }
        }

        val delayFadeSeconds = delayFadeMs.coerceIn(300, 6000) / 1000f
        // Build 861 send response: fast DJ-style 12 ms smoothing, independent of the tail.
        val sendSmoothing = (1.0 - exp(-1.0 / (sampleRate * 0.012))).toFloat().coerceIn(0.000001f, 1f)
        val delayMixSmoothing = (1.0 - exp(-3.0 / (sampleRate * delayFadeSeconds))).toFloat().coerceIn(0.000001f, 1f)
        // Build 861 T3 voicing: TONE sets the input high-pass and feedback-loop high-cut.
        val reverbTone = reverbColorPercent.coerceIn(0, 100) / 100f
        val hp = 320f + reverbTone * 360f
        val requestedLp = 8500f + reverbTone * 9500f
        val filterSmoothing = (1.0 - exp(-1.0 / (sampleRate * 0.025))).toFloat()
        // Fixed 8 ms pre-delay: the T3 reverb runs independently of the Delay/Echo BPM clock.
        val targetPreDelaySamples = (sampleRate * 0.008f)
            .coerceIn(1f, (reverbPreDelayBuffer.size - 2).toFloat())
        val preDelaySmoothing = (1.0 - exp(-1.0 / (sampleRate * 0.025))).toFloat()
        val hpA = exp((-2.0 * PI * hp / sampleRate).toFloat())

        // Fixed natural decay while SEND is open; FEEDBACK takes over after SEND closes.
        val feedback = when {
            freeze -> 0.965f
            !inputEnabled -> (0.70f +
                reverbFeedbackPercent.coerceIn(0, 100) / 100f * 0.285f).coerceIn(0.70f, 0.985f)
            else -> (0.78f +
                reverbDecayPercent.coerceIn(0, 100) / 100f * 0.18f).coerceIn(0.78f, 0.96f)
        }
        // FILTER is now a true high-cut inside the feedback loop. A one-pole
        // coefficient of exp(-2*pi*fc/fs) gives progressively darker, less resonant
        // repeats as the cutoff is lowered, while remaining stable at both extremes.
        val targetReverbDamping = exp((-2.0 * PI * requestedLp / sampleRate).toFloat())

        // Move the phase read head together with the dual-tap handoff. The faster
        // handoff-specific smoothing above keeps this movement controlled and lets
        // the new phase settle before the old tap is fully faded out.
        for (i in 0 until count) {
            val source = input[i] / 32768f

            // The new SEND path bypasses all three legacy frequency selectors.
            // Keep historical routing only for explicit comparison tests.
            val x = if (sendToneV10 && !historicalSelectableSend) {
                source
            } else {
                val lowBand = fxLowMidSplit.processLow(source)
                val upperBand = fxLowMidSplit.processHigh(source)
                val midBand = fxMidHighSplit.processLow(upperBand)
                val highBand = fxMidHighSplit.processHigh(upperBand)
                // At least one band is enforced by the UI and startup preference repair.
                // When all three are selected, bypass crossover reconstruction for true full-band unity.
                val allBandsSelected = fxLowEnabled && fxMidEnabled && fxHighEnabled
                val useMidBand = fxMidEnabled
                val lowTarget = if (fxLowEnabled) 1f else 0f
                val midTarget = if (useMidBand) 1f else 0f
                val highTarget = if (fxHighEnabled) 1f else 0f
                smoothedFxLow += (lowTarget - smoothedFxLow) * fxBandSmoothing
                smoothedFxMid += (midTarget - smoothedFxMid) * fxBandSmoothing
                smoothedFxHigh += (highTarget - smoothedFxHigh) * fxBandSmoothing
                if (allBandsSelected) {
                    source
                } else {
                    lowBand * smoothedFxLow +
                        midBand * smoothedFxMid +
                        highBand * smoothedFxHigh
                }
            }

            // Reverb selectors use their own crossover state and untouched PCM.
            // FX LOW/MID/HIGH therefore affect only the Beat FX delay input.
            val reverbLowBand = reverbLowMidSplit.processLow(source)
            val reverbUpperBand = reverbLowMidSplit.processHigh(source)
            val reverbMidBand = reverbMidHighSplit.processLow(reverbUpperBand)
            val reverbHighBand = reverbMidHighSplit.processHigh(reverbUpperBand)
            val allReverbBandsSelected = reverbLowEnabled && reverbMidEnabled && reverbHighEnabled
            smoothedReverbLow += ((if (reverbLowEnabled) 1f else 0f) - smoothedReverbLow) * reverbBandSmoothing
            smoothedReverbMid += ((if (reverbMidEnabled) 1f else 0f) - smoothedReverbMid) * reverbBandSmoothing
            smoothedReverbHigh += ((if (reverbHighEnabled) 1f else 0f) - smoothedReverbHigh) * reverbBandSmoothing
            val reverbInput = if (allReverbBandsSelected) {
                source
            } else {
                reverbLowBand * smoothedReverbLow +
                    reverbMidBand * smoothedReverbMid +
                    reverbHighBand * smoothedReverbHigh
            }

            // The Reverb's own TONE high-pass follows its independent band selection.
            val hpOut1 = hpA * (hpY + reverbInput - hpX)
            hpX = reverbInput
            hpY = hpOut1
            val hpOut2 = hpA * (hp2Y + hpOut1 - hp2X)
            hp2X = hpOut1
            hp2Y = hpOut2
            smoothedReverbFilterHz += (requestedLp - smoothedReverbFilterHz) * filterSmoothing
            smoothedReverbDamping += (targetReverbDamping - smoothedReverbDamping) * filterSmoothing
            val lpA = (1f - exp((-2.0 * PI * smoothedReverbFilterHz / sampleRate).toFloat())).coerceIn(0.001f, 1f)
            lpY += lpA * (hpOut2 - lpY)

            smoothedSend += (sendTarget - smoothedSend) * sendSmoothing
            smoothedReverbPreDelaySamples += (targetPreDelaySamples - smoothedReverbPreDelaySamples) * preDelaySmoothing
            smoothedDelayMix += (delayTarget - smoothedDelayMix) * delayMixSmoothing
            // Fast voicing response only for a discrete mode change. Ordinary
            // FEEDBACK/TONE knob smoothing is still exactly the 1511 curve.
            val voicingSmoothing = if (modeSmoothingRemaining > 0) {
                modeSmoothingRemaining--
                modeParameterSmoothing
            } else delayParameterSmoothing
            smoothedDelayFeedback +=
                (modeFeedback - smoothedDelayFeedback) * voicingSmoothing
            smoothedDelayInputGain +=
                (delayInputGain - smoothedDelayInputGain) * delayParameterSmoothing
            smoothedDelayToneAlpha +=
                (delayToneAlpha - smoothedDelayToneAlpha) * voicingSmoothing
            smoothedDelayFeedbackToneAlpha +=
                (delayFeedbackToneAlpha - smoothedDelayFeedbackToneAlpha) * voicingSmoothing
            smoothedDelayOutputGain +=
                (targetModeOutputGain - smoothedDelayOutputGain) * voicingSmoothing
            val safePreDelayWrite = Math.floorMod(reverbPreDelayWriteIndex, reverbPreDelayBuffer.size)
            reverbPreDelayBuffer[safePreDelayWrite] = if (freeze || !inputEnabled) 0f else lpY * smoothedSend
            var preDelayRead = (safePreDelayWrite.toDouble() - smoothedReverbPreDelaySamples.toDouble()) % reverbPreDelayBuffer.size.toDouble()
            if (preDelayRead < 0.0) preDelayRead += reverbPreDelayBuffer.size.toDouble()
            val preDelayIndex = preDelayRead.toInt().coerceIn(0, reverbPreDelayBuffer.size - 1)
            val preDelayNext = if (preDelayIndex >= reverbPreDelayBuffer.size - 1) 0 else preDelayIndex + 1
            val preDelayFraction = (preDelayRead - preDelayIndex).toFloat().coerceIn(0f,1f)
            val delayedExcitation = reverbPreDelayBuffer[preDelayIndex] +
                (reverbPreDelayBuffer[preDelayNext] - reverbPreDelayBuffer[preDelayIndex]) * preDelayFraction
            reverbPreDelayWriteIndex = if (safePreDelayWrite + 1 >= reverbPreDelayBuffer.size) 0 else safePreDelayWrite + 1
            var excitation = delayedExcitation * 0.56f
            for (diffuser in inputDiffusers) excitation = diffuser.tick(excitation)

            var wet = 0f
            for (n in 0 until 8) {
                val delayed = lines[n].read(smoothedReverbDamping)
                matrix[n] = delayed
                wet += delayed * outputPattern[n]
            }

            // Orthogonal feedback disperses energy across all delay paths instead
            // of returning eight individually recognizable echo trains.
            hadamard(matrix)
            for (n in 0 until 8) {
                lines[n].write(excitation * inputPattern[n] + matrix[n] * feedback)
            }

            wet *= 0.375f
            for (diffuser in outputDiffusers) wet = diffuser.tick(wet)

            // Keep both phase coordinates stationary throughout a long-beat
            // fade. The next block can pick up a newer request after completion.
            if (!causalLongBeat && !fixedPhaseHandoff) {
                smoothedFxPhaseOffsetSamples +=
                    (targetFxPhaseOffsetSamples - smoothedFxPhaseOffsetSamples) * fxPhaseDelaySmoothing
            }
            val phaseOffsetSamples = smoothedFxPhaseOffsetSamples
            val transitionProgress = (delayTransitionPosition.toFloat() / delayTransitionLength).coerceIn(0f, 1f)
            val transitionBlend = transitionProgress * transitionProgress * (3f - 2f * transitionProgress)
            val oldFeedbackTap = readDelayTap(delayTransitionFromSamples, previousFeedbackEpoch, previousDelayMode)
            val newFeedbackTap = readDelayTap(delayTransitionToSamples, feedbackEpoch)
            val oldPhaseSamples = if (fixedPhaseHandoff) previousHandoffPhaseSamples else phaseOffsetSamples
            val oldOutputTap = readDelayTap(
                (delayTransitionFromSamples + oldPhaseSamples).coerceIn(1f, (delayBuffer.size - 2).toFloat()),
                previousFeedbackEpoch, previousDelayMode
            )
            val newOutputTap = readDelayTap(
                (delayTransitionToSamples + phaseOffsetSamples).coerceIn(1f, (delayBuffer.size - 2).toFloat())
            )
            val oldTapGain: Float
            val newTapGain: Float
            // Use an overlapping, complementary crossfade for division changes.
            // The former fade-out-then-fade-in split created a brief zero-gain gap
            // between taps, which could sound like a metallic interruption.
            // Keep the same smooth transition curve used for continuous changes.
            oldTapGain = 1f - transitionBlend
            newTapGain = transitionBlend
            val delayedForFeedback = when {
                previousFeedbackEpoch != feedbackEpoch -> newFeedbackTap
                // Phase-only handoffs have the same loop length. Keep their
                // proven arithmetic and the exact steady-state signal path.
                delayTransitionFromSamples == delayTransitionToSamples ->
                    oldFeedbackTap * oldTapGain + newFeedbackTap * newTapGain
                else -> singleFeedbackTap(oldFeedbackTap, newFeedbackTap, transitionBlend)
            }
            diagnosticTapTrace?.let { trace ->
                trace.old[i] = (delayTransitionFromSamples + oldPhaseSamples).coerceIn(1f, (delayBuffer.size - 2).toFloat())
                trace.next[i] = (delayTransitionToSamples + phaseOffsetSamples).coerceIn(1f, (delayBuffer.size - 2).toFloat())
                trace.blend[i] = newTapGain
            }
            val delayed = oldOutputTap * oldTapGain + newOutputTap * newTapGain
            if (delayTransitionPosition < delayTransitionLength) {
                delayTransitionPosition++
            } else {
                delayTransitionFromSamples = delayTransitionToSamples
                delayDivisionSwitch = false
                fixedPhaseHandoff = false
                previousFeedbackEpoch = feedbackEpoch
                previousDelayMode = activeDelayMode
            }
            // Signed phase trim affects only the audible read tap. Feedback uses
            // the unshifted tap, preserving the exact selected repeat interval.
            delayToneState += smoothedDelayToneAlpha * (delayed - delayToneState)
            delayFeedbackToneState +=
                smoothedDelayFeedbackToneAlpha * (delayedForFeedback - delayFeedbackToneState)

            val safeWriteIndex = Math.floorMod(delayWriteIndex, delayBuffer.size)
            // When Delay is OFF, do not accept new input or feed the feedback
            // loop. The OFF transition requests an 8 ms fade, then clears this
            // history; while OFF the read clock may advance but the buffer is
            // never rewritten or regenerated.
            if (delayEnabled && historicalVoicing1174) {
                // Exact historical 1174 write equation, not split direct/Dub/epoch buffers.
                val direct = x * 0.68f
                delayBuffer[safeWriteIndex] =
                    (direct + delayFeedbackToneState * smoothedDelayFeedback).coerceIn(-0.88f, 0.88f)
                if (isolateHistoricalMemory) {
                    // Reuse existing allocated storage: no extra buffer, copy, or
                    // clear on a live division/mode switch. Exact mixed value retained.
                    dubDirectBuffer[safeWriteIndex] = direct
                    delayRegenerationEpoch[safeWriteIndex] = feedbackEpoch
                }
            } else if (delayEnabled) {
                // Run the existing DUB send high-pass continuously, even
                // in SHORT/LONG. No new filtering on their original send.
                val dubInput = dubSendHighPassAlpha *
                    (dubSendHighPassY + x - dubSendHighPassX)
                dubSendHighPassX = x
                dubSendHighPassY = dubInput
                val feedbackContribution = if (historicalVoicing1174) {
                    // Historical single low-pass loop; retain modern buffer epochs, taps and timing.
                    delayFeedbackToneState * smoothedDelayFeedback
                } else if (mode == 2) {
                    // One beat-locked tap only. Dub's voice is created by
                    // the colored feedback path, never by parallel delay heads.
                    val dubHighPassed = dubHighPassAlpha *
                        (dubHighPassY + delayFeedbackToneState - dubHighPassX)
                    dubHighPassX = delayFeedbackToneState
                    dubHighPassY = dubHighPassed
                    // Keep the feedback linear: nonlinear rounding can add
                    // upper harmonics that become metallic on long 8/16 divisions.
                    // A second gentle low-pass softens the regeneration instead.
                    dubFeedbackSoftY += dubFeedbackSoftAlpha * (dubHighPassed - dubFeedbackSoftY)
                    dubFeedbackSoftY * smoothedDelayFeedback
                } else {
                    delayFeedbackToneState * smoothedDelayFeedback
                }
                // Keep headroom in floating point instead of hard-clipping each
                // feedback write; the return limiter remains the final safety boundary.
                // Use the already smoothed loop gain so FEEDBACK movement
                // cannot step the spectral coefficient. SHORT remains unchanged.
                regenerationLowState += regenerationShelfAlpha *
                    (feedbackContribution - regenerationLowState)
                val dampingAmount = if (mode == 0) 0f else {
                    val loopFraction = smoothedDelayFeedback / (if (mode == 1) 0.90f else 0.86f)
                    ((loopFraction - 0.35f) / 0.65f).coerceIn(0f, 1f) * 0.50f
                }
                val cleanRegeneration = feedbackContribution -
                    dampingAmount * (feedbackContribution - regenerationLowState)
                // Warm the fixed filter even at low feedback. Use the existing
                // smoothed loop coefficient to avoid abrupt spectral changes.
                // No modification of the original send, delay taps, or timing.
                val filteredRegeneration = feedbackPresenceCut.process(cleanRegeneration)
                val presenceBlend = if (mode == 0) 0f else {
                    val loopFraction = smoothedDelayFeedback / (if (mode == 1) 0.90f else 0.86f)
                    val amount = ((loopFraction - 0.35f) / 0.65f).coerceIn(0f, 1f)
                    amount * amount * (3f - 2f * amount)
                }
                delayBuffer[safeWriteIndex] = x * smoothedDelayInputGain
                dubDirectBuffer[safeWriteIndex] = (if (historicalVoicing1174) x else dubInput) * smoothedDelayInputGain
                // Restore the pre-cleanup 1504 regeneration path. The historical
                // spectral shaping remains available only for explicit A/B tests.
                delayRegeneration[safeWriteIndex] = if (legacySpectralCleanup) {
                    cleanRegeneration + presenceBlend * (filteredRegeneration - cleanRegeneration)
                } else if (restored1404Audio) feedbackContribution else if (restored1506Audio) cleanRegeneration else feedbackContribution
                delayRegenerationEpoch[safeWriteIndex] = feedbackEpoch
                if (observingAudio) observedRegenPeak = maxOf(observedRegenPeak, abs(delayRegeneration[safeWriteIndex]))
            } else {
                // Inactive positions must not expose stale samples after wrap.
                delayBuffer[safeWriteIndex] = 0f
                dubDirectBuffer[safeWriteIndex] = 0f
                delayRegenerationEpoch[safeWriteIndex] = 0
            }
            delayWriteIndex = if (safeWriteIndex + 1 >= delayBuffer.size) 0 else safeWriteIndex + 1
            // Effect switches use the existing smoothed send levels as a short
            // output fade. A hard gate here creates an abrupt waveform discontinuity
            // exactly when the user toggles an effect.
            var delayResetGain = 1f
            if (delayResetFadeOutRemaining > 0) {
                delayResetGain = delayResetFadeOutRemaining.toFloat() / delayResetFadeSamples
                delayResetFadeOutRemaining--
                if (delayResetFadeOutRemaining == 0) {
                    // Flush both the feedback echo and its phase-history buffer
                    // at silence. Reverb state and the selected FX settings stay intact.
                    delayBuffer.fill(0f)
                    dubDirectBuffer.fill(0f)
                    beginFeedbackEpoch()
                    previousFeedbackEpoch = feedbackEpoch
                    previousDelayMode = activeDelayMode
                    modeSmoothingRemaining = 0
                    delayWriteIndex = 0
                    delayToneState = 0f
                    sendTone.clear()
                    delayPresenceCut.clear()
                    delayFeedbackToneState = 0f
                    dubHighPassX = 0f
                    dubHighPassY = 0f
                    dubFeedbackSoftY = 0f
                    dubSendHighPassX = 0f
                    dubSendHighPassY = 0f
                    // Snap the signed trim at silence so no previous clock phase
                    // can survive RST/SKIP and reappear after the fade.
                    smoothedFxPhaseOffsetSamples = targetFxPhaseOffsetSamples
                    delayTransitionFromSamples = targetDelaySamples
                    delayTransitionToSamples = targetDelaySamples
                    delayTransitionPosition = delayTransitionLength
                    delayDivisionSwitch = false
                    fixedPhaseHandoff = false
                    activeDelayDivision = requestedDivision
                    delayTargetCandidateSamples = targetDelaySamples
                    delayTargetStableSamples = 0
                    delayResetFadeInRemaining = delayResetFadeSamples
                }
            } else if (delayResetFadeInRemaining > 0) {
                delayResetGain = 1f - delayResetFadeInRemaining.toFloat() / delayResetFadeSamples
                delayResetFadeInRemaining--
            }
            // Build 861 return gain restores the original strong, full-bodied wet level.
            val reverbReturn = wet * 1.55f
            // All three voicings use the same beat-locked output tap and
            // nominal return calibration. Dub's filtered regeneration supplies
            // its character without summed offset taps or output gain boosts.
            val legacyDelayTone = delayPresenceCut.process(delayToneState)
            val baseDelayTone = if (legacySpectralCleanup) legacyDelayTone else delayToneState
            val cleanDelayTone = if (sendToneV10) sendTone.tick(baseDelayTone) else baseDelayTone
            // Recover 1 dB of wet-return level lost in the earlier cleanup.
            // Outside the loop: feedback decay, delay time and clock are unchanged.
            // The existing 0.85 peak limiter still owns the output ceiling.
            val delayReturn = cleanDelayTone * smoothedDelayMix * 1.28f *
                smoothedDelayOutputGain * delayResetGain * (if (historicalVoicing1174 || restored1506Audio) 1f else 1.1220185f)

            // Restore Build 907's proven independent return limiters.
            // Each limiter responds only to its own effect; Delay peaks cannot duck Reverb.
            val reverbMagnitude = abs(reverbReturn)
            val reverbTarget = if (reverbMagnitude > 0.90f) 0.90f / reverbMagnitude else 1f
            reverbLimiter = if (reverbTarget < reverbLimiter) reverbTarget
                else reverbLimiter + (1f - reverbLimiter) * 0.002f

            val delayMagnitude = abs(delayReturn)
            // Independent, peak-held gain control for the delay return.
            // Retain original gain below the ceiling, with no delay-line
            // modulation, no change to the regeneration coefficient and no
            // additional audio latency. Use headroom below the final clamp
            // so loud repeats do not repeatedly hit the hard boundary.
            if (sendToneV10 || restored1404Audio) {
                // Build 1404/1501 return limiter: exact original threshold and recovery.
                // Keep 1523 return calibration, feedback, delay taps and SEND TONE.
                val delayTargetGain = if (delayMagnitude > 0.90f) 0.90f / delayMagnitude else 1f
                delayLimiter = if (delayTargetGain < delayLimiter) delayTargetGain
                    else delayLimiter + (1f - delayLimiter) * 0.002f
            } else {
                // Historical path retained for earlier comparison tests.
                val delayCeiling = 0.85f
                val delayTargetGain = if (delayMagnitude > delayCeiling) delayCeiling / delayMagnitude else 1f
                if (delayTargetGain < delayLimiter) {
                    delayLimiter = delayTargetGain
                    delayPeakHoldRemaining = delayPeakHoldSamples
                } else if (delayPeakHoldRemaining > 0) {
                    delayPeakHoldRemaining--
                } else {
                    delayLimiter = minOf(delayTargetGain,
                        delayLimiter + (1f - delayLimiter) * delayPeakRelease)
                }
            }

            // A and B have identical fixed -8 dB attenuation, outside the feedback
            // loop. The original limiter state continues to run in every mode.
            // B bypasses its gain only, with an emergency peak ceiling.
            val padTarget = if (limiterTestMode == 0) 1f else 0.39810717f
            val bypassTarget = if (limiterTestMode == 2) 1f else 0f
            val step = 100f / sampleRate
            if (limiterTestPad != padTarget) {
                limiterTestPad += (padTarget-limiterTestPad).coerceIn(-step,step)
                if (abs(limiterTestPad-padTarget)<1e-6f) limiterTestPad=padTarget
            }
            if (limiterTestBypass != bypassTarget) {
                limiterTestBypass += (bypassTarget-limiterTestBypass).coerceIn(-step,step)
                if (abs(limiterTestBypass-bypassTarget)<1e-6f) limiterTestBypass=bypassTarget
            }
            val diagnosticActive = limiterTestPad != 1f || limiterTestBypass != 0f
            val appliedGain = if (limiterTestBypass == 0f) delayLimiter
                else if (limiterTestBypass == 1f) 1f
                else delayLimiter + (1f-delayLimiter)*limiterTestBypass
            val testReturn = if (diagnosticActive) delayReturn * appliedGain * limiterTestPad
                else delayReturn * delayLimiter
            val emergency = diagnosticActive && abs(testReturn)>0.85f
            val protectedReturn = if (emergency) testReturn.coerceIn(-0.85f,0.85f) else testReturn
            if (observingAudio) {
                observedMinGain = minOf(observedMinGain, appliedGain)
                if (appliedGain < 0.99f) observedLimited++
                observedPrePeak = maxOf(observedPrePeak, delayMagnitude)
                if (emergency) observedSafetySamples++
            }
            // Same final headroom boundary as Build 907.
            val safe = (reverbReturn * reverbLimiter + protectedReturn)
                .coerceIn(-0.90f, 0.90f)
            output[i] = (safe * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
    }
}

/** Per-frame coordinates from the real production phase scheduler. */
internal class RawTapTrace(frames:Int) {
    val old=FloatArray(frames)
    val next=FloatArray(frames)
    val blend=FloatArray(frames)
    var lastTap=0f
    fun handoffs(count:Int):Int {
        var n=0
        for(i in 0 until count) if(blend[i]>0f && blend[i]<1f && old[i]!=next[i]) n++
        return n
    }
}
