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
    // Compare the actual production option against unchanged 1672: audible
    // taps, phase, crossfade and every non-sixteenth feedback tap must match.
    for(rate in listOf(44100,48000)) for(bpm in listOf(90f,120f,135f,180f)) for(mode in 0..2) {
        val fixed=NativeFxTiming(rate,sixteenthPeriodOnly=true)
        val base=NativeFxTiming(rate)
        val a=RawTapTrace(B);val b=RawTapTrace(B)
        for(div in listOf(1,0,1,0,2,0,3,4,5,6,7,8,9,0,1,0)) {
            for(offset in listOf(-11f,0f,11f,35f,-35f)) for(k in 0 until 6) {
                val n=if(k%2==0)317 else B
                val manual=k==5
                val phase=if(k%2==0) -3f else 2f
                val reset=k==0 && offset==0f
                fixed.render(a,n,bpm,div,manual,231f,mode,offset,phase,reset)
                base.render(b,n,bpm,div,manual,231f,mode,offset,phase,reset)
                val period=rate*(60000f/bpm/16f)/1000f
                for(i in 0 until n) {
                    check(a.old[i]==b.old[i] && a.next[i]==b.next[i] &&
                        a.blend[i]==b.blend[i] && a.feedbackOld[i]==b.feedbackOld[i]) {"audible timing regression"}
                    if(div!=0 || manual)check(a.feedbackNext[i]==b.feedbackNext[i]) {"non-1/16 feedback regression"}
                    else check(a.feedbackNext[i]==b.feedbackNext[i] || abs(a.feedbackNext[i]-period)<.02f)
                }
                check(fixed.phaseMs()==base.phaseMs())
                if(div==0 && !manual && k==4)for(i in 0 until n)check(abs(a.feedbackNext[i]-period)<.02f)
            }
        }
    }
    println("PASS: 1/16 exact repeat period, original audible phase, manual mode and other nine divisions unchanged across 24 sequences")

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
