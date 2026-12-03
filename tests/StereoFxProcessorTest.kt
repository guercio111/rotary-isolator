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
