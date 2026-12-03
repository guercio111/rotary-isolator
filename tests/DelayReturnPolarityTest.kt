package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val B=1024
fun main(){
    val a=StereoFxProcessor(RATE)
    val b=StereoFxProcessor(RATE)
    val dry=ShortArray(B*2);val x=ShortArray(B*2);val y=ShortArray(B*2)
    var frame=0;var checked=0;var energy=0L
    fun run(p:StereoFxProcessor,o:ShortArray,inv:Boolean,mode:Int,division:Int,rev:Boolean,delay:Boolean) {
        p.process(dry,o,B,60,50,420,14000,false,rev,300,
            delayMixPercent=70,delayBpm=122f,delayEnabled=delay,delayFadeMs=300,
            delayDivision=division,delayMode=mode,delayFeedbackPercent=70,delayTonePercent=50,
            fxPhaseOffsetMs=-83f,invertDelayReturn=inv)
    }
    for(k in 0 until 1050){
        val mode=(k/350)%3;val division=(k/35)%10
        val inv=k%35 in 5..24
        val settled=k%35 !in listOf(5,25)
        for(i in 0 until B){
            dry[2*i]=(8500*sin(2*PI*131*(frame+i)/RATE)).roundToInt().toShort()
            dry[2*i+1]=(7000*sin(2*PI*377*(frame+i)/RATE)).roundToInt().toShort()
        }
        run(a,x,false,mode,division,false,true);run(b,y,inv,mode,division,false,true)
        check(a.getFxPhaseDelayMs()==b.getFxPhaseDelayMs())
        if(settled)for(i in x.indices){
            check(x[i].toInt()==y[i].toInt()*(if(inv)-1 else 1)) {"Polarity/loop mismatch k=$k i=$i"}
            energy+=abs(x[i].toInt());checked++
        }
        frame+=B
    }
    check(energy>100000&&checked>1000000)
    val r1=StereoFxProcessor(RATE);val r2=StereoFxProcessor(RATE)
    for(k in 0 until 100){
        run(r1,x,false,0,5,true,false);run(r2,y,true,0,5,true,false)
        check(x.contentEquals(y)) {"Reverb changed with delay polarity"}
    }
    println("PASS: common stereo return polarity, exact wet magnitude, feedback/phase invariance across all divisions, reverb unaffected")
}
