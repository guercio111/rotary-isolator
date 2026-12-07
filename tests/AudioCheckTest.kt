package com.example.rotaryisolator
import kotlin.math.*
fun main() {
    val n=2048
    val a=ShortArray(n*2){i->(12000*sin(2*PI*1000*(i/2)/48000)).toInt().toShort()}
    val calc=AudioCheck.Analyzer(n,48000)
    val same=calc.measure(a,a)
    check(abs(same.correlation-1)<1e-9)
    check(abs(same.sumRms-same.dryRms-6.0206)<0.001)
    check(abs(same.bands[2]-3.0103)<0.001)
    val opposite=calc.measure(a,ShortArray(a.size){(-a[it].toInt()).toShort()})
    check(abs(opposite.correlation+1)<1e-9 && opposite.sumPeak < -100)
    check(opposite.bands[2]< -100)
    val high=ShortArray(n*2){24000}
    check(calc.measure(high,high).over==1.0)
    val zero=calc.measure(a,ShortArray(a.size))
    check(zero.correlation.isNaN() && abs(zero.sumRms-zero.dryRms)<1e-9)
    // Verify observer on/off leaves PCM exactly identical with independent engines.
    val p=StereoFxProcessor(48000, historicalSelectableSend=true, restored1506Audio=true)
    val q=StereoFxProcessor(48000, historicalSelectableSend=true, restored1506Audio=true)
    val dry=a.copyOf(2048);val x=ShortArray(2048);val y=ShortArray(2048)
    for (i in 0 until 80) {
        p.beginAudioCheck(true)
        q.beginAudioCheck(false)
        p.process(dry,x,1024,0,50,20,20000,false,false,300,100,120f,true,300,2,500f,false,1,90,50,false,true,true)
        q.process(dry,y,1024,0,50,20,20000,false,false,300,100,120f,true,300,2,500f,false,1,90,50,false,true,true)
        check(x.contentEquals(y)) {"observer changed PCM at block "+i}
    }
    // Bypass must remove the dynamic gain, preserve delay processing, and
    // remain within the protected output ceiling. Exercise each mode.
    for (mode in listOf(1,2,0)) {
        p.setLimiterTestMode(mode)
        for (i in 0 until 40) {
            p.beginAudioCheck(true)
            p.process(dry,x,1024,0,50,20,20000,false,false,300,100,120f,true,300,2,500f,false,1,90,50,false,true,true)
            check(x.all { abs(it.toInt())<=29491 })
            if(mode==2 && i>2) check(p.observedMinGain()==1f && p.observedFraction(1024)==0f)
        }
    }
    // Raw reference: distinct channels, exact integer delay and fixed gain.
    val raw=RawSingleTap(48000)
    raw.start(5)
    val rawInput=ShortArray(40){ i -> ((i+1)*731*(if(i%2==0) 1 else -1)).toShort() }
    val rawOutput=ShortArray(40)
    raw.process(rawInput,rawOutput,20,true,100)
    for(i in rawOutput.indices) {
        val expected=if(i<10) 0 else (rawInput[i-10]*0.89125094f).toInt()
        check(rawOutput[i].toInt()==expected) {"RAW mismatch at "+i}
    }
    raw.start(5)
    raw.process(rawInput,rawOutput,20,false,100)
    check(rawOutput.all{it==0.toShort()})
    // C/D are bit-identical when all bands are selected, with the same tap.
    val c=RawSingleTap(48000); val d=RawSingleTap(48000)
    c.start(5); d.start(5)
    val co=ShortArray(40); val dout=ShortArray(40)
    c.process(rawInput,co,20,true,100)
    d.process(rawInput,dout,20,true,100,true,true,true,true)
    check(co.contentEquals(dout))
    // Measure band selector after settling, using the real production LR4.
    fun bandRms(hz: Double): Double {
        val selector=RawBandSelector(48000)
        var energy=0.0
        for(i in 0 until 48000) {
            val value=selector.tick(sin(2*PI*hz*i/48000).toFloat(),false,true,true)
            if(i>=24000) energy+=value*value
        }
        return sqrt(energy/24000)
    }
    check(bandRms(50.0)<0.01)
    check(bandRms(1000.0)>0.65)
    // Dynamic trace: integer stationary E equals D, including crossover.
    val fixed=RawSingleTap(48000); val dynamic=RawSingleTap(48000)
    fixed.start(5); dynamic.start(5)
    val trace=RawTapTrace(20)
    trace.old.fill(5f);trace.next.fill(5f);trace.blend.fill(1f)
    fixed.process(rawInput,co,20,true,100,true,false,true,true)
    dynamic.process(rawInput,dout,20,true,100,true,false,true,true,trace)
    check(co.contentEquals(dout))
    // Fractional + dual-tap blend on two distinct PCM channels.
    dynamic.start(5)
    trace.old.fill(2f);trace.next.fill(4.5f);trace.blend.fill(0.25f)
    dynamic.process(rawInput,dout,20,true,100,true,true,true,true,trace)
    for(i in 10 until 40) {
        val expected=((rawInput[i-4]*0.75f+(rawInput[i-8]+rawInput[i-10])*0.125f)*0.89125094f).toInt()
        check(abs(dout[i].toInt()-expected)<=1)
    }
    // Real scheduler trace must respond to the phase fader at long divisions.
    val phase=StereoFxProcessor(48000, historicalSelectableSend=true, restored1506Audio=true)
    phase.setLimiterTestMode(5)
    fun runPhase(offset:Float) {
        repeat(30) {
            phase.process(dry,x,1024,0,50,20,20000,false,false,300,100,120f,true,300,8,500f,false,1,0,50,false,true,true,fxPhaseOffsetMs=offset)
        }
    }
    runPhase(0f);val baseTap=phase.rawTapMs()
    runPhase(40f);check(abs(phase.rawTapMs()-baseTap-40f)<0.1f)
    // F never sums different taps. Integer stationary reads match E exactly.
    val single=RawSingleTap(48000)
    single.start(5);dynamic.start(5)
    trace.old.fill(5f);trace.next.fill(5f);trace.blend.fill(1f)
    dynamic.process(rawInput,co,20,true,100,true,false,true,true,trace)
    single.process(rawInput,dout,20,true,100,true,false,true,true,trace,true)
    check(co.contentEquals(dout))
    // First half: old coordinate only; second half: new only.
    // Midpoint: zero gain. No simultaneous read mixing.
    for(blend in listOf(0.25f,0.5f,0.75f)) {
        single.start(5)
        trace.old.fill(2f);trace.next.fill(4f);trace.blend.fill(blend)
        single.process(rawInput,dout,20,true,100,true,true,true,true,trace,true)
        for(i in 10 until 40) {
            val age=if(blend<0.5f)4 else 8
            val expected=(rawInput[i-age]*0.89125094f*abs(1f-2f*blend)).toInt()
            check(dout[i].toInt()==expected)
        }
    }
    phase.setLimiterTestMode(6)
    runPhase(0f);val baseSingle=phase.rawTapMs()
    runPhase(40f);check(abs(phase.rawTapMs()-baseSingle-40f)<0.1f)
    // G rounds to the nearest integer frame, with the same handoff and gain.
    // At an integer stationary coordinate G and F are identical.
    val integer=RawSingleTap(48000)
    integer.start(5);single.start(5)
    trace.old.fill(5f);trace.next.fill(5f);trace.blend.fill(1f)
    single.process(rawInput,co,20,true,100,true,false,true,true,trace,true)
    integer.process(rawInput,dout,20,true,100,true,false,true,true,trace,true,true)
    check(co.contentEquals(dout))
    integer.start(5)
    trace.old.fill(4.75f);trace.next.fill(4.75f)
    integer.process(rawInput,dout,20,true,100,true,true,true,true,trace,true,true)
    for(i in 10 until 40) check(dout[i].toInt()==(rawInput[i-10]*0.89125094f).toInt())
    check(integer.readStats().contains("salti max 0 campioni"))
    trace.next.fill(8f)
    integer.process(rawInput,dout,20,true,100,true,true,true,true,trace,true,true)
    check(integer.readStats().contains("salti max 3 campioni"))
    phase.setLimiterTestMode(7)
    runPhase(0f);val baseInteger=phase.rawTapMs()
    runPhase(40f);check(abs(phase.rawTapMs()-baseInteger-40f)<0.1f)
    // H: same amplitude response as original LR4 recombination for
    // MID+HIGH, but without the second crossover's phase rotation.
    // Verify using actual filter output, not a separate theoretical model.
    fun compareBands(hz: Double, low: Boolean, mid:Boolean, high:Boolean): Pair<Double,Double> {
        val original=RawBandSelector(48000)
        val simplified=RawBandSelector(48000)
        var e0=0.0;var e1=0.0;var delta=0.0
        for(i in 0 until 48000) {
            val sample=sin(2*PI*hz*i/48000).toFloat()*0.5f
            val v0=original.tick(sample,low,mid,high)
            val v1=simplified.tick(sample,low,mid,high,true)
            if(i>=24000) {e0+=v0*v0;e1+=v1*v1;delta+=(v0-v1)*(v0-v1)}
        }
        check(abs(10*log10(e1/e0))<0.03) {"H gain mismatch at "+hz}
        return Pair(e0,delta)
    }
    for(hz in listOf(100.0,250.0,500.0,1000.0,2500.0,4000.0,8000.0,12000.0)) {
        compareBands(hz,false,true,true)
    }
    val difference=compareBands(2500.0,false,true,true)
    check(difference.second>difference.first*3.8) // LR4 sum is near -1 at crossover
    check(compareBands(2500.0,false,false,true).second<0.00001)
    check(compareBands(2500.0,true,true,true).second==0.0)
    phase.setLimiterTestMode(8)
    runPhase(0f);val baseDirect=phase.rawTapMs()
    runPhase(40f);check(abs(phase.rawTapMs()-baseDirect-40f)<0.1f)
    // Native mono frame adaptation and dual-mono return preserve sample count,
    // signed full-scale extremes and the average of both stereo channels.
    val routeStereo=shortArrayOf(32767,32767,-32768,-32768,12000,-4000,-5000,7000)
    val routeMono=ShortArray(4)
    val routeDual=ShortArray(8)
    StereoFxProcessor.downmix(routeStereo,routeMono,4)
    check(routeMono.contentEquals(shortArrayOf(32767,-32768,4000,1000)))
    StereoFxProcessor.expandMono(routeMono,routeDual,4)
    check(routeDual.contentEquals(shortArrayOf(32767,32767,-32768,-32768,4000,4000,1000,1000)))
    val roundTrip=ShortArray(4)
    StereoFxProcessor.downmix(routeDual,roundTrip,4)
    check(roundTrip.contentEquals(routeMono))
    // L uses the same audible coordinates even when the historic engine's
    // own phase model would differ. Exercise the real scheduler and stereo wrapper.
    phase.setLimiterTestMode(9)
    runPhase(0f);val baseHistorical=phase.rawTapMs()
    runPhase(40f);check(abs(phase.rawTapMs()-baseHistorical-40f)<0.1f)
    phase.setLimiterTestMode(10)
    runPhase(40f);check(abs(phase.rawTapMs()-baseHistorical-40f)<0.1f)
    phase.setLimiterTestMode(11)
    runPhase(40f);check(abs(phase.rawTapMs()-baseHistorical-40f)<0.1f)
    phase.setLimiterTestMode(12)
    runPhase(40f);check(abs(phase.rawTapMs()-baseHistorical-40f)<0.1f)
    phase.setLimiterTestMode(13)
    runPhase(40f);check(abs(phase.rawTapMs()-baseHistorical-40f)<0.1f)
    phase.setLimiterTestMode(14)
    runPhase(40f);check(abs(phase.rawTapMs()-baseHistorical-40f)<0.1f)
    phase.setLimiterTestMode(15)
    runPhase(40f);check(abs(phase.rawTapMs()-baseHistorical-40f)<0.1f)
    phase.setLimiterTestMode(16)
    runPhase(40f);check(abs(phase.rawTapMs()-baseHistorical-40f)<0.1f)
    phase.setLimiterTestMode(17)
    runPhase(40f);check(abs(phase.rawTapMs()-baseHistorical-40f)<0.1f)
    // New effects: exact first repeat, finite FIR versus geometric IIR.
    fun freshImpulse(echo:Boolean,fb:Int):ShortArray {
        val engine=CleanBeatDelay(48000)
        val trace=RawTapTrace(1024)
        trace.old.fill(128f);trace.next.fill(128f);trace.blend.fill(1f);trace.feedbackOld.fill(128f);trace.feedbackNext.fill(128f)
        val inp=ShortArray(1024);val out=ShortArray(1024)
        fun tick(){out.fill(0);engine.process(inp,out,1024,trace,true,100,fb,50,echo,true,true,true)}
        repeat(30){tick()};inp[0]=10000;tick();return out
    }
    val delayZero=freshImpulse(false,0);val echoZero=freshImpulse(true,0)
    check(delayZero.contentEquals(echoZero));check(delayZero.indexOfFirst{it!=0.toShort()}==128)
    val fir=freshImpulse(false,90);val iir=freshImpulse(true,90)
    check(fir[128]>0 && fir[256]>0 && fir[384]==0.toShort())
    check(iir[128]>0 && iir[256]>0 && iir[384]>0 && iir[512]>0)
    check(abs(fir[256].toFloat()/fir[128]-0.60f)<0.002f)
    check(abs(iir[256].toFloat()/iir[128]-0.72f)<0.002f)
    check(fir.indexOfFirst{it!=0.toShort()}==128 && iir.indexOfFirst{it!=0.toShort()}==128)
    // Revised circuit keeps the first repeat constant at any FEEDBACK.
    fun revisedImpulse(echo:Boolean,fb:Int):ShortArray {
        val engine=CleanBeatDelay(48000)
        val tr=RawTapTrace(1024)
        tr.old.fill(128f);tr.next.fill(128f);tr.blend.fill(1f);tr.feedbackOld.fill(128f);tr.feedbackNext.fill(128f)
        val input=ShortArray(1024);val output=ShortArray(1024)
        fun tick(){output.fill(0);engine.process(input,output,1024,tr,true,100,fb,50,echo,true,true,true,true)}
        repeat(30){tick()};input[0]=10000;tick();return output
    }
    for(echo in listOf(false,true)) {
        val v0=revisedImpulse(echo,0); val v45=revisedImpulse(echo,45); val v90=revisedImpulse(echo,90)
        check(v0[128]==v45[128] && v0[128]==v90[128])
        check(v0[256]==0.toShort() && v45[256]>0 && v90[256]>v45[256])
        check(v90[128]>4990)
        if(echo){check(v90[384]>0 && abs(v90[384].toFloat()/v90[256]-0.60f)<0.002f)}else check(v90[384]==0.toShort())
        println("REVISED_IMPULSE echo=$echo first=${v90[128]} second=${v90[256]} third=${v90[384]}")
    }
    check(revisedImpulse(true,90)[128]>iir[128]*2)
    phase.setLimiterTestMode(18);runPhase(40f);check(abs(phase.rawTapMs()-baseHistorical-40f)<0.1f)
    phase.setLimiterTestMode(19);runPhase(40f);check(abs(phase.rawTapMs()-baseHistorical-40f)<0.1f)
    // TONE: evaluate measured wet RMS in low/high registers at both ends.
    fun revisedTone(hz:Double,tone:Int):Double {
        val engine=CleanBeatDelay(48000)
        val tr=RawTapTrace(1024)
        tr.old.fill(128f);tr.next.fill(128f);tr.blend.fill(1f);tr.feedbackOld.fill(128f);tr.feedbackNext.fill(128f)
        val input=ShortArray(1024);val output=ShortArray(1024)
        var e=0.0
        repeat(40){b->
            for(i in 0 until 1024)input[i]=(12000*sin(2*PI*hz*(b*1024+i)/48000)).toInt().toShort()
            output.fill(0);engine.process(input,output,1024,tr,true,100,0,tone,false,true,true,true,true)
            if(b>=35)e+=output.sumOf{it.toDouble()*it}
        };return e
    }
    val lowCut=10*log10(revisedTone(100.0,100)/revisedTone(100.0,50))
    val highCut=10*log10(revisedTone(10000.0,0)/revisedTone(10000.0,50))
    println("REVISED_TONE low_cut=$lowCut high_cut=$highCut")
    check(lowCut< -12 && highCut< -9)
    // End-to-end audit of the production stereo processor, not an injected
    // short synthetic trace: every actual beat division at native 48 kHz.
    // These measurements use the already shipped 1597 source unchanged.
    val actual=StereoFxProcessor(48000, historicalSelectableSend=true, restored1506Audio=true)
    actual.setLimiterTestMode(17)
    val auditIn=ShortArray(2048);val auditOut=ShortArray(2048)
    val fractions=floatArrayOf(1f/16f,1f/8f,1f/4f,1f/2f,3f/4f,1f,2f,4f,8f,16f)
    for(profile in 17..18)for(div in 0..9)for(effect in 1..2) {
        actual.setLimiterTestMode(profile)
        fun auditBlock()=actual.process(auditIn,auditOut,1024,0,50,20,20000,false,false,300,100,120f,true,300,div,500f,false,effect,90,50,true,true,true)
        actual.requestDelayReset()
        auditIn.fill(0)
        repeat(40){auditBlock()}
        val period=(24000*fractions[div]).toInt()
        val tapMs=actual.rawTapMs()
        val echoes=IntArray(3)
        var first=-1
        var unexpected=0
        auditIn[0]=20000
        var offset=0
        while(offset<=3*period) {
            auditBlock()
            auditIn.fill(0)
            for(i in 0 until 1024){
                val v=auditOut[2*i].toInt()
                val j=offset+i
                if(v!=0 && first<0)first=j
                if(j==period)echoes[0]=v
                else if(j==period*2)echoes[1]=v
                else if(j==period*3)echoes[2]=v
                else if(v!=0 && j<3*period)unexpected++
            }
            offset+=1024
        }
        println("PRODUCTION profile=$profile division=${fractions[div]} mode=$effect tap_ms=$tapMs first_frame=$first expected=$period echoes=${echoes.joinToString()} other_nonzero=$unexpected")
        check(abs(tapMs-period/48f)<0.1f)
        check(first==period)
        check(echoes[0]>0 && echoes[1]>0)
        if(effect==1)check(echoes[2]==0) else check(echoes[2]>0)
        check(abs(echoes[1].toFloat()/echoes[0]-(if(effect==1)0.60f else if(profile==18)0.30f else 0.72f))<0.003f)
        if(profile==18)check(echoes[0] in 9990..10000)
        check(unexpected==0)
    }
    // The global mixer receives independent DRY and WET streams.
    // Quantify pre-system-mixer coherent headroom (not the hardware output).
    for(mode in 1..2)for(div in 5..9) {
        actual.setLimiterTestMode(18)
        actual.requestDelayReset()
        val period=(24000*fractions[div]).toInt()
        var pos=0
        var wetEnergy=0.0;var dryEnergy=0.0;var sumEnergy=0.0;var sumPeak=0.0;var overs=0
        while(pos<period*8+48000){
            for(i in 0 until 1024){
                val v=(30000*sin(2*PI*1000*(pos+i)/48000)).toInt().toShort()
                auditIn[2*i]=v;auditIn[2*i+1]=v
            }
            actual.process(auditIn,auditOut,1024,0,50,20,20000,false,false,300,100,120f,true,300,div,500f,false,mode,90,50,true,true,true)
            if(pos>=period*8){
                for(i in 0 until 1024){
                    val d=auditIn[2*i]/32768.0
                    val w=auditOut[2*i]/32768.0
                    dryEnergy+=d*d;wetEnergy+=w*w;sumEnergy+=(d+w)*(d+w)
                    sumPeak=maxOf(sumPeak,abs(d+w));if(abs(d+w)>1)overs++
                }
            }
            pos+=1024
        }
        println("COHERENT_REVISED division=${fractions[div]} mode=$mode wet_dry_db=${10*log10(wetEnergy/dryEnergy)} sum_dry_db=${10*log10(sumEnergy/dryEnergy)} sum_peak=$sumPeak overs=$overs")
        check(sumPeak>1.0)
        // Static margin is a mathematical prediction only, not hardware measurement.
        val predicted=sumPeak*10.0.pow(-6.5/20)
        println("PREDICTED_GLOBAL_HEADROOM peak=$predicted")
        check(predicted<0.95)
    }
    for(mode in 0..2) {
        check(neutralFeedback(mode,0)==0f)
        check(neutralFeedback(mode,90)==floatArrayOf(0.20f,0.67f,0.76f)[mode])
        check((1..90).all{neutralFeedback(mode,it)>neutralFeedback(mode,it-1)})
    }
    // Direct impulse: after silent warmup, an external fixed tap changes
    // the first nonzero sample by exactly the difference in requested ages.
    fun firstHistoricalImpulse(age:Float, pad:Boolean=false,neutral:Int=0):Int {
        val engine=Historical1404Audio(48000)
        val tr=RawTapTrace(1024)
        tr.old.fill(age);tr.next.fill(age);tr.blend.fill(1f)
        tr.feedbackOld.fill(age);tr.feedbackNext.fill(age)
        engine.sharedTrace=tr
        engine.headroomTest=pad
        engine.neutralVoicing=neutral
        val inp=ShortArray(1024);val out=ShortArray(1024)
        fun tick()=engine.process(inp,out,1024,0,50,20,20000,false,false,300,100,120f,true,300,8,500f,false,1,0,50,true,true,true)
        repeat(30){tick()}
        inp[0]=10000;tick()
        return out.indexOfFirst { it!=0.toShort() }
    }
    check(firstHistoricalImpulse(48f)==48)
    check(firstHistoricalImpulse(96f)==96)
    check(firstHistoricalImpulse(48f,true)==48)
    check(firstHistoricalImpulse(96f,true)==96)
    for(neutral in 1..2) {check(firstHistoricalImpulse(48f,true,neutral)==48);check(firstHistoricalImpulse(96f,true,neutral)==96)}
    // With feedback disabled and full-band SEND, neutral first echoes are
    // identical across the three modes and TONE positions at a common tap.
    fun neutralImpulse(mode:Int,tone:Int,profile:Int):ShortArray {
        val engine=Historical1404Audio(48000)
        val tr=RawTapTrace(1024)
        tr.old.fill(48f);tr.next.fill(48f);tr.blend.fill(1f);tr.feedbackOld.fill(48f);tr.feedbackNext.fill(48f)
        engine.sharedTrace=tr;engine.headroomTest=true;engine.makeupTest=true;engine.neutralVoicing=profile
        val input=ShortArray(1024);val output=ShortArray(1024)
        fun tick()=engine.process(input,output,1024,0,50,20,20000,false,false,300,100,120f,true,300,8,500f,false,mode,0,tone,true,true,true)
        repeat(30){tick()};input[0]=10000;tick();return output
    }
    for(profile in 1..2) {
        val expected=neutralImpulse(0,0,profile)
        check(expected[48]!=0.toShort())
        for(mode in 0..2)for(tone in listOf(0,50,100))check(neutralImpulse(mode,tone,profile).contentEquals(expected))
    }
    // R must produce the exact P signal when the mode has not changed.
    for(mode in 0..2)for(tone in listOf(0,50,100))check(neutralImpulse(mode,tone,3).contentEquals(neutralImpulse(mode,tone,1)))
    // Long tap, populated ring: P clears it on a mode change; R preserves it.
    // Explicit RST must still clear it. A constant signal makes a dropout unambiguous.
    fun switchNeutral(profile:Int):Pair<ShortArray,ShortArray> {
        val engine=Historical1404Audio(48000)
        val tr=RawTapTrace(1024)
        tr.old.fill(4096f);tr.next.fill(4096f);tr.blend.fill(1f);tr.feedbackOld.fill(4096f);tr.feedbackNext.fill(4096f)
        engine.sharedTrace=tr;engine.headroomTest=true;engine.makeupTest=true;engine.neutralVoicing=profile
        val input=ShortArray(1024){3000};val output=ShortArray(1024)
        fun tick(mode:Int)=engine.process(input,output,1024,0,50,20,20000,false,false,300,100,120f,true,300,8,500f,false,mode,0,50,true,true,true)
        repeat(40){tick(1)}
        val before=output.copyOf();tick(2)
        if(profile>=3)check(output.contentEquals(before))
        val changed=output.copyOf()
        engine.requestDelayReset();tick(2)
        return Pair(changed,output.copyOf())
    }
    val slow=switchNeutral(1);val fast=switchNeutral(3)
    check(slow.first.last()==0.toShort())
    check(fast.first.all{it!=0.toShort()})
    check(fast.second.last()==0.toShort())
    val protectedSwitch=switchNeutral(4)
    check(protectedSwitch.first.contentEquals(fast.first))
    check(protectedSwitch.second.contentEquals(fast.second))
    // Constant input: quiet signal stays linear with a 1/4 amplitude pad;
    // a loud signal drives L's limiter while M retains headroom.
    fun checkHistoricalPad(level:Int):Triple<Int,Float,Int> {
        val engine=Historical1404Audio(48000)
        val tr=RawTapTrace(1024)
        tr.old.fill(48f);tr.next.fill(48f);tr.blend.fill(1f)
        tr.feedbackOld.fill(48f);tr.feedbackNext.fill(48f)
        engine.sharedTrace=tr
        val inp=ShortArray(1024){level.toShort()};val out=ShortArray(1024)
        fun tick()=engine.process(inp,out,1024,0,50,20,20000,false,false,300,100,120f,true,300,8,500f,false,1,0,100,true,true,true)
        repeat(100){tick()};val l=out.last().toInt();val gain=engine.observedMinGain
        engine.headroomTest=true
        repeat(10){tick()};val m=out.last().toInt()
        check(engine.observedMinGain>0.999f)
        engine.makeupTest=true
        repeat(10){tick()};val n=out.last().toInt()
        check(abs(n-2*m)<=2 || (abs(n)<=29491 && engine.observedSafetySamples>0))
        check(engine.observedMinGain>0.999f)
        engine.extraMakeupTest=true
        repeat(10){tick()};val o=out.last().toInt()
        check(abs(o-n*1.4125375f)<=4f || (abs(o)<=29491 && engine.observedSafetySamples>0))
        check(engine.observedMinGain>0.999f)
        engine.extraMakeupTest=false
        repeat(10){tick()};check(abs(out.last().toInt()-n)<=2)
        engine.makeupTest=false; engine.headroomTest=false
        repeat(10){tick()};check(abs(out.last().toInt()-l)<=2)
        return Triple(l,gain,m)
    }
    val quietPad=checkHistoricalPad(2000)
    check(abs(quietPad.first-4*quietPad.third)<=4)
    val loudPad=checkHistoricalPad(30000)
    check(loudPad.second<0.99f && loudPad.third<loudPad.first)
    // Maximum SEND and FB: R versus S with exact coherent repeats.
    // The test observes the raw tap, not just clipped PCM. The buffer must
    // be identical and quiet audio bit-identical; only overloaded return changes.
    fun maxNeutral(profile:Int,mode:Int,level:Int,period:Int,selectedBands:Boolean):Triple<ShortArray,FloatArray,Long> {
        val engine=Historical1404Audio(48000)
        val tr=RawTapTrace(1024)
        tr.old.fill(period.toFloat());tr.next.fill(period.toFloat());tr.blend.fill(1f)
        tr.feedbackOld.fill(period.toFloat());tr.feedbackNext.fill(period.toFloat())
        engine.sharedTrace=tr;engine.headroomTest=true;engine.makeupTest=true;engine.neutralVoicing=profile
        val stages=FloatArray(5120);engine.stageProbe=stages;engine.stageProbeUpstream=true
        val input=ShortArray(1024){i->(level*sin(2.0*Math.PI*i/32.0)).toInt().toShort()}
        val output=ShortArray(1024)
        var clipped=0L
        repeat(160){
            engine.process(input,output,1024,0,50,20,20000,false,false,300,100,120f,true,300,8,500f,false,mode,90,50,!selectedBands,true,true)
            clipped+=engine.observedSafetySamples.toLong()
        }
        return Triple(output,stages,clipped)
    }
    for(mode in 0..2)for(period in listOf(64,4096))for(bands in listOf(false,true)) {
        val quietR=maxNeutral(3,mode,100,period,bands);val quietS=maxNeutral(4,mode,100,period,bands)
        check(quietR.first.contentEquals(quietS.first))
        val r=maxNeutral(3,mode,30000,period,bands);val s=maxNeutral(4,mode,30000,period,bands)
        check(r.second.contentEquals(s.second))
        check(s.third==0L)
        check(s.first.all{abs(it.toInt())<=28837})
        if(mode==1 && period==64 && !bands)check(r.third>0L)
        println("MAX_NEUTRAL mode=$mode period=$period midHigh=$bands R_clip=${r.third} S_clip=${s.third}")
    }
    // Observer must not alter PCM and must distinguish internal attenuation from final hard clipping.
    val stages=ReturnStageAudition(48000,2)
    check(!stages.offer(floatArrayOf(0.6f,0.4f,1.1f),floatArrayOf(-0.2f,-0.2f,-0.56f),1))
    check(stages.offer(floatArrayOf(0.2f,0.2f,0.56f),floatArrayOf(-0.6f,-0.6f,-1.69f),1))
    check(stages.counts().contentEquals(longArrayOf(1,2,1,2)))
    val stageRms=(0..3).map{k->sqrt(stages.render(k,false).map{it.toDouble()*it}.average())}
    check(stageRms.maxOrNull()!!-stageRms.minOrNull()!!<2.0)
    check((0..3).all{k->stages.render(k,false).all{abs(it.toInt())<=27853}})
    val upstream=ReturnStageAudition(48000,2,upstream=true)
    check(upstream.offer(floatArrayOf(0.1f,0.2f,0.3f,0.4f,0.5f,0.3f,0.2f,0.1f,0.4f,0.5f),floatArrayOf(-0.1f,-0.2f,-0.3f,-0.4f,-0.5f,-0.3f,-0.2f,-0.1f,-0.4f,-0.5f),2))
    check(upstream.variants==5)
    check(upstream.render(0,false).contentEquals(upstream.render(2,false).reversedArray().map{(-it).toShort()}.toShortArray()))
    val upstreamRms=(0..4).map{k->sqrt(upstream.render(k,false).map{it.toDouble()*it}.average())}
    check(upstreamRms.maxOrNull()!!-upstreamRms.minOrNull()!!<2.0)
    check(upstream.summary().contains("campioni diversi 100.00%"))
    val readProbe=BufferReadProbe(16)
    val reads=FloatArray(5)
    for(i in 0..7) readProbe.write(i.toFloat())
    readProbe.read(3f,1f,9f,reads,0)
    check(reads.contentEquals(floatArrayOf(1f,5f,5f,5f,9f)))
    readProbe.write(8f)
    readProbe.read(4.5f,1f,9f,reads,0)
    check(reads.contentEquals(floatArrayOf(1f,6f,4f,4.5f,9f)))
    val warmed=ReturnStageAudition(1,1,upstream=true,bufferProbe=true)
    repeat(18){check(!warmed.offer(FloatArray(5){1f},FloatArray(5){1f},1))}
    check(warmed.offer(FloatArray(5){2f},FloatArray(5){2f},1))
    val feedbackProbe=FeedbackReadProbe(32)
    val fbReads=FloatArray(5)
    for(i in 0..12) {
        feedbackProbe.tick(if(i==0)1f else 0f,2f,2f,2f,1f,0.5f,1f,0f,fbReads,0)
        check((0..3).all{k->abs(fbReads[k]-(if(i>=2 && i%2==0) 0.5f.pow(i/2-1) else 0f))<1e-6f})
    }
    val filterProbe=FeedbackReadProbe(32)
    for(i in 0..4)filterProbe.tick(if(i==0)1f else 0f,2f,2f,2f,1f,0.5f,0.5f,0f,fbReads,0)
    check(abs(fbReads[0]-0.5f)<1e-6f && abs(fbReads[1]-0.25f)<1e-6f)
    val fbWarmed=ReturnStageAudition(1,1,upstream=true,feedbackTest=true)
    repeat(40){check(!fbWarmed.offer(FloatArray(5){1f},FloatArray(5){1f},1))}
    check(fbWarmed.offer(FloatArray(5){2f},FloatArray(5){2f},1))
    val repeatProbe=RepeatSumProbe(32)
    val repeats=FloatArray(5)
    for(i in 0..12) {
        repeatProbe.tick(if(i==0)1f else 0f,2f,2f,0.5f,0.7f,repeats,0)
        val first=if(i==2)1f else 0f;val second=if(i==4)0.5f else 0f
        val third=if(i==6)0.25f else 0f;val fourth=if(i==8)0.125f else 0f
        check(repeats.contentEquals(floatArrayOf(first,second,first+second,first+second+third+fourth,0.7f)))
    }
    val constant=RepeatSumProbe(32)
    repeat(20){constant.tick(1f,2f,2f,0.5f,0f,repeats,0)}
    check(repeats.contentEquals(floatArrayOf(1f,0.5f,1.5f,1.875f,0f)))
    val repWarmed=ReturnStageAudition(1,1,upstream=true,repeatTest=true)
    repeat(40){check(!repWarmed.offer(FloatArray(5){1f},FloatArray(5){1f},1))}
    check(repWarmed.offer(FloatArray(5){2f},FloatArray(5){2f},1))
    val phaseTest=EchoPhaseAllpass(3)
    var phaseEnergy=0.0
    repeat(200){i->val y=phaseTest.tick(if(i==0)1f else 0f);phaseEnergy+=y.toDouble()*y}
    check(abs(phaseEnergy-1.0)<1e-6)
    val overlapProbe=RepeatSumProbe(512,1000,true)
    val ol=FloatArray(5)
    for(i in 0..50){
        overlapProbe.tick(if(i==0)1f else 0f,8f,16f,0.5f,0f,ol,0)
        if(i<24) check(ol.all{it==(if(i==8)1f else 0f)})
        if(i==24) check(abs(ol[1]-0.5f)<1e-6f && ol[2]==0f && abs(ol[3]+0.275f)<1e-6f)
        if(i==25) check(abs(ol[2]-0.5f)<1e-6f)
    }
    val correlated=RepeatSumProbe(512,1000,true)
    repeat(2000){correlated.tick(1f,8f,16f,0.5f,0f,ol,0)}
    check(abs(ol[0]-1f)<1e-6f && abs(ol[1]-1.875f)<1e-6f && abs(ol[3]-1.875f)<1e-5f && ol[4] in 1.29f..1.32f)
    val ovWarmed=ReturnStageAudition(1,1,upstream=true,repeatTest=true,overlapTest=true)
    repeat(40){check(!ovWarmed.offer(FloatArray(5){1f},FloatArray(5){1f},1))}
    check(ovWarmed.offer(FloatArray(5){2f},FloatArray(5){2f},1))
    val apProbe=RepeatSumProbe(512,1000,true,true)
    val apRef=RepeatSumProbe(512,1000,true)
    val apOut=FloatArray(5);val apOriginal=FloatArray(5)
    for(i in 0..200) {
        val src=if(i==0)1f else 0f
        apProbe.tick(src,8f,16f,0.5f,0f,apOut,0)
        apRef.tick(src,8f,16f,0.5f,0f,apOriginal,0)
        check(abs(apOut[0]-apOriginal[1])<1e-6f && abs(apOut[1]-apOriginal[3])<1e-6f)
        if(i<24) check(apOut.all{it==(if(i==8)1f else 0f)})
    }
    // Each band changes only its own phase. Summing the three corrections
    // must equal the original broadband all-pass, even on continuous input.
    val apVariants=EchoPhaseVariants(48000)
    val apSamples=FloatArray(3)
    val refB=EchoPhaseAllpass(34);val refC=EchoPhaseAllpass(62);val refD=EchoPhaseAllpass(101)
    repeat(8192){i->
        val a=(0.2*sin(i*0.03)).toFloat()
        val b=(0.4*sin(i*0.31)).toFloat()
        val c=(0.3*sin(i*0.09)).toFloat()
        val d=(0.1*sin(i*1.1)).toFloat()
        apVariants.tick(a,b,c,d,apSamples,0)
        val original=a+b+c+d
        val full=a+refB.tick(b)+refC.tick(c)+refD.tick(d)
        check(apSamples.all{it.isFinite()})
        check(abs(apSamples.sum()-2f*original-full)<3e-6f)
    }
    val apWarmed=ReturnStageAudition(1,1,upstream=true,repeatTest=true,overlapTest=true,phaseTest=true)
    repeat(40){check(!apWarmed.offer(FloatArray(5){1f},FloatArray(5){1f},1))}
    check(apWarmed.offer(FloatArray(5){2f},FloatArray(5){2f},1))
    fun observedPcm(probe:Boolean,upstreamMode:Boolean=false,bufferMode:Boolean=false,feedbackMode:Boolean=false,repeatMode:Boolean=false,overlapMode:Boolean=false,phaseMode:Boolean=false):ShortArray {
        val engine=Historical1404Audio(48000)
        val tr=RawTapTrace(1024)
        tr.old.fill(48f);tr.next.fill(48f);tr.blend.fill(1f);tr.feedbackOld.fill(48f);tr.feedbackNext.fill(48f)
        engine.sharedTrace=tr;engine.headroomTest=true;engine.makeupTest=true;engine.extraMakeupTest=true
        if(probe) engine.stageProbe=FloatArray(if(upstreamMode) 5120 else 3072)
        engine.stageProbeUpstream=upstreamMode
        if(bufferMode)engine.readProbe=BufferReadProbe(48000*34)
        if(feedbackMode)engine.feedbackProbe=FeedbackReadProbe(48000*34)
        if(repeatMode)engine.repeatProbe=RepeatSumProbe(48000*40,48000,overlapMode,phaseMode)
        val inp=ShortArray(1024){i->(20000*sin(i*0.17)).toInt().toShort()};val out=ShortArray(1024)
        repeat(30){engine.process(inp,out,1024,0,50,20,20000,false,false,300,100,120f,true,300,8,500f,false,1,80,50,true,true,true)}
        return out
    }
    check(observedPcm(true).contentEquals(observedPcm(false)))
    check(observedPcm(true,true).contentEquals(observedPcm(false)))
    check(observedPcm(true,true,true).contentEquals(observedPcm(false)))
    check(observedPcm(true,true,false,true).contentEquals(observedPcm(false)))
    check(observedPcm(true,true,false,false,true).contentEquals(observedPcm(false)))
    check(observedPcm(true,true,false,false,true,true).contentEquals(observedPcm(false)))
    check(observedPcm(true,true,false,false,true,true,true).contentEquals(observedPcm(false)))
    // The local audition aligns exact PCM across block boundaries, never
    // touches live samples, and uses one common gain for all three variants.
    val aud=DiagnosticAudition(48000,2,3)
    val d0=shortArrayOf(100,200,300,400,500,600)
    val w0=shortArrayOf(1000,-1000,2000,-2000,3000,-3000)
    val d1=shortArrayOf(700,800,900,1000)
    val w1=shortArrayOf(4000,-4000,5000,-5000)
    check(!aud.offer(d0,w0,3))
    check(aud.offer(d1,w1,2))
    check(aud.render(0,false).contentEquals(shortArrayOf(500,600,700,800,900,1000)))
    check(aud.render(1,false).contentEquals(shortArrayOf(1000,-1000,2000,-2000,3000,-3000)))
    check(aud.render(2,false).contentEquals(shortArrayOf(1500,-400,2700,-1200,3900,-2000)))
    val loudAud=DiagnosticAudition(48000,0,1)
    val loudPcm=shortArrayOf(30000,-30000)
    check(loudAud.offer(loudPcm,loudPcm,1))
    check(loudAud.commonGain()<1.0)
    check(abs(loudAud.render(2,false)[0].toInt())<=30146)
    check(loudAud.render(3,false).contentEquals(loudPcm))
    check(abs(loudAud.render(2,false)[0].toInt()-2*loudAud.render(1,false)[0].toInt())<=1)
    println("PASS: local dry/wet audition alignment and common headroom; historical audio and prior diagnostics")
}
