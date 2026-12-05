package com.example.rotaryisolator
import java.util.concurrent.atomic.AtomicBoolean

// Shared control snapshot, independent 1524 channels, synchronized reset.
internal class StereoFxProcessor(private val sampleRate: Int, private val blockFrames: Int = 1024, historicalSelectableSend: Boolean = false, historicalVoicing1174: Boolean = false, isolateHistoricalMemory: Boolean = false, restored1506Audio: Boolean = false, restored1404Audio: Boolean = false) {
    private val left = SchroederReverb(sampleRate, sendToneV10 = !restored1506Audio, historicalSelectableSend = historicalSelectableSend, historicalVoicing1174 = historicalVoicing1174, isolateHistoricalMemory = isolateHistoricalMemory, restored1506Audio = restored1506Audio, restored1404Audio = restored1404Audio)
    private val right = SchroederReverb(sampleRate, sendToneV10 = !restored1506Audio, historicalSelectableSend = historicalSelectableSend, historicalVoicing1174 = historicalVoicing1174, isolateHistoricalMemory = isolateHistoricalMemory, restored1506Audio = restored1506Audio, restored1404Audio = restored1404Audio)
    private val reset = AtomicBoolean(false)
    private val l = ShortArray(blockFrames)
    private val r = ShortArray(blockFrames)
    private val wl = ShortArray(blockFrames)
    private val wr = ShortArray(blockFrames)
    private var testMode = 0
    private var rawCheck: RawSingleTap? = null
    private var rawKey = -1
    private var rawWasActive = false
    private var rawPeak = 0f
    private val rawTrace = RawTapTrace(blockFrames)
    private var previousRawMode = 0
    fun rawReadStats(): String = if (testMode >= 5 && rawWasActive) rawCheck?.readStats() ?: "n/d" else "n/d"
    fun rawHandoffFraction(count: Int) = if (testMode >= 5 && rawWasActive && count > 0) rawTrace.handoffs(count).toFloat()/count else 0f
    fun rawTapMs() = if (testMode >= 5 && rawWasActive) rawTrace.lastTap*1000f/sampleRate
        else if (testMode >= 3 && rawWasActive) (rawCheck?.tapFrames ?: 0)*1000f/sampleRate else 0f
    fun requestDelayReset() { reset.set(true) }
    fun setLimiterTestMode(mode: Int) {
        testMode = mode.coerceIn(0,8)
        val internalMode = if (testMode >= 3) 0 else testMode
        left.setLimiterTestMode(internalMode); right.setLimiterTestMode(internalMode)
    }
    fun observedSafetyFraction(count: Int) = if (testMode >= 3) (rawCheck?.safetySamples ?: 0)/(2f*count.coerceAtLeast(1)) else (left.observedSafetySamples + right.observedSafetySamples) / (2f * count.coerceAtLeast(1))
    fun beginAudioCheck(enabled: Boolean) { left.beginAudioCheck(enabled); right.beginAudioCheck(enabled) }
    fun observedMinGain() = if (testMode >= 3) 1f else minOf(left.observedMinGain, right.observedMinGain)
    fun observedFraction(count: Int) = if (testMode >= 3) 0f else (left.observedLimited + right.observedLimited) / (2f * count.coerceAtLeast(1))
    fun observedPrePeak() = if (testMode >= 3) rawPeak else maxOf(left.observedPrePeak, right.observedPrePeak)
    fun observedRegenPeak() = if (testMode >= 3) 0f else maxOf(left.observedRegenPeak, right.observedRegenPeak)
    fun getFxPhaseDelayMs(): Float = left.getFxPhaseDelayMs()
    companion object {
        private val RAW_BEATS = floatArrayOf(1f/16f,1f/8f,1f/4f,1f/2f,3f/4f,1f,2f,4f,8f,16f)
        fun frames(shortCount: Int): Int {
            require(shortCount >= 0 && shortCount % 2 == 0)
            return shortCount / 2
        }
        fun expandMono(input: ShortArray, output: ShortArray, count: Int) {
            require(count in 0..input.size && count*2 <= output.size)
            for(i in 0 until count) {
                output[2*i]=input[i]; output[2*i+1]=input[i]
            }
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
        val resetNow = reset.getAndSet(false)
        if (resetNow) { left.requestDelayReset(); right.requestDelayReset() }
        for (i in 0 until count) { l[i] = input[2*i]; r[i] = input[2*i+1] }
        left.diagnosticTapTrace = if (testMode >= 5) rawTrace else null
        left.process(l, wl, count, mixPercent, roomSize, hpHz, lpHz, freeze, inputEnabled, fadeMs, delayMixPercent, delayBpm, delayEnabled, delayFadeMs, delayDivision, delayManualTimeMs, delayManualMode, delayMode, delayFeedbackPercent, delayTonePercent, fxLowEnabled, fxMidEnabled, fxHighEnabled, reverbLowEnabled, reverbMidEnabled, reverbHighEnabled, reverbFeedbackPercent, reverbDecayPercent, reverbColorPercent, delaySyncOffsetMs, fxPhaseOffsetMs, reverbBeatPercent)
        right.process(r, wr, count, mixPercent, roomSize, hpHz, lpHz, freeze, inputEnabled, fadeMs, delayMixPercent, delayBpm, delayEnabled, delayFadeMs, delayDivision, delayManualTimeMs, delayManualMode, delayMode, delayFeedbackPercent, delayTonePercent, fxLowEnabled, fxMidEnabled, fxHighEnabled, reverbLowEnabled, reverbMidEnabled, reverbHighEnabled, reverbFeedbackPercent, reverbDecayPercent, reverbColorPercent, delaySyncOffsetMs, fxPhaseOffsetMs, reverbBeatPercent)
        // Keep the entire normal engine running: no change to clock, phase,
        // history or feedback. Raw mode replaces only the audible stereo output.
        if (testMode >= 3) {
            val raw = rawCheck ?: RawSingleTap(sampleRate).also { rawCheck = it }
            val key = delayDivision.coerceIn(0,9) + (if (delayManualMode) 10 else 0)
            if (!rawWasActive || resetNow || (testMode < 5 && (key != rawKey || previousRawMode >= 5))) {
                val period = if (delayManualMode) delayManualTimeMs.coerceIn(30f, if (delayMode == 0) 500f else 8000f)
                    else 60000f/delayBpm.coerceIn(60f,180f)*RAW_BEATS[delayDivision.coerceIn(0,9)]
                // Diagnostic tap intentionally fixed at entry: no interpolation,
                // phase corrections or overlapping taps during the listening test.
                // Latch the already-applied phase offset once, not the clock itself.
                raw.start(kotlin.math.round((period + left.getFxPhaseDelayMs())*sampleRate/1000f).toInt())
                rawKey = key
            }
            if (testMode >= 5 && count > 0) rawTrace.lastTap = rawTrace.next[count-1]
            if (previousRawMode != testMode) raw.resetReadStats()
            rawPeak = raw.process(input, output, count, delayEnabled, delayMixPercent,
                testMode >= 4, fxLowEnabled, fxMidEnabled, fxHighEnabled,
                if (testMode >= 5) rawTrace else null, testMode >= 6, testMode == 7, testMode == 8)
            previousRawMode = testMode
            rawWasActive = delayEnabled
        } else {
            rawWasActive = false
            for (i in 0 until count) { output[2*i] = wl[i]; output[2*i+1] = wr[i] }
        }
    }
}


/** Integer-frame stereo delay with exactly one read per channel.
 * Valid-count reset avoids clearing the large ring on the audio thread.
 * At MIX 100 the fixed -1 dB pad is the only arithmetic on the PCM.
 */
internal class RawSingleTap(private val rate: Int) {
    private val capacity = rate*34
    private val history = ShortArray(capacity*2)
    private val filters = Array(2) { RawBandSelector(rate) }
    var safetySamples = 0
        private set
    private var cursor = 0
    private var valid = 0
    // Actual selected coordinate, rounded to the nearest sample for counting.
    // Report cumulative rates since mode entry/reset, not a sparse snapshot.
    private var previousAge = -1
    private var measuredFrames = 0L
    private var changedFrames = 0L
    private var handoffFrames = 0L
    private var largestJump = 0
    fun resetReadStats() {
        previousAge=-1; measuredFrames=0L; changedFrames=0L
        handoffFrames=0L; largestJump=0
    }
    fun readStats(): String {
        if(measuredFrames==0L) return "n/d"
        val seconds=measuredFrames.toDouble()/rate
        return java.lang.String.format(java.util.Locale.US,
            "%.2f s | cambi campione/s %.2f | salti max %d campioni | handoff %.3f%%",
            seconds,changedFrames/seconds,largestJump,100.0*handoffFrames/measuredFrames)
    }
    var tapFrames = 1
        private set
    fun start(frames: Int) {
        resetReadStats()
        filters.forEach { it.clear() }
        tapFrames = frames.coerceIn(1,capacity-1)
        cursor = 0
        valid = 0
    }
    private fun readFrame(age: Int, ch: Int): Float =
        if (age in 1..valid && age < capacity) history[((cursor-age+capacity)%capacity)*2+ch].toFloat() else 0f
    private fun readFractional(delay: Float, ch: Int): Float {
        // Same interpolation coordinates as the production circular reader.
        val bounded=delay.coerceIn(1f,(capacity-2).toFloat())
        val younger=bounded.toInt()
        val fraction=bounded-younger
        val a=readFrame(younger,ch)
        val b=readFrame(younger+1,ch)
        return a+(b-a)*fraction
    }
    fun process(input: ShortArray, output: ShortArray, frames: Int, enabled: Boolean, mix: Int,
                selectBands: Boolean = false, low: Boolean = true, mid: Boolean = true, high: Boolean = true,
                trace: RawTapTrace? = null, singleTap: Boolean = false, integerTap: Boolean = false, directMidHigh: Boolean = false): Float {
        safetySamples = 0
        if (!enabled) {
            valid=0
            cursor=0
            output.fill(0,0,frames*2)
            return 0f
        }
        val gain = 0.89125094f * mix.coerceIn(0,100)/100f
        var peak=0f
        for(i in 0 until frames) {
            val write=cursor*2
            val read=((cursor-tapFrames+capacity)%capacity)*2
            // F uses the real production phase schedule, but never sums
            // different read coordinates. At a handoff, fade the old tap
            // down, switch at silence, then fade the new tap up. Keep E's
            // interpolation and band filters exactly the same.
            val separatedHandoff = singleTap && trace != null &&
                trace.old[i] != trace.next[i] && trace.blend[i] > 0f && trace.blend[i] < 1f
            val handoffGain = if(separatedHandoff) kotlin.math.abs(1f-2f*trace!!.blend[i]) else 1f
            val age = if(trace != null) {
                val selected = if(trace.blend[i]<0.5f) trace.old[i] else trace.next[i]
                kotlin.math.round(selected).toInt().coerceIn(1,capacity-2)
            } else tapFrames
            if(trace != null && singleTap) {
                if(previousAge>=0 && age!=previousAge) {
                    changedFrames++
                    largestJump=maxOf(largestJump,kotlin.math.abs(age-previousAge))
                }
                previousAge=age
                measuredFrames++
                if(separatedHandoff) handoffFrames++
            }
            for(ch in 0..1) {
                val sample=if(valid>=tapFrames) history[read+ch].toInt() else 0
                val dynamicSample = if (trace != null) {
                    val blend=trace.blend[i]
                    if(integerTap && singleTap) readFrame(age,ch)
                    else if(singleTap) readFractional(if(blend<0.5f) trace.old[i] else trace.next[i],ch)
                    else if(blend>=1f) readFractional(trace.next[i],ch)
                    else if(blend<=0f) readFractional(trace.old[i],ch)
                    else readFractional(trace.old[i],ch)*(1f-blend)+readFractional(trace.next[i],ch)*blend
                } else sample.toFloat()
                // The exact same crossover as production, on the fixed tap.
                // Keep state warm in RAW mode so C/D share the same history.
                val filtered = filters[ch].tick(dynamicSample/32768f,low,mid,high,directMidHigh)
                val unbounded = if (selectBands && !(low && mid && high))
                    (filtered*32768f*gain*handoffGain).toInt() else (dynamicSample*gain*handoffGain).toInt()
                if (unbounded < -32768 || unbounded > 32767) safetySamples++
                val value = unbounded.coerceIn(-32768,32767)
                history[write+ch]=input[i*2+ch]
                output[i*2+ch]=value.toShort()
                peak=maxOf(peak,kotlin.math.abs(value)/32768f)
            }
            if(++cursor==capacity) cursor=0
            if(valid<capacity) valid++
        }
        return peak
    }
}


/** Reuses the production LR4 stages and 6 ms band smoothing. Fixed read tap
 * permits the crossover to run after the ring, without additional buffering.
 * With settled selections this is equivalent to filtering before a fixed delay. */
internal class RawBandSelector(rate: Int) {
    private val first = SchroederReverb.LinkwitzRileySplit(rate,250f)
    private val second = SchroederReverb.LinkwitzRileySplit(rate,2500f)
    private val alpha = (1.0-kotlin.math.exp(-1.0/(rate*0.006))).toFloat()
    private var l=1f
    private var m=1f
    private var h=1f
    fun clear() { first.clear(); second.clear(); l=1f;m=1f;h=1f }
    fun tick(x:Float, low:Boolean, mid:Boolean, high:Boolean, directMidHigh:Boolean = false):Float {
        val lo=first.processLow(x)
        val upper=first.processHigh(x)
        val mi=second.processLow(upper)
        val hi=second.processHigh(upper)
        l+=((if(low)1f else 0f)-l)*alpha
        m+=((if(mid)1f else 0f)-m)*alpha
        h+=((if(high)1f else 0f)-h)*alpha
        // Keep both LR4 branches warm. Only their common gain is routed
        // directly around the redundant 2.5 kHz split, with existing 6 ms
        // smoothing. No change to HP250, level, taps or single-band steady state.
        if(low&&mid&&high) return x
        if(!directMidHigh) return lo*l+mi*m+hi*h
        val common=minOf(m,h)
        return lo*l+upper*common+mi*(m-common)+hi*(h-common)
    }
}

