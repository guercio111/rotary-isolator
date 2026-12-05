package com.example.rotaryisolator
import java.util.concurrent.atomic.AtomicBoolean

// Shared control snapshot, independent 1524 channels, synchronized reset.
internal class StereoFxProcessor(sampleRate: Int, private val blockFrames: Int = 1024, historicalSelectableSend: Boolean = false, historicalVoicing1174: Boolean = false, isolateHistoricalMemory: Boolean = false, restored1506Audio: Boolean = false) {
    private val left = SchroederReverb(sampleRate, sendToneV10 = !restored1506Audio, historicalSelectableSend = historicalSelectableSend, historicalVoicing1174 = historicalVoicing1174, isolateHistoricalMemory = isolateHistoricalMemory, restored1506Audio = restored1506Audio)
    private val right = SchroederReverb(sampleRate, sendToneV10 = !restored1506Audio, historicalSelectableSend = historicalSelectableSend, historicalVoicing1174 = historicalVoicing1174, isolateHistoricalMemory = isolateHistoricalMemory, restored1506Audio = restored1506Audio)
    private val reset = AtomicBoolean(false)
    private val l = ShortArray(blockFrames)
    private val r = ShortArray(blockFrames)
    private val wl = ShortArray(blockFrames)
    private val wr = ShortArray(blockFrames)
    fun requestDelayReset() { reset.set(true) }
    fun setLimiterTestMode(mode: Int) { left.setLimiterTestMode(mode); right.setLimiterTestMode(mode) }
    fun observedSafetyFraction(count: Int) = (left.observedSafetySamples + right.observedSafetySamples) / (2f * count.coerceAtLeast(1))
    fun beginAudioCheck(enabled: Boolean) { left.beginAudioCheck(enabled); right.beginAudioCheck(enabled) }
    fun observedMinGain() = minOf(left.observedMinGain, right.observedMinGain)
    fun observedFraction(count: Int) = (left.observedLimited + right.observedLimited) / (2f * count.coerceAtLeast(1))
    fun observedPrePeak() = maxOf(left.observedPrePeak, right.observedPrePeak)
    fun observedRegenPeak() = maxOf(left.observedRegenPeak, right.observedRegenPeak)
    fun getFxPhaseDelayMs(): Float = left.getFxPhaseDelayMs()
    companion object {
        fun frames(shortCount: Int): Int {
            require(shortCount >= 0 && shortCount % 2 == 0)
            return shortCount / 2
        }
        fun downmix(input: ShortArray, output: ShortArray, count: Int) {
            require(count in 0..output.size && count * 2 <= input.size)
            for (i in 0 until count)
                output[i] = ((input[2*i].toInt() + input[2*i+1].toInt()) / 2).toShort()
        }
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
        require(count in 0..blockFrames && count*2 <= input.size && count*2 <= output.size)
        if (reset.getAndSet(false)) { left.requestDelayReset(); right.requestDelayReset() }
        for (i in 0 until count) { l[i] = input[2*i]; r[i] = input[2*i+1] }
        left.process(l, wl, count, mixPercent, roomSize, hpHz, lpHz, freeze, inputEnabled, fadeMs, delayMixPercent, delayBpm, delayEnabled, delayFadeMs, delayDivision, delayManualTimeMs, delayManualMode, delayMode, delayFeedbackPercent, delayTonePercent, fxLowEnabled, fxMidEnabled, fxHighEnabled, reverbLowEnabled, reverbMidEnabled, reverbHighEnabled, reverbFeedbackPercent, reverbDecayPercent, reverbColorPercent, delaySyncOffsetMs, fxPhaseOffsetMs, reverbBeatPercent)
        right.process(r, wr, count, mixPercent, roomSize, hpHz, lpHz, freeze, inputEnabled, fadeMs, delayMixPercent, delayBpm, delayEnabled, delayFadeMs, delayDivision, delayManualTimeMs, delayManualMode, delayMode, delayFeedbackPercent, delayTonePercent, fxLowEnabled, fxMidEnabled, fxHighEnabled, reverbLowEnabled, reverbMidEnabled, reverbHighEnabled, reverbFeedbackPercent, reverbDecayPercent, reverbColorPercent, delaySyncOffsetMs, fxPhaseOffsetMs, reverbBeatPercent)
        for (i in 0 until count) { output[2*i] = wl[i]; output[2*i+1] = wr[i] }
    }
}
