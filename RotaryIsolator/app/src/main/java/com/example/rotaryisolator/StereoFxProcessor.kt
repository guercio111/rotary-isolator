package com.example.rotaryisolator
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

// Shared control snapshot, independent 1524 channels, synchronized reset.
internal class StereoFxProcessor(private val sampleRate: Int, private val blockFrames: Int = 1024, historicalSelectableSend: Boolean = false, historicalVoicing1174: Boolean = false, isolateHistoricalMemory: Boolean = false, restored1506Audio: Boolean = false) {
    // Legacy processors are retained only for explicitly selected A/B diagnostics.
    private val left by lazy { SchroederReverb(sampleRate, sendToneV10 = !restored1506Audio, historicalSelectableSend = historicalSelectableSend, historicalVoicing1174 = historicalVoicing1174, isolateHistoricalMemory = isolateHistoricalMemory, restored1506Audio = restored1506Audio) }
    private val right by lazy { SchroederReverb(sampleRate, sendToneV10 = !restored1506Audio, historicalSelectableSend = historicalSelectableSend, historicalVoicing1174 = historicalVoicing1174, isolateHistoricalMemory = isolateHistoricalMemory, restored1506Audio = restored1506Audio) }
    private val nativeTiming=NativeFxTiming(sampleRate, continuousTime = true)
    private val nativeReverbL by lazy { NativeReverbOnly(sampleRate) }
    private val nativeReverbR by lazy { NativeReverbOnly(sampleRate) }
    private val reset = AtomicBoolean(false)
    private val l = ShortArray(blockFrames)
    private val r = ShortArray(blockFrames)
    private val wl = ShortArray(blockFrames)
    private val wr = ShortArray(blockFrames)
    private var testMode = 0
    private var rawCheck: RawSingleTap? = null
    private var labHandle=0L
    fun closeNative(){if(labHandle!=0L){LabSoundNative.destroy(labHandle);labHandle=0L}}
    private var historicalLeft: Historical1404Audio? = null
    private var historicalRight: Historical1404Audio? = null
    // Only populated during an explicit, finite diagnostic capture.
    var stageProbeEnabled = false
    var stageProbeUpstream = false
    var stageProbeRequest: ReturnStageAudition? = null
    private var lastProbeRequest: ReturnStageAudition? = null
    private val stageLeft = FloatArray(blockFrames*5)
    private val stageRight = FloatArray(blockFrames*5)
    fun offerReturnStages(probe: ReturnStageAudition,count:Int):Boolean = probe.offer(stageLeft,stageRight,count)
    private var rawKey = -1
    private var rawWasActive = false
    private var rawPeak = 0f
    private val rawTrace = RawTapTrace(blockFrames)
    private var previousRawMode = 0
    fun rawReadStats(): String = if (testMode in 5..8 && rawWasActive) rawCheck?.readStats() ?: "n/d" else "n/d"
    fun rawHandoffFraction(count: Int) = if (testMode >= 5 && rawWasActive && count > 0) rawTrace.handoffs(count).toFloat()/count else 0f
    fun rawTapMs() = if (testMode >= 5 && rawWasActive) rawTrace.lastTap*1000f/sampleRate
        else if (testMode >= 3 && rawWasActive) (rawCheck?.tapFrames ?: 0)*1000f/sampleRate else 0f
    fun requestDelayReset() { reset.set(true) }
    fun setLimiterTestMode(mode: Int) {
        testMode = mode.coerceIn(0,17)
        val internalMode = if (testMode >= 3) 0 else testMode
        if(testMode!=17){left.setLimiterTestMode(internalMode); right.setLimiterTestMode(internalMode)}
    }
    fun observedSafetyFraction(count: Int) = if (testMode in 9..17) ((historicalLeft?.observedSafetySamples ?: 0)+(historicalRight?.observedSafetySamples ?: 0))/(2f*count.coerceAtLeast(1)) else if (testMode >= 3) (rawCheck?.safetySamples ?: 0)/(2f*count.coerceAtLeast(1)) else (left.observedSafetySamples + right.observedSafetySamples) / (2f * count.coerceAtLeast(1))
    fun beginAudioCheck(enabled: Boolean) { if(testMode!=17){left.beginAudioCheck(enabled); right.beginAudioCheck(enabled)} }
    fun observedMinGain() = if (testMode in 9..17) minOf(historicalLeft?.observedMinGain ?: 1f,historicalRight?.observedMinGain ?: 1f) else if (testMode >= 3) 1f else minOf(left.observedMinGain, right.observedMinGain)
    fun observedFraction(count: Int) = if (testMode in 9..17) ((historicalLeft?.observedLimited ?: 0)+(historicalRight?.observedLimited ?: 0))/(2f*count.coerceAtLeast(1)) else if (testMode >= 3) 0f else (left.observedLimited + right.observedLimited) / (2f * count.coerceAtLeast(1))
    fun observedPrePeak() = if (testMode==17) rawPeak else if (testMode in 9..16) maxOf(historicalLeft?.observedPrePeak ?: 0f,historicalRight?.observedPrePeak ?: 0f) else if (testMode >= 3) rawPeak else maxOf(left.observedPrePeak, right.observedPrePeak)
    fun observedRegenPeak() = if (testMode >= 3) 0f else maxOf(left.observedRegenPeak, right.observedRegenPeak)
    fun getFxPhaseDelayMs(): Float = if(testMode==17)nativeTiming.phaseMs() else left.getFxPhaseDelayMs()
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
        if(testMode==17){
            // Exclusive native production path: never execute or allocate the legacy delay DSP.
            val fresh=resetNow || previousRawMode!=17
            nativeTiming.render(rawTrace,count,delayBpm,delayDivision,delayManualMode,delayManualTimeMs,delayMode,delaySyncOffsetMs,fxPhaseOffsetMs,fresh)
            for(i in 0 until count){l[i]=input[2*i];r[i]=input[2*i+1]}
            nativeReverbL.process(l,wl,count,mixPercent,freeze,inputEnabled,reverbLowEnabled,reverbMidEnabled,reverbHighEnabled,reverbFeedbackPercent,reverbDecayPercent,reverbColorPercent)
            nativeReverbR.process(r,wr,count,mixPercent,freeze,inputEnabled,reverbLowEnabled,reverbMidEnabled,reverbHighEnabled,reverbFeedbackPercent,reverbDecayPercent,reverbColorPercent)
            for(i in 0 until count){output[2*i]=wl[i];output[2*i+1]=wr[i]}
            if(delayEnabled || labHandle!=0L){
                if(labHandle==0L)labHandle=LabSoundNative.create(sampleRate)
                LabSoundNative.render(labHandle,input,output,count,rawTrace.old,rawTrace.next,rawTrace.blend,rawTrace.feedbackNext,delayEnabled,delayMode,delayMixPercent,delayFeedbackPercent,delayTonePercent,fxLowEnabled,fxMidEnabled,fxHighEnabled,fresh,if(delayManualMode) 10 else nativeTiming.installedDivision())
            }
            rawPeak=0f
            for(i in 0 until count*2)rawPeak=maxOf(rawPeak,abs(output[i].toInt())/32768f)
            previousRawMode=17
            rawWasActive=delayEnabled
            return
        }
        if(labHandle!=0L)closeNative()
        if (resetNow) { left.requestDelayReset(); right.requestDelayReset() }
        for (i in 0 until count) { l[i] = input[2*i]; r[i] = input[2*i+1] }
        left.diagnosticTapTrace = if (testMode >= 5) rawTrace else null
        left.process(l, wl, count, mixPercent, roomSize, hpHz, lpHz, freeze, inputEnabled, fadeMs, delayMixPercent, delayBpm, delayEnabled, delayFadeMs, delayDivision, delayManualTimeMs, delayManualMode, delayMode, delayFeedbackPercent, delayTonePercent, fxLowEnabled, fxMidEnabled, fxHighEnabled, reverbLowEnabled, reverbMidEnabled, reverbHighEnabled, reverbFeedbackPercent, reverbDecayPercent, reverbColorPercent, delaySyncOffsetMs, fxPhaseOffsetMs, reverbBeatPercent)
        // LabSound uses only the left clock trace. Both legacy audio outputs are
        // overwritten below; the right legacy engine has no timing consumers.
        right.process(r, wr, count, mixPercent, roomSize, hpHz, lpHz, freeze, inputEnabled, fadeMs, delayMixPercent, delayBpm, delayEnabled, delayFadeMs, delayDivision, delayManualTimeMs, delayManualMode, delayMode, delayFeedbackPercent, delayTonePercent, fxLowEnabled, fxMidEnabled, fxHighEnabled, reverbLowEnabled, reverbMidEnabled, reverbHighEnabled, reverbFeedbackPercent, reverbDecayPercent, reverbColorPercent, delaySyncOffsetMs, fxPhaseOffsetMs, reverbBeatPercent)
        // Keep the entire normal engine running: no change to clock, phase,
        // history or feedback. Raw mode replaces only the audible stereo output.
        if (testMode in 9..16) {
            // Both historical channels receive the current engine's coordinates,
            // not their own clock. Native I/O, BPM, phase and UI stay untouched.
            val hl = historicalLeft ?: Historical1404Audio(sampleRate).also { historicalLeft = it }
            val hr = historicalRight ?: Historical1404Audio(sampleRate).also { historicalRight = it }
            hl.sharedTrace = rawTrace; hr.sharedTrace = rawTrace
            hl.stageProbe = if(stageProbeEnabled) stageLeft else null
            hr.stageProbe = if(stageProbeEnabled) stageRight else null
            hl.stageProbeUpstream = stageProbeUpstream; hr.stageProbeUpstream = stageProbeUpstream
            val request=stageProbeRequest
            if(request !== lastProbeRequest || (request?.bufferProbe==true && hl.readProbe==null)) {
                hl.readProbe=if(request?.bufferProbe==true) BufferReadProbe(sampleRate*34) else null
                hr.readProbe=if(request?.bufferProbe==true) BufferReadProbe(sampleRate*34) else null
                hl.feedbackProbe=request?.feedbackLeft
                hr.feedbackProbe=request?.feedbackRight
                hl.repeatProbe=request?.repeatLeft
                hr.repeatProbe=request?.repeatRight
                lastProbeRequest=request
            }
            if (resetNow || previousRawMode !in 9..17 || (previousRawMode!=testMode && (previousRawMode>=13 || testMode>=13))) { hl.requestDelayReset(); hr.requestDelayReset() }
            hl.headroomTest = testMode >= 10; hr.headroomTest = testMode >= 10
            hl.makeupTest = testMode >= 11; hr.makeupTest = testMode >= 11
            hl.extraMakeupTest = testMode == 12; hr.extraMakeupTest = testMode == 12
            hl.neutralVoicing = if(testMode>=13) testMode-12 else 0; hr.neutralVoicing = hl.neutralVoicing
            hl.reverbOnly=false; hr.reverbOnly=false
            hl.process(l, wl, count, mixPercent, roomSize, hpHz, lpHz, freeze, inputEnabled, fadeMs, delayMixPercent, delayBpm, delayEnabled, delayFadeMs, delayDivision, delayManualTimeMs, delayManualMode, delayMode, delayFeedbackPercent, delayTonePercent, fxLowEnabled, fxMidEnabled, fxHighEnabled, reverbLowEnabled, reverbMidEnabled, reverbHighEnabled, reverbFeedbackPercent, reverbDecayPercent, reverbColorPercent, delaySyncOffsetMs, fxPhaseOffsetMs, reverbBeatPercent)
            hr.process(r, wr, count, mixPercent, roomSize, hpHz, lpHz, freeze, inputEnabled, fadeMs, delayMixPercent, delayBpm, delayEnabled, delayFadeMs, delayDivision, delayManualTimeMs, delayManualMode, delayMode, delayFeedbackPercent, delayTonePercent, fxLowEnabled, fxMidEnabled, fxHighEnabled, reverbLowEnabled, reverbMidEnabled, reverbHighEnabled, reverbFeedbackPercent, reverbDecayPercent, reverbColorPercent, delaySyncOffsetMs, fxPhaseOffsetMs, reverbBeatPercent)
            if(count>0) rawTrace.lastTap = rawTrace.next[count-1]
            rawPeak=0f
            for(i in 0 until count) {
                output[2*i]=wl[i]; output[2*i+1]=wr[i]
                rawPeak=maxOf(rawPeak,abs(wl[i].toInt())/32768f,abs(wr[i].toInt())/32768f)
            }
            previousRawMode=testMode
            rawWasActive=delayEnabled
        } else if (testMode >= 3) {
            val raw = rawCheck ?: RawSingleTap(sampleRate).also { rawCheck = it }
            val key = delayDivision.coerceIn(0,9) + (if (delayManualMode) 10 else 0)
            if (!rawWasActive || resetNow || previousRawMode in 9..17 || (testMode < 5 && (key != rawKey || previousRawMode >= 5))) {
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
            previousRawMode = testMode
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



// Historical diagnostic engine: sourced from work/build1404-tone-timing-safe at 5f2c9018.
/**
 * Dense, diffuse algorithmic reverb return.
 *
 * An eight-line feedback-delay network (orthogonal Hadamard feedback matrix)
 * replaces the audible parallel-comb character of the previous experiment.
 * Input and output all-pass diffusion soften the onset and merge the late tail.
 */
internal fun neutralFeedback(mode:Int,percent:Int):Float {
    val cap=when(mode){0->0.20f;1->0.67f;else->0.76f}
    return cap*(percent.coerceIn(0,90)/90f)
}
internal class Historical1404Audio(private val sampleRate: Int) {
    // Exact historical voicing from 5f2c9018; only tap coordinates are overridden.
    var sharedTrace: RawTapTrace? = null
    // M: fixed -12.04 dB before the existing delay limiter only. L is unity.
    // Preserve the ring and timing when toggling; a 5 ms ramp avoids clicks.
    var headroomTest = false
    var stageProbe: FloatArray? = null
    var stageProbeUpstream = false
    var readProbe: BufferReadProbe? = null
    var feedbackProbe: FeedbackReadProbe? = null
    var repeatProbe: RepeatSumProbe? = null
    // N restores 6.02 dB AFTER the historical limiter, leaving 6 dB net pad.
    // The existing final PCM safety ceiling stays active.
    var makeupTest = false
    // O keeps M's pre-limiter pad and adds 3 dB to N's post-limiter gain.
    var extraMakeupTest = false
    // P: remove only the effect-specific filters; Q also reduces regeneration caps.
    // Both keep N's send, return calibration, limiter and shared clock.
    var neutralVoicing = 0
    var reverbOnly=false
    private val extraMakeupTarget = (2.0 * 10.0.pow(3.0/20.0)).toFloat()
    private var returnMakeup = 1f
    private val returnMakeupStep = 1f / (sampleRate * 0.005f).toInt().coerceAtLeast(1)
    var observedSafetySamples = 0
        private set
    private var returnPad = 1f
    private val returnPadStep = 0.75f / (sampleRate * 0.005f).toInt().coerceAtLeast(1)
    var observedMinGain = 1f
        private set
    var observedLimited = 0
        private set
    var observedPrePeak = 0f
        private set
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

    private class LinkwitzRileySplit(sampleRate: Int, cutoffHz: Float) {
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
    private val delayBuffer = FloatArray(sampleRate * 34)
    private var delayWriteIndex = 0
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
    private var activeDelayDivision = -1
    // Keep the handoff shorter than the shortest 1/16-beat delay; a 120 ms
    // transition smeared the subdivisions and could mask the selected rhythm.
    private var delayTransitionLength = (sampleRate * 0.012f).toInt().coerceAtLeast(1)
    // Division changes use a very short 12 ms handoff. The previous delay
    // history remains available, so changing a long beat never creates a silent
    // wait for the full new beat interval.
    private var delayDivisionSwitch = false
    private var delayToneState = 0f
    private var delayFeedbackToneState = 0f
    // Dub shares the single beat-locked read head. Its identity comes from
    // progressively colored feedback, not parallel time-offset taps.
    private var activeDelayMode = -1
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

    private fun readDelayTap(delaySamples: Float): Float {
        // Use Double for circular-buffer position math. Float loses sub-sample
        // precision near this 1,632,000-sample buffer boundary and can round a
        // negative wrapped position up to exactly size, causing index == size.
        val size = delayBuffer.size
        var position = (delayWriteIndex.toDouble() - delaySamples.toDouble()) % size.toDouble()
        if (position < 0.0) position += size.toDouble()
        val indexA = position.toInt().coerceIn(0, size - 1)
        val fraction = (position - indexA.toDouble()).toFloat().coerceIn(0f, 1f)
        val indexB = if (indexA >= size - 1) 0 else indexA + 1
        val a = delayBuffer[indexA]
        val b = delayBuffer[indexB]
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
    private val fxBandSmoothing = (1.0 - exp(-1.0 / (sampleRate * 0.006))).toFloat()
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
        smoothedSend = 0f
        reverbPreDelayBuffer.fill(0f)
        reverbPreDelayWriteIndex = 0
        smoothedReverbPreDelaySamples = 0f
        smoothedReverbFilterHz = 14000f
        smoothedReverbDamping = exp((-2.0 * PI * 14000.0 / sampleRate).toFloat())
        delayBuffer.fill(0f)
        delayWriteIndex = 0
        delayResetRequested = false
        delayResetFadeOutRemaining = 0
        delayResetFadeInRemaining = 0
        smoothedFxPhaseOffsetSamples = 0f
        smoothedDelayMix = 0f
        delayTransitionFromSamples = sampleRate * 0.5f
        delayTransitionToSamples = sampleRate * 0.5f
        delayTransitionPosition = 0
        activeDelayDivision = -1
        delayToneState = 0f
        delayFeedbackToneState = 0f
        activeDelayMode = -1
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
        val mode = delayMode.coerceIn(0, 2)
        // Each voicing starts with a clean delay history. A short fade clears
        // the previous mode at silence, preventing its repeats from leaking
        // into the newly selected effect without touching the master clock.
        // R keeps P's neutral signal and existing feedback smoothing. On a
        // same-division beat-mode voicing switch, keep the already populated
        // ring instead of waiting a whole delay period for fresh samples.
        // Explicit resets, manual TIME and division changes retain old behavior.
        val retainModeHistory = neutralVoicing in 3..4 && sharedTrace!=null && !delayManualMode && activeDelayDivision==delayDivision.coerceIn(0,9)
        if (activeDelayMode != -1 && activeDelayMode != mode && !retainModeHistory) {
            delayResetFadeOutRemaining = delayResetFadeSamples
            delayResetFadeInRemaining = 0
        }
        activeDelayMode = mode
        // FEEDBACK is continuous and independent from TIME. At zero the
        // feedback path is exactly silent: the delay produces one repeat only.
        // Each voicing has its own monotonic response and a bounded maximum,
        // with extra headroom at the upper end for a clearly audible adjustment.
        // FEEDBACK starts at true zero. SHORT uses a gentler early response
        // so small knob movements are useful, while retaining its restrained cap.
        val feedbackControl = delayFeedbackPercent.coerceIn(0, 90) / 90f
        val modeFeedback = if(neutralVoicing==2) neutralFeedback(mode,delayFeedbackPercent) else when (mode) {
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
        val tone = delayTonePercent.coerceIn(0, 100) / 100f
        // Perceptual TONE travel: gentle at the beginning and end, with the
        // strongest spectral movement through the middle of the knob.
        // Smoothstep keeps the response continuous (including at both limits).
        val toneResponse = tone * tone * (3f - 2f * tone)
        // Shared nominal injection and output calibration across all voicings.
        // Feedback and spectrum define their character, not compensating boosts.
        val delayInputGain = 0.70f
        val delayToneHz = when (mode) {
            // SHORT remains bright, but has enough cutoff range to make the
            // whole TONE travel clearly useful without changing its midpoint.
            0 -> 12000f + toneResponse * 9000f
            // LONG gets a wider, darker-to-brighter sweep around its old midpoint.
            1 -> 5000f + toneResponse * 13500f
            // DUB: keep the first repeat clear; the RMX-style filter colors
            // the regenerating repeats rather than merely lowering their level.
            else -> 4200f + toneResponse * 7800f
        }
        val targetModeOutputGain = 1.00f
        val delayToneAlpha = (1f - exp((-2.0 * PI * delayToneHz / sampleRate).toFloat())).coerceIn(0.001f, 1f)
        // DUB TONE adapts the RMX filter-width range: narrow/darker at the
        // bottom of the control, normal through its middle, wide/brighter at top.
        // The first repeat stays more open than the recirculating feedback.
        // Apply the progressive TONE curve only inside the regeneration path.
        // The first audible beat-locked tap keeps Build 1404's exact filter.
        val delayFeedbackToneHz = when (mode) {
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
        // Phase trim from the clock arrows is applied to the audible delay
        // read head as well as the beat lamps; the transition below crossfades it.
        val beatPeriodMs = 60000f / delayBpm.coerceIn(60f, 180f)
        // Output-latency phase correction is expressed in the selected FX
        // cycle for every division. Wrap to the nearest equivalent phase rather
        // than clamping long subdivisions or leaving short ones uncorrected.
        val fxPhasePeriodMs = beatPeriodMs * beatFraction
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
            delayTransitionLength = (sampleRate * (fxPhasePeriodMs / 1000f * 0.08f))
                .coerceIn(sampleRate * 0.002f, sampleRate * 0.012f)
                .toInt().coerceAtLeast(1)
        }
        val targetFxPhaseOffsetSamples = (
            fxPhaseOffsetMs.coerceIn(-fxPhasePeriodMs * 0.49f, fxPhasePeriodMs * 0.49f) *
                sampleRate / 1000f
        )
        // During a division handoff, settle the new phase correction within the
        // same crossfade that changes the delay tap. Four smoothing time constants
        // fit inside the handoff, avoiding a second audible phase movement afterward.
        // Outside a handoff, retain division-scaled smoothing for steady operation.
        val steadyPhaseSmoothingSeconds = (fxPhasePeriodMs / 1000f * 0.08f)
            .coerceIn(0.0015f, 0.025f)
        val handoffSeconds = delayTransitionLength.toFloat() / sampleRate
        val fxPhaseSmoothingSeconds = if (delayDivisionSwitch) {
            (handoffSeconds * 0.25f).coerceIn(0.0005f, 0.01f)
        } else {
            steadyPhaseSmoothingSeconds
        }
        val fxPhaseDelaySmoothing =
            (1.0 - exp(-1.0 / (sampleRate * fxPhaseSmoothingSeconds))).toFloat()
        val requestedDivision = delayDivision.coerceIn(0, 9)
        if (requestedDivision != activeDelayDivision) {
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
                delayDivisionSwitch = true
            }
            activeDelayDivision = requestedDivision
            delayTargetCandidateSamples = targetDelaySamples
            delayTargetStableSamples = 0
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
            if (!delayDivisionSwitch &&
                delayTargetStableSamples >= delayTargetStabilitySamples &&
                abs(targetDelaySamples - delayTransitionToSamples) > (targetDelaySamples * 0.002f).coerceAtLeast(sampleRate * 0.0005f)) {
                delayTransitionFromSamples = delayTransitionToSamples
                delayTransitionToSamples = targetDelaySamples
                delayTransitionPosition = 0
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
        observedMinGain = 1f; observedLimited = 0; observedPrePeak = 0f; observedSafetySamples = 0
        for (i in 0 until count) {
            val source = input[i] / 32768f

            // V10-style frequency routing: selectable LOW / MID / HIGH sends.
            // With no band selected the Beat FX receives the complete spectrum.
            // The crossovers are always advanced, avoiding stale state and clicks
            // when the user toggles any band during playback.
            // Keep all crossover filters running so their internal states remain
            // warm when a band is selected. With no band selected, bypass the
            // crossover sum entirely: the Beat FX receives the original PCM
            // sample, not a reconstructed LOW+MID+HIGH signal. This guarantees
            // true full-band unity routing and avoids crossover phase/level
            // interaction in the default (all bands off) state.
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
            val x = if (allBandsSelected) {
                source
            } else {
                lowBand * smoothedFxLow +
                    midBand * smoothedFxMid +
                    highBand * smoothedFxHigh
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
            smoothedDelayFeedback +=
                (modeFeedback - smoothedDelayFeedback) * delayParameterSmoothing
            smoothedDelayInputGain +=
                (delayInputGain - smoothedDelayInputGain) * delayParameterSmoothing
            smoothedDelayToneAlpha +=
                (delayToneAlpha - smoothedDelayToneAlpha) * delayParameterSmoothing
            smoothedDelayFeedbackToneAlpha +=
                (delayFeedbackToneAlpha - smoothedDelayFeedbackToneAlpha) * delayParameterSmoothing
            smoothedDelayOutputGain +=
                (targetModeOutputGain - smoothedDelayOutputGain) * delayParameterSmoothing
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

            smoothedFxPhaseOffsetSamples +=
                (targetFxPhaseOffsetSamples - smoothedFxPhaseOffsetSamples) * fxPhaseDelaySmoothing
            val phaseOffsetSamples = smoothedFxPhaseOffsetSamples
            val transitionProgress = (delayTransitionPosition.toFloat() / delayTransitionLength).coerceIn(0f, 1f)
            val trace = sharedTrace
            val transitionBlend = trace?.blend?.get(i) ?: (transitionProgress * transitionProgress * (3f - 2f * transitionProgress))
            val oldFeedbackTap = readDelayTap(trace?.feedbackOld?.get(i) ?: delayTransitionFromSamples)
            val newFeedbackTap = readDelayTap(trace?.feedbackNext?.get(i) ?: delayTransitionToSamples)
            val oldOutputTap = readDelayTap(
                trace?.old?.get(i) ?: (delayTransitionFromSamples + phaseOffsetSamples).coerceIn(1f, (delayBuffer.size - 2).toFloat())
            )
            val newOutputPosition = trace?.next?.get(i) ?: (delayTransitionToSamples + phaseOffsetSamples).coerceIn(1f, (delayBuffer.size - 2).toFloat())
            val newOutputTap = readDelayTap(newOutputPosition)
            val probe=readProbe
            val probeStages=stageProbe
            if(probe!=null && probeStages!=null) {
                probe.read(newOutputPosition,source,newOutputTap,probeStages,i*5)
            }
            var probeInput=0f
            val fbProbe=feedbackProbe
            val repeats=repeatProbe
            val oldTapGain: Float
            val newTapGain: Float
            // Use an overlapping, complementary crossfade for division changes.
            // The former fade-out-then-fade-in split created a brief zero-gain gap
            // between taps, which could sound like a metallic interruption.
            // Keep the same smooth transition curve used for continuous changes.
            oldTapGain = 1f - transitionBlend
            newTapGain = transitionBlend
            val delayedForFeedback =
                oldFeedbackTap * oldTapGain + newFeedbackTap * newTapGain
            val delayed = oldOutputTap * oldTapGain + newOutputTap * newTapGain
            if (delayTransitionPosition < delayTransitionLength) {
                delayTransitionPosition++
            } else {
                delayTransitionFromSamples = delayTransitionToSamples
                delayDivisionSwitch = false
            }
            // Signed phase trim affects only the audible read tap. Feedback uses
            // the unshifted tap, preserving the exact selected repeat interval.
            if(neutralVoicing!=0) {
                delayToneState=delayed
                delayFeedbackToneState=delayedForFeedback
            } else {
                delayToneState += smoothedDelayToneAlpha * (delayed - delayToneState)
                delayFeedbackToneState += smoothedDelayFeedbackToneAlpha * (delayedForFeedback - delayFeedbackToneState)
            }

            val safeWriteIndex = Math.floorMod(delayWriteIndex, delayBuffer.size)
            // When Delay is OFF, do not accept new input or feed the feedback
            // loop. The OFF transition requests an 8 ms fade, then clears this
            // history; while OFF the read clock may advance but the buffer is
            // never rewritten or regenerated.
            if (delayEnabled) {
                val delayInput = if (mode == 2 && neutralVoicing==0) {
                    val highPassed = dubSendHighPassAlpha *
                        (dubSendHighPassY + x - dubSendHighPassX)
                    dubSendHighPassX = x
                    dubSendHighPassY = highPassed
                    highPassed
                } else {
                    x
                }
                val feedbackContribution = if (mode == 2 && neutralVoicing==0) {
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
                delayBuffer[safeWriteIndex] =
                    delayInput * smoothedDelayInputGain + feedbackContribution
                if(probe!=null || fbProbe!=null || repeats!=null) probeInput=delayInput * smoothedDelayInputGain
            }
            if(probe!=null) probe.write(probeInput)
            if(repeats!=null && probeStages!=null) {
                repeats.tick(probeInput,newOutputPosition,trace?.feedbackNext?.get(i) ?: delayTransitionToSamples,
                    if(delayEnabled) smoothedDelayFeedback else 0f,newOutputTap,probeStages,i*5)
            }
            if(fbProbe!=null && probeStages!=null) {
                fbProbe.tick(probeInput,newOutputPosition,trace?.feedbackOld?.get(i) ?: delayTransitionFromSamples,
                    trace?.feedbackNext?.get(i) ?: delayTransitionToSamples,transitionBlend,
                    if(delayEnabled) smoothedDelayFeedback else 0f,smoothedDelayFeedbackToneAlpha,newOutputTap,probeStages,i*5)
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
                    delayWriteIndex = 0
                    delayToneState = 0f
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
            val originalDelayReturn = delayToneState * smoothedDelayMix * 1.28f *
                smoothedDelayOutputGain * delayResetGain
            returnPad = if (headroomTest) maxOf(0.25f, returnPad-returnPadStep) else minOf(1f, returnPad+returnPadStep)
            val delayReturn = originalDelayReturn * returnPad

            // Restore Build 907's proven independent return limiters.
            // Each limiter responds only to its own effect; Delay peaks cannot duck Reverb.
            val reverbMagnitude = abs(reverbReturn)
            val reverbTarget = if (reverbMagnitude > 0.90f) 0.90f / reverbMagnitude else 1f
            reverbLimiter = if (reverbTarget < reverbLimiter) reverbTarget
                else reverbLimiter + (1f - reverbLimiter) * 0.002f

            // S: account for makeup in the existing limiter detector. Keep
            // all loop coefficients, input gain and quiet return gain identical to R.
            val makeupTarget = if (extraMakeupTest && makeupTest) extraMakeupTarget else if (makeupTest) 2f else 1f
            returnMakeup = if (returnMakeup < makeupTarget) minOf(makeupTarget,returnMakeup+returnMakeupStep) else maxOf(makeupTarget,returnMakeup-returnMakeupStep)
            val delayMagnitude = abs(delayReturn)
            val detector = if(neutralVoicing==4) delayMagnitude*returnMakeup else delayMagnitude
            val ceiling = if(neutralVoicing==4) 0.88f else 0.90f
            val delayTargetGain = if (detector > ceiling) ceiling / detector else 1f
            delayLimiter = if (delayTargetGain < delayLimiter) delayTargetGain
                else if(neutralVoicing==4) minOf(delayTargetGain,delayLimiter + (1f-delayLimiter)*0.002f)
                else delayLimiter + (1f - delayLimiter) * 0.002f

            observedMinGain = minOf(observedMinGain, delayLimiter)
            if(delayLimiter < 0.999f) observedLimited++
            observedPrePeak = maxOf(observedPrePeak, delayMagnitude)
            // Keep the original final safety boundary, including the reverb sum.
            val combinedReturn = reverbReturn * reverbLimiter + if(reverbOnly)0f else delayReturn * delayLimiter * returnMakeup
            if(abs(combinedReturn)>0.90f) observedSafetySamples++
            val safe = combinedReturn.coerceIn(-0.90f, 0.90f)
            stageProbe?.let { stages ->
                if(readProbe!=null || feedbackProbe!=null || repeatProbe!=null) { /* already sampled at the actual read head */ }
                else if(stageProbeUpstream) {
                    val j=i*5
                    stages[j]=source
                    stages[j+1]=x
                    stages[j+2]=newOutputTap
                    stages[j+3]=delayed
                    stages[j+4]=delayToneState
                } else {
                    val j=i*3
                    stages[j]=delayReturn
                    stages[j+1]=delayReturn*delayLimiter
                    stages[j+2]=combinedReturn
                }
            }
            output[i] = (safe * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
    }
}


// Passive comparison of one exact stereo excerpt. Stages are captured at the
// existing DSP boundaries, no altered output, no latency estimate or dry mix.
// All playback variants share the same RMS, limited by the highest crest factor.
internal class ReturnStageAudition(val rate:Int,val totalFrames:Int,val key:String="",val upstream:Boolean=false,val bufferProbe:Boolean=false,val feedbackTest:Boolean=false,val repeatTest:Boolean=false,val overlapTest:Boolean=false,val phaseTest:Boolean=false) {
    init { require(!phaseTest || overlapTest) }
    init { require(!overlapTest || repeatTest) }
    init { require(rate>0 && totalFrames>0 && (!feedbackTest || upstream && !bufferProbe && !repeatTest) && (!repeatTest || upstream && !bufferProbe)) }
    // Allocate on capture request (UI), not the realtime processing thread.
    val feedbackLeft=if(feedbackTest) FeedbackReadProbe(rate*34) else null
    val feedbackRight=if(feedbackTest) FeedbackReadProbe(rate*34) else null
    val repeatLeft=if(repeatTest) RepeatSumProbe(rate*40,rate,overlapTest,phaseTest) else null
    val repeatRight=if(repeatTest) RepeatSumProbe(rate*40,rate,overlapTest,phaseTest) else null
    private val stride=if(upstream) 5 else 3
    val variants=if(upstream) 5 else 4
    private val data=FloatArray(totalFrames*2*stride)
    private var frames=0
    private var warmup=if(feedbackTest || repeatTest) rate*40 else if(bufferProbe) rate*18 else 0
    fun offer(left:FloatArray,right:FloatArray,count:Int):Boolean {
        require(count>=0 && count*stride<=left.size && count*stride<=right.size)
        val skip=minOf(warmup,count);warmup-=skip
        for(i in skip until minOf(count,skip+totalFrames-frames)) {
            val src=i*stride; val dst=frames*stride*2
            for(j in 0 until stride) { data[dst+j]=left[src+j];data[dst+stride+j]=right[src+j] }
            frames++
        }
        return frames==totalFrames
    }
    private fun sample(i:Int,kind:Int):Float {
        if(upstream) return data[i*stride+kind]
        val x=data[i*stride+minOf(kind,2)]
        return if(kind==3) x.coerceIn(-0.90f,0.90f) else x
    }
    private fun stats(kind:Int):Pair<Double,Double> {
        var energy=0.0;var peak=0.0
        for(i in 0 until totalFrames*2) {
            val x=sample(i,kind).toDouble()
            energy+=x*x;peak=maxOf(peak,abs(x))
        }
        return Pair(sqrt(energy/(totalFrames*2)),peak)
    }
    fun gains():DoubleArray {
        check(frames==totalFrames)
        val st=Array(variants){stats(it)}
        var target=0.18
        for((rms,peak) in st) if(peak>1e-8) target=minOf(target,0.85*rms/peak)
        return DoubleArray(variants){i-> if(st[i].first>1e-8) target/st[i].first else 0.0}
    }
    fun render(kind:Int,edgeFade:Boolean=true):ShortArray {
        require(kind in 0 until variants); val g=gains()[kind];val fade=maxOf(1,rate/200)
        return ShortArray(totalFrames*2){i->
            val frame=i/2
            val env=if(edgeFade) minOf(1.0,frame.toDouble()/fade,(totalFrames-1-frame).toDouble()/fade) else 1.0
            (sample(i,kind)*g*env*32767.0).roundToInt().coerceIn(-32768,32767).toShort()
        }
    }
    fun counts():LongArray {
        check(frames==totalFrames && !upstream)
        var limited=0L;var actualClip=0L;var nClip=0L;var oClip=0L
        val oGain=(2.0*10.0.pow(3.0/20.0)).toFloat()
        for(i in 0 until totalFrames*2) {
            val before=sample(i,0); val after=sample(i,1)
            if(abs(before)>1e-7f && abs(after)<abs(before)*0.999f) limited++
            if(abs(sample(i,2))>0.90f) actualClip++
            if(abs(after*2f)>0.90f) nClip++
            if(abs(after*oGain)>0.90f) oClip++
        }
        return longArrayOf(limited,actualClip,nClip,oClip)
    }
    fun summary():String {
        if(phaseTest) {
            check(frames==totalFrames)
            return "1 somma originale 4 eco; 2 all-pass completo di riferimento; 3 all-pass solo banda sotto 700 Hz; 4 all-pass solo banda 700-3500 Hz; 5 all-pass solo banda sopra 3500 Hz. Bande complementari a transizione graduale, non muri ideali. Stessi ritardi e coefficiente 0.55, prima eco invariata. Ascolto a RMS uguale. Nessuna modifica al percorso live."
        }
        if(overlapTest) {
            check(frames==totalFrames)
            return "1 eco singola; 2 somma originale di quattro eco; 3 micro-offset solo sulle eco 2-4 (1 / 2.5 / 4 ms); 4 all-pass solo sulle eco 2-4; 5 attenuazione adattiva della coda quando correlata alla prima eco. Stesso livello RMS in ascolto. Prima eco e coordinate del clock identiche. Il quinto trattamento puo ridurre il livello reale della coda; non e ancora una modifica di produzione."
        }
        if(repeatTest) {
            check(frames==totalFrames)
            return "1 prima eco isolata; 2 seconda eco isolata; 3 somma di due eco; 4 somma di quattro eco. Tutte senza ricircolo e con le attenuazioni del FEEDBACK. 5 buffer reale ricorsivo. Le eco finite usano il periodo fissato all'inizio e la lettura udibile corrente."
        }
        if(feedbackTest) {
            check(frames==totalFrames)
            return "1-4 circuiti indipendenti LONG, stessa sorgente, guadagno feedback e lettura udibile. Cambiano solo coordinate e filtro della rigenerazione. 5 buffer reale, con storia precedente. Il feedback fisso usa il periodo all'inizio della prova."
        }
        if(bufferProbe) {
            check(frames==totalFrames)
            return "1 sorgente; 2-4 buffer indipendente senza feedback; 5 buffer reale con feedback. Nessuna modifica al percorso audio. Il ritardo fisso e quello mobile possono riprodurre punti diversi del brano."
        }
        if(upstream) {
            check(frames==totalFrames)
            var delta=0.0;var raw=0.0;var changed=0L
            for(i in 0 until totalFrames*2) {
                val a=sample(i,2).toDouble();val b=sample(i,3).toDouble()
                val d=a-b;delta+=d*d;raw+=a*a
                if(abs(d)>1e-5) changed++
            }
            val ratio=if(raw>1e-12) sqrt(delta/raw) else 0.0
            return java.lang.String.format(java.util.Locale.US,"Lettura singola vs miscela: differenza RMS %.2f%%, campioni diversi %.2f%%.\\nSorgente e SEND sono contemporanei; il buffer contiene audio precedente.",ratio*100,changed*100.0/(totalFrames*2)).replace("\\n","\n")
        }
        val c=counts();val denom=totalFrames*2.0
        val peaks=Array(4){stats(it).second}
        return java.lang.String.format(java.util.Locale.US,
            "Limiter interno: %.3f%%\nTaglio finale reale: %.3f%%\nTaglio previsto N: %.3f%% / O: %.3f%% (solo Delay)\nPicchi pre/post limiter e pre/post taglio: %.3f / %.3f / %.3f / %.3f",
            c[0]*100/denom,c[1]*100/denom,c[2]*100/denom,c[3]*100/denom,peaks[0],peaks[1],peaks[2],peaks[3])
    }
}

// Feed-forward reference, never routed to the live output. Same SEND/input gain,
// independent write history and the exact existing audible read coordinates.
// A fixed integer tap and a moving integer tap isolate head movement from
// fractional interpolation. Only the original historical ring regenerates.
internal class BufferReadProbe(size:Int) {
    private val ring=FloatArray(size)
    private var writeIndex=0
    private var fixed=0
    fun write(x:Float) {
        ring[writeIndex]=x
        if(++writeIndex==ring.size)writeIndex=0
    }
    fun read(delay:Float,source:Float,actual:Float,stages:FloatArray,j:Int) {
        val d=delay.coerceIn(1f,(ring.size-2).toFloat())
        if(fixed==0)fixed=d.roundToInt()
        val nearest=d.roundToInt()
        var pos=(writeIndex.toDouble()-d.toDouble())%ring.size.toDouble()
        if(pos<0.0)pos+=ring.size.toDouble()
        val a=pos.toInt().coerceIn(0,ring.size-1)
        val b=if(a==ring.size-1)0 else a+1
        val fraction=(pos-a.toDouble()).toFloat().coerceIn(0f,1f)
        stages[j]=source
        stages[j+1]=ring[Math.floorMod(writeIndex-fixed,ring.size)]
        stages[j+2]=ring[Math.floorMod(writeIndex-nearest,ring.size)]
        stages[j+3]=ring[a]+(ring[b]-ring[a])*fraction
        stages[j+4]=actual
    }
}

// Factorial test of feedback coordinates and feedback filtering. The four
// private rings never feed production audio. Same live SEND, coefficient and
// audible tap for every lane. LONG only: no DUB-specific feedback coloration.
internal class FeedbackReadProbe(private val size:Int) {
    init { require(size>=4) }
    private val rings=Array(4){FloatArray(size)}
    private val filter=FloatArray(4)
    private var write=0
    private var fixed=0f
    private fun read(ring:FloatArray,delay:Float):Float {
        val d=delay.coerceIn(1f,(size-2).toFloat())
        var pos=(write.toDouble()-d.toDouble())%size.toDouble()
        if(pos<0.0)pos+=size.toDouble()
        val a=pos.toInt().coerceIn(0,size-1)
        val b=if(a==size-1)0 else a+1
        val fraction=(pos-a.toDouble()).toFloat().coerceIn(0f,1f)
        return ring[a]+(ring[b]-ring[a])*fraction
    }
    fun tick(input:Float,audible:Float,old:Float,next:Float,blend:Float,gain:Float,alpha:Float,actual:Float,stages:FloatArray,j:Int) {
        if(fixed==0f)fixed=next.coerceIn(1f,(size-2).toFloat())
        val fb=gain.coerceIn(0f,0.90f)
        for(k in 0..3) {
            val ring=rings[k]
            stages[j+k]=read(ring,audible)
            val delayed=if(k<2)read(ring,fixed) else read(ring,old)*(1f-blend)+read(ring,next)*blend
            val regen=if(k%2==1) {
                filter[k]+=alpha*(delayed-filter[k])
                filter[k]
            } else delayed
            ring[write]=input+regen*fb
        }
        stages[j+4]=actual
        if(++write==size)write=0
    }
}

// Feed-forward finite echo train. Each tap reads only the original injected
// SEND. No recursive writes, feedback filters or new clock. Compare the
// individual echoes against their linear superposition at matched RMS.
internal class RepeatSumProbe(private val size:Int,private val rate:Int=48000,private val overlap:Boolean=false,private val phaseCompare:Boolean=false) {
    init { require(size>=8) }
    private val ring=FloatArray(size)
    private var write=0
    private var period=0f
    private val phaseB=if(overlap) EchoPhaseAllpass(maxOf(1,(rate*0.0007).roundToInt())) else null
    private val phaseC=if(overlap) EchoPhaseAllpass(maxOf(1,(rate*0.0013).roundToInt())) else null
    private val phaseD=if(overlap) EchoPhaseAllpass(maxOf(1,(rate*0.0021).roundToInt())) else null
    private val phaseVariants=if(phaseCompare) EchoPhaseVariants(rate) else null
    private val coherenceStep=(1.0-exp(-1.0/(rate*0.060))).toFloat()
    private var anchorEnergy=0f
    private var tailEnergy=0f
    private var crossEnergy=0f
    private var tailGain=1f
    private fun read(delay:Float):Float {
        // Never silently replace a too-long tap with a shorter delay.
        if(delay<1f || delay>(size-2).toFloat())return 0f
        var pos=(write.toDouble()-delay.toDouble())%size.toDouble()
        if(pos<0.0)pos+=size.toDouble()
        val a=pos.toInt().coerceIn(0,size-1)
        val b=if(a==size-1)0 else a+1
        val fraction=(pos-a.toDouble()).toFloat().coerceIn(0f,1f)
        return ring[a]+(ring[b]-ring[a])*fraction
    }
    fun tick(input:Float,audible:Float,feedbackPeriod:Float,gain:Float,actual:Float,stages:FloatArray,j:Int) {
        if(period==0f)period=feedbackPeriod.coerceAtLeast(1f)
        val g=gain.coerceIn(0f,0.90f)
        val a=read(audible)
        val b=read(audible+period)*g
        val c=read(audible+2f*period)*g*g
        val d=read(audible+3f*period)*g*g*g
        stages[j]=a
        if(phaseCompare) {
            stages[j]=a+b+c+d
            stages[j+1]=a+phaseB!!.tick(b)+phaseC!!.tick(c)+phaseD!!.tick(d)
            phaseVariants!!.tick(a,b,c,d,stages,j+2)
        } else if(overlap) {
            val tail=b+c+d
            stages[j+1]=a+tail
            stages[j+2]=a+read(audible+period+rate*0.001f)*g+
                read(audible+2f*period+rate*0.0025f)*g*g+
                read(audible+3f*period+rate*0.004f)*g*g*g
            stages[j+3]=a+phaseB!!.tick(b)+phaseC!!.tick(c)+phaseD!!.tick(d)
            anchorEnergy+=(a*a-anchorEnergy)*coherenceStep
            tailEnergy+=(tail*tail-tailEnergy)*coherenceStep
            crossEnergy+=(a*tail-crossEnergy)*coherenceStep
            val correlation=(abs(crossEnergy)/sqrt(maxOf(1e-12f,anchorEnergy*tailEnergy))).coerceIn(0f,1f)
            val target=(1f-0.65f*((correlation-0.25f)/0.75f).coerceIn(0f,1f))
            // Silence leaves the tail unattenuated; no new gating of the first echo.
            val desired=if(anchorEnergy<1e-7f || tailEnergy<1e-7f)1f else target
            tailGain+=(desired-tailGain)*coherenceStep
            stages[j+4]=a+tail*tailGain
        } else {
            stages[j+1]=b
            stages[j+2]=a+b
            stages[j+3]=a+b+c+d
            stages[j+4]=actual
        }
        ring[write]=input
        if(++write==size)write=0
    }
}

// Unity-magnitude causal all-pass: different phase responses on later echoes,
// never on the first beat-locked tap. For diagnostics only.
internal class EchoPhaseAllpass(delay:Int,private val coefficient:Float=0.55f) {
    init { require(abs(coefficient)<1f) }
    private val history=FloatArray(delay.coerceAtLeast(1))
    private var cursor=0
    fun tick(x:Float):Float {
        val delayed=history[cursor]
        val y=delayed-coefficient*x
        history[cursor]=x+coefficient*y
        if(++cursor==history.size)cursor=0
        return y
    }
}

// Three complementary bands. The original tap stays intact except for the
// phase change of the selected band. All three corrections add up to the
// broadband all-pass correction, with the same delay and coefficient.
internal class EchoBandPhase(rate:Int,delay:Int) {
    private val loStep=(1.0-exp(-2.0*Math.PI*minOf(700.0,rate*0.45)/rate)).toFloat()
    private val hiStep=(1.0-exp(-2.0*Math.PI*minOf(3500.0,rate*0.48)/rate)).toFloat()
    private var low=0f
    private var lowHigh=0f
    private val loAP=EchoPhaseAllpass(delay)
    private val midAP=EchoPhaseAllpass(delay)
    private val hiAP=EchoPhaseAllpass(delay)
    var loDelta=0f
        private set
    var midDelta=0f
        private set
    var hiDelta=0f
        private set
    fun tick(x:Float) {
        low+=loStep*(x-low)
        lowHigh+=hiStep*(x-lowHigh)
        val mid=lowHigh-low
        val high=x-lowHigh
        loDelta=loAP.tick(low)-low
        midDelta=midAP.tick(mid)-mid
        hiDelta=hiAP.tick(high)-high
    }
}
internal class EchoPhaseVariants(rate:Int) {
    private val b=EchoBandPhase(rate,maxOf(1,(rate*0.0007).roundToInt()))
    private val c=EchoBandPhase(rate,maxOf(1,(rate*0.0013).roundToInt()))
    private val d=EchoBandPhase(rate,maxOf(1,(rate*0.0021).roundToInt()))
    fun tick(a:Float,b:Float,c:Float,d:Float,out:FloatArray,j:Int) {
        this.b.tick(b);this.c.tick(c);this.d.tick(d)
        val raw=a+b+c+d
        out[j]=raw+this.b.loDelta+this.c.loDelta+this.d.loDelta
        out[j+1]=raw+this.b.midDelta+this.c.midDelta+this.d.midDelta
        out[j+2]=raw+this.b.hiDelta+this.c.hiDelta+this.d.hiDelta
    }
}


// JNI only loads in native mode; existing JVM tests remain runnable.
internal object LabSoundNative {
    init { System.loadLibrary("frequalizer_labsound") }
    external fun create(rate:Int):Long
    external fun destroy(handle:Long)
    external fun render(handle:Long,input:ShortArray,output:ShortArray,count:Int,old:FloatArray,next:FloatArray,blend:FloatArray,feedbackAge:FloatArray,enabled:Boolean,mode:Int,mix:Int,fb:Int,tone:Int,low:Boolean,mid:Boolean,high:Boolean,reset:Boolean,division:Int)
}

// Native route: only established phase arithmetic; no PCM, filters or echo buffers.
internal object ContinuousTimeRange {
    const val MIN_MS = 20f
    const val MAX_MS = 24000f
    // More physical encoder travel for the useful slow range (0.5–4 s).
    // Piecewise log interpolation is continuous at the knots, not quantized.
    // Reference: deckbridge SendReturn documents 20–200 ms Short and
    // 150–1200 ms Long as its own emulation ranges, not factory coefficients.
    // Independent extended profiles: keep both endpoints, slow end and Dub
    // unchanged; give distinct native-style operating zones more dial travel.
    private val dubTimes = floatArrayOf(MIN_MS,125f,500f,4000f,MAX_MS)
    private val dubPositions = floatArrayOf(0f,20f,40f,85f,100f)
    private val shortTimes = floatArrayOf(MIN_MS,70f,200f,4000f,MAX_MS)
    private val shortPositions = floatArrayOf(0f,20f,40f,85f,100f)
    private val longTimes = floatArrayOf(MIN_MS,150f,1200f,4000f,MAX_MS)
    private val longPositions = floatArrayOf(0f,20f,60f,85f,100f)
    private fun timesFor(mode:Int)=when(mode){0->shortTimes;1->longTimes;else->dubTimes}
    private fun positionsFor(mode:Int)=when(mode){0->shortPositions;1->longPositions;else->dubPositions}
    fun milliseconds(percent:Float,mode:Int=2):Float {
        val times=timesFor(mode)
        val positions=positionsFor(mode)
        val p=percent.coerceIn(0f,100f)
        val i=(0..3).first { p<=positions[it+1] }
        val f=(p-positions[i])/(positions[i+1]-positions[i])
        return (times[i]*kotlin.math.exp(kotlin.math.ln((times[i+1]/times[i]).toDouble())*f)).toFloat().coerceIn(MIN_MS,MAX_MS)
    }
    fun percent(ms:Float,mode:Int=2):Float {
        val times=timesFor(mode)
        val positions=positionsFor(mode)
        val m=ms.coerceIn(MIN_MS,MAX_MS)
        val i=(0..3).first { m<=times[it+1] }
        val f=kotlin.math.ln((m/times[i]).toDouble())/kotlin.math.ln((times[i+1]/times[i]).toDouble())
        return (positions[i]+(positions[i+1]-positions[i])*f).toFloat().coerceIn(0f,100f)
    }
}

internal class NativeFxTiming(private val sampleRate: Int, private val continuousTime: Boolean = false) {
    private val capacity = sampleRate * 34
    private val beats = floatArrayOf(1f/16f,1f/8f,1f/4f,1f/2f,3f/4f,1f,2f,4f,8f,16f)
    private var smoothedFxPhaseOffsetSamples = 0f
    private var delayTransitionFromSamples = sampleRate * .5f
    private var delayTransitionToSamples = sampleRate * .5f
    private var delayTransitionPosition = 0
    private var fixedPhaseHandoff = false
    private var previousHandoffPhaseSamples = 0f
    private var activeDelayDivision = -1
    private var activeDelayMode = -1
    private var delayTransitionLength = (sampleRate * .012f).toInt().coerceAtLeast(1)
    private var delayDivisionSwitch = false
    private var delayTargetCandidateSamples = sampleRate * .5f
    private var delayTargetStableSamples = 0
    private val delayTargetStabilitySamples = (sampleRate * .075f).toInt().coerceAtLeast(1)
    private val resetFadeSamples = (sampleRate * .008f).toInt().coerceAtLeast(1)
    private var resetRemaining = 0
    fun installedDivision():Int = activeDelayDivision
    fun phaseMs():Float = smoothedFxPhaseOffsetSamples * 1000f / sampleRate
    fun render(trace:RawTapTrace,count:Int,delayBpm:Float,delayDivision:Int,delayManualMode:Boolean,
               delayManualTimeMs:Float,delayMode:Int,delaySyncOffsetMs:Float,fxPhaseOffsetMs:Float,reset:Boolean) {
        if(reset)resetRemaining=resetFadeSamples
        val beatFraction=beats[delayDivision.coerceIn(0,9)]
        val requestedMode=delayMode.coerceIn(0,2)
        if(activeDelayMode == -1)activeDelayMode=requestedMode
        val mode=if(delayDivisionSwitch) activeDelayMode else requestedMode
        val modeChanged=mode!=activeDelayMode
        val beatPeriodMs = 60000f / delayBpm.coerceIn(60f, 180f)
        // Output-latency phase correction is expressed in the selected FX
        // cycle for every division. Wrap to the nearest equivalent phase rather
        // than clamping long subdivisions or leaving short ones uncorrected.
        val manualMin = if (continuousTime) ContinuousTimeRange.MIN_MS else 30f
        val manualMax = if (continuousTime) ContinuousTimeRange.MAX_MS else if (mode == 0) 500f else 8000f
        val fxPhasePeriodMs = if (delayManualMode) delayManualTimeMs.coerceIn(manualMin, manualMax) else beatPeriodMs * beatFraction
        var divisionSyncOffsetMs = delaySyncOffsetMs % fxPhasePeriodMs
        if (divisionSyncOffsetMs > fxPhasePeriodMs * 0.5f) divisionSyncOffsetMs -= fxPhasePeriodMs
        if (divisionSyncOffsetMs < -fxPhasePeriodMs * 0.5f) divisionSyncOffsetMs += fxPhasePeriodMs
        val requestedDelayMs = if (delayManualMode) {
            delayManualTimeMs.coerceIn(manualMin, manualMax)
        } else {
            beatPeriodMs * beatFraction + divisionSyncOffsetMs
        }
        val targetDelaySamples = (sampleRate * requestedDelayMs / 1000f)
            .coerceIn(1f, (capacity - 2).toFloat())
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
        val causalLongBeat = (continuousTime && delayManualMode) || (!delayManualMode && delayDivision >= 5)
        val boundedPhaseMs = if (causalLongBeat) {
            fxPhaseOffsetMs.coerceIn(
                1000f / sampleRate - requestedDelayMs,
                (capacity - 2) * 1000f / sampleRate - requestedDelayMs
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
                activeDelayMode = mode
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
            // Manual encoder is responsive during movement; each installed tap
            // still completes its stationary crossfade before the next change.
            val intervalChanged = ((continuousTime && delayManualMode) || delayTargetStableSamples >= delayTargetStabilitySamples) &&
                abs(targetDelaySamples - delayTransitionToSamples) > targetJitterSamples
            // Long-beat phase changes use two stationary audible taps as well.
            // Never slew a read pointer through recorded music.
            val longPhaseChanged = causalLongBeat &&
                abs(targetFxPhaseOffsetSamples - smoothedFxPhaseOffsetSamples) >= 4f
            if (!delayDivisionSwitch && (intervalChanged || longPhaseChanged)) {
                delayTransitionFromSamples = delayTransitionToSamples
                // A tempo/phase adjustment within one division is not a new
                // feedback session. Both taps may use the same history.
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


        for(i in 0 until count){
            if (!causalLongBeat && !fixedPhaseHandoff) {
                smoothedFxPhaseOffsetSamples +=
                    (targetFxPhaseOffsetSamples - smoothedFxPhaseOffsetSamples) * fxPhaseDelaySmoothing
            }
            val phaseOffsetSamples = smoothedFxPhaseOffsetSamples
            val transitionProgress = (delayTransitionPosition.toFloat() / delayTransitionLength).coerceIn(0f, 1f)
            val transitionBlend = transitionProgress * transitionProgress * (3f - 2f * transitionProgress)

            val oldPhaseSamples=if(fixedPhaseHandoff)previousHandoffPhaseSamples else phaseOffsetSamples
            trace.old[i]=(delayTransitionFromSamples+oldPhaseSamples).coerceIn(1f,(capacity-2).toFloat())
            trace.next[i]=(delayTransitionToSamples+phaseOffsetSamples).coerceIn(1f,(capacity-2).toFloat())
            trace.blend[i]=transitionBlend
            trace.feedbackOld[i]=delayTransitionFromSamples
            trace.feedbackNext[i]=delayTransitionToSamples
            if(delayTransitionPosition<delayTransitionLength)delayTransitionPosition++
            else{
                delayTransitionFromSamples=delayTransitionToSamples
                delayDivisionSwitch=false
                fixedPhaseHandoff=false
            }
            if(resetRemaining>0 && --resetRemaining==0){
                smoothedFxPhaseOffsetSamples=targetFxPhaseOffsetSamples
                delayTransitionFromSamples=targetDelaySamples
                delayTransitionToSamples=targetDelaySamples
                delayTransitionPosition=delayTransitionLength
                delayDivisionSwitch=false
                fixedPhaseHandoff=false
                activeDelayDivision=requestedDivision
                delayTargetCandidateSamples=targetDelaySamples
                delayTargetStableSamples=0
            }
        }
        if(count>0)trace.lastTap=trace.next[count-1]
    }
}

// Exact historical FDN reverb, isolated from all Delay/Echo buffers and controls.
internal class NativeReverbOnly(private val sampleRate:Int) {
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

    private class LinkwitzRileySplit(sampleRate: Int, cutoffHz: Float) {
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
    private var smoothedSend = 0f
    private val reverbPreDelayBuffer = FloatArray(sampleRate * 2)
    private var reverbPreDelayWriteIndex = 0
    private var smoothedReverbPreDelaySamples = 0f
    private var smoothedReverbFilterHz = 14000f
    // The FILTER control also damps the recirculating FDN tail, not just its input.
    // This one-pole coefficient maps the selected cutoff to a stable feedback low-pass.
    private var smoothedReverbDamping = exp((-2.0 * PI * 14000.0 / sampleRate).toFloat())

    // Independent crossover instances for the Reverb spectral selectors.
    private val reverbLowMidSplit = LinkwitzRileySplit(sampleRate, 250f)
    private val reverbMidHighSplit = LinkwitzRileySplit(sampleRate, 2500f)
    private val reverbBandSmoothing = (1.0 - exp(-1.0 / (sampleRate * 0.035))).toFloat()
    private var smoothedReverbLow = 1f
    private var smoothedReverbMid = 1f
    private var smoothedReverbHigh = 1f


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


    // Independent unity-gain soft knee in the diffuse FDN loop. Below the
    // knee the established decay is unchanged; do not tempo-sync the reverb.
    private fun softRegeneration(x: Float): Float {
        val a = abs(x)
        if (a <= .58f) return x
        val u = ((a - .58f) / .26f).coerceAtMost(3f)
        val u2 = u * u
        val y = .58f + .26f * (u * (27f + u2) / (27f + 9f * u2))
        return if (x < 0f) -y else y
    }

    fun process(input:ShortArray,output:ShortArray,count:Int,mixPercent:Int,freeze:Boolean,inputEnabled:Boolean,
                reverbLowEnabled:Boolean,reverbMidEnabled:Boolean,reverbHighEnabled:Boolean,
                reverbFeedbackPercent:Int,reverbDecayPercent:Int,reverbColorPercent:Int) {
        val sendTarget=if(inputEnabled)mixPercent.coerceIn(0,100)/100f else 0f
        val sendSmoothing=(1.0-exp(-1.0/(sampleRate*.012))).toFloat().coerceIn(.000001f,1f)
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


        for(i in 0 until count){
            val source=input[i]/32768f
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
                lines[n].write(excitation * inputPattern[n] + softRegeneration(matrix[n] * feedback))
            }

            wet *= 0.375f
            for (diffuser in outputDiffusers) wet = diffuser.tick(wet)


            val reverbReturn=wet*1.55f
            val reverbMagnitude=abs(reverbReturn)
            val reverbTarget=if(reverbMagnitude>.90f).90f/reverbMagnitude else 1f
            reverbLimiter=if(reverbTarget<reverbLimiter)reverbTarget else reverbLimiter+(1f-reverbLimiter)*.002f
            val safe=(reverbReturn*reverbLimiter).coerceIn(-.90f,.90f)
            output[i]=(safe*32767f).toInt().coerceIn(-32768,32767).toShort()
        }
    }
}
