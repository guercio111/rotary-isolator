package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val B=1024
fun main(){
    val ap=FixedReturnAllpass(RATE)
    val impulse=DoubleArray(1024){ap.tick(if(it==0)1f else 0f).toDouble()}
    check(impulse[0]==0.5 && impulse[16]==0.75 && impulse[32]==-0.375)
    check(abs(impulse.sumOf{it*it}-1.0)<1e-8)
    for(k in 0..256){
        val omega=PI*k/256
        var re=0.0;var im=0.0
        for(i in impulse.indices){re+=impulse[i]*cos(omega*i);im-=impulse[i]*sin(omega*i)}
        check(abs(sqrt(re*re+im*im)-1.0)<1e-6)
    }
    val normal=StereoFxProcessor(RATE)
    val invert=StereoFxProcessor(RATE)
    val filtered=StereoFxProcessor(RATE)
    val input=ShortArray(B*2);val x=ShortArray(B*2);val y=ShortArray(B*2);val z=ShortArray(B*2)
    var frame=0;var differences=0;var energyB=0.0;var energyC=0.0
    fun process(p:StereoFxProcessor,o:ShortArray,inv:Boolean,decor:Boolean,division:Int,mode:Int,fb:Int,rev:Boolean=false,delay:Boolean=true){
        p.process(input,o,B,60,50,420,14000,false,rev,300,
            delayMixPercent=70,delayBpm=122f,delayEnabled=delay,delayFadeMs=300,
            delayDivision=division,delayMode=mode,delayFeedbackPercent=fb,
            delayTonePercent=50,fxPhaseOffsetMs=-83f,invertDelayReturn=inv,decorrelateDelayReturn=decor)
    }
    for(k in 0 until 1050){
        val div=(k/35)%10;val mode=(k/350)%3;val fb=if(k%70<35)0 else 90
        val on=k%35 in 4..27
        for(i in 0 until B){
            input[i*2]=(2100*sin(2*PI*131*(frame+i)/RATE)+1300*sin(2*PI*1800*(frame+i)/RATE)).roundToInt().toShort()
            input[i*2+1]=(1700*sin(2*PI*377*(frame+i)/RATE)+1000*sin(2*PI*3900*(frame+i)/RATE)).roundToInt().toShort()
        }
        process(normal,x,false,false,div,mode,fb)
        process(invert,y,true,false,div,mode,fb)
        process(filtered,z,true,on,div,mode,fb)
        check(normal.getFxPhaseDelayMs()==invert.getFxPhaseDelayMs() && invert.getFxPhaseDelayMs()==filtered.getFxPhaseDelayMs())
        if(k>0) for(i in x.indices) {
            check(x[i].toInt()==-y[i].toInt())
            check(abs(z[i].toInt())<=29491)
            if(k%35 in 5..27){if(z[i]!=y[i])differences++;energyB+=y[i].toDouble().pow(2);energyC+=z[i].toDouble().pow(2)}
            if(k%35 in 29..34 || k%35 in 1..3)check(y[i]==z[i]){"B bypass differs at $k/$i"}
        }
        frame+=B
    }
    check(differences>100000)
    check(abs(10*log10(energyC/energyB))<0.25)
    val r1=StereoFxProcessor(RATE);val r2=StereoFxProcessor(RATE)
    for(k in 0 until 80){
        process(r1,x,false,false,5,0,0,true,false)
        process(r2,z,true,true,5,0,0,true,false)
        check(x.contentEquals(z))
    }
    println("PASS: fixed allpass unity magnitude and energy, direct feedthrough, exact B bypass, shared phase and reverb invariance, all 10 divisions and 3 modes; wet RMS change dB="+10*log10(energyC/energyB))
}
