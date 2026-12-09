package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val B=1024
private fun stereo(d:StereoFxProcessor,i:ShortArray,o:ShortArray,n:Int,mode:Int,division:Int,phase:Float,fb:Int) {
    d.process(i,o,n,0,50,420,14000,false,false,300,
      delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
      delayDivision=division,delayManualMode=false,delayMode=mode,
      delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=phase)
}
private fun mono(d:SchroederReverb,i:ShortArray,o:ShortArray,n:Int,mode:Int,division:Int,phase:Float,fb:Int) {
    d.process(i,o,n,0,50,420,14000,false,false,300,
      delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
      delayDivision=division,delayManualMode=false,delayMode=mode,
      delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=phase)
}
fun main(){
    val timing=NativeFxTiming(RATE)
    val ref=SchroederReverb(RATE,sendToneV10=true)
    val actual=RawTapTrace(B);val expected=RawTapTrace(B)
    ref.diagnosticTapTrace=expected
    val silence=ShortArray(B);val silentOut=ShortArray(B)
    for(k in 0 until 360){
        val n=if(k%17==0)317 else B
        val div=(k/36)%10;val mode=(k/12)%3
        val bpm=if(k%41<20)120f else 123f
        val phase=if(k%9<4)-5f else 2f
        val manual=k%53<5
        val reset=k%73==0
        if(reset)ref.requestDelayReset()
        ref.process(silence,silentOut,n,0,50,420,14000,false,false,300,
            delayMixPercent=70,delayBpm=bpm,delayEnabled=true,delayDivision=div,delayManualMode=manual,
            delayManualTimeMs=231f,delayMode=mode,fxPhaseOffsetMs=phase)
        timing.render(actual,n,bpm,div,manual,231f,mode,0f,phase,reset)
        for(i in 0 until n){
            check(actual.old[i]==expected.old[i] && actual.next[i]==expected.next[i] &&
                actual.blend[i]==expected.blend[i] && actual.feedbackNext[i]==expected.feedbackNext[i]) {"native timing mismatch block=$k frame=$i"}
        }
        check(timing.phaseMs()==ref.getFxPhaseDelayMs())
    }
    println("PASS: standalone native timing matches original scheduler sample for sample, all divisions and manual phase")
    // Eighth-beat phase sweep: report actual audible and feedback tap ages.
    for (bpm in listOf(100f,120f,140f)) {
        val period=60000f/bpm/8f
        val probe=NativeFxTiming(RATE)
        val tr=RawTapTrace(B)
        for (offset in listOf(0f,period*.49f,-period*.49f,0f)) {
            var maxStep=0f
            var last=Float.NaN
            repeat(20) {
                probe.render(tr,B,bpm,1,false,231f,1,0f,offset,false)
                for(i in 0 until B) {
                    if(last.isFinite()) maxStep=max(maxStep,abs(tr.next[i]-last))
                    last=tr.next[i]
                    check(tr.next[i].isFinite() && tr.next[i]>=1f)
                    check(abs(tr.feedbackNext[i]-period*RATE/1000f)<1f)
                }
            }
            println("EIGHTH_PHASE bpm=$bpm offset=$offset audibleMs=${last*1000f/RATE} feedbackMs=${tr.feedbackNext[B-1]*1000f/RATE} maxStep=$maxStep")
            check(abs(last*1000f/RATE-(period+offset))<0.1f)
        }
    }
    val rv=NativeReverbOnly(RATE)
    val rvRef=Historical1404Audio(RATE).apply{reverbOnly=true}
    val signal=ShortArray(B)
    val actualReverb=ShortArray(B);val expectedReverb=ShortArray(B)
    for(k in 0 until 80){
        for(i in 0 until B)signal[i]=(4000*sin(2*PI*131*(k*B+i)/RATE)).roundToInt().toShort()
        val on=k<40
        rv.process(signal,actualReverb,B,60,false,on,true,true,true,50,50,50)
        rvRef.process(signal,expectedReverb,B,60,50,420,14000,false,on,300)
        check(actualReverb.contentEquals(expectedReverb)){"isolated reverb mismatch block=$k"}
    }
    println("PASS: native reverb identical to historical isolated return")
    check(StereoFxProcessor.frames(2048)==1024)
    check(StereoFxProcessor.frames(2)==1)
    check(runCatching{StereoFxProcessor.frames(3)}.isFailure)
    val stereo=StereoFxProcessor(RATE)
    val l=SchroederReverb(RATE,sendToneV10=true);val r=SchroederReverb(RATE,sendToneV10=true)
    val i=ShortArray(B*2);val o=ShortArray(B*2);val a=ShortArray(B);val b=ShortArray(B);val x=ShortArray(B);val y=ShortArray(B);val mid=ShortArray(B)
    var samples=0;var different=0
    for(k in 0 until 2100){
        val n=if(k%17==0)317 else B
        val div=(k/210)%10;val mode=(k/70)%3;val phase=if(k%9<4) -5f else 2f
        val fb=if(k%60<30)0 else 90
        if(k%173==0){stereo.requestDelayReset();l.requestDelayReset();r.requestDelayReset()}
        for(j in 0 until n){
            a[j]=(9000*sin(2*PI*131*(samples+j)/RATE)).roundToInt().toShort()
            b[j]=(7000*sin(2*PI*377*(samples+j)/RATE)).roundToInt().toShort()
            i[2*j]=a[j];i[2*j+1]=b[j]
        }
        StereoFxProcessor.downmix(i,mid,n)
        for(j in 0 until n)check(mid[j].toInt()==(a[j].toInt()+b[j].toInt())/2)
        stereo(stereo,i,o,n,mode,div,phase,fb)
        mono(l,a,x,n,mode,div,phase,fb);mono(r,b,y,n,mode,div,phase,fb)
        for(j in 0 until n){
            check(o[2*j]==x[j]&&o[2*j+1]==y[j]) {"stereo PCM mismatch block=$k frame=$j"}
            if(x[j]!=y[j])different++
        }
        check(stereo.getFxPhaseDelayMs()==l.getFxPhaseDelayMs()&&l.getFxPhaseDelayMs()==r.getFxPhaseDelayMs())
        samples+=n
    }
    check(different>10000)
    println("PASS: stereo wrapper exact independent 1524 PCM, all 10 divisions, reset/phase/mode changes, partial blocks, downmix and frame accounting; frames=$samples")
}
