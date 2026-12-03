package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun field(name:String)=SchroederReverb::class.java.getDeclaredField(name).apply{isAccessible=true}
private fun step(d:SchroederReverb,i:ShortArray,o:ShortArray,mode:Int,division:Int,fb:Int,mix:Int) {
    d.process(i,o,BLOCK,0,50,420,14000,false,false,300,
        delayMixPercent=mix,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
        delayDivision=division,delayManualMode=false,delayMode=mode,
        delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true)
}
private data class Result(val rms:Double,val limited:Double,val peak:Int,val residual:Double)
private fun run(d:SchroederReverb,mode:Int,division:Int,fb:Int,amp:Int,sine:Boolean):Result {
    val i=ShortArray(BLOCK);val o=ShortArray(BLOCK)
    val period=24000*(1 shl(division-5));val blocks=(period*7+RATE)/BLOCK
    var limited=0;var count=0;var samples=0;var energy=0.0;var peak=0;var ss=0.0;var cc=0.0
    repeat(40){step(d,i,o,mode,division,fb,if(sine)100 else 70)}
    for(k in 0 until blocks){
        for(j in i.indices){
            val t=k*BLOCK+j;val beat=t%24000
            val v=if(sine)sin(2*PI*80*t/RATE) else
                (0.50*sin(2*PI*110*t/RATE)+0.30*sin(2*PI*733*t/RATE)+0.20*sin(2*PI*3200*t/RATE))*(0.2+0.8*exp(-beat/2200.0))
            i[j]=(amp*v).roundToInt().coerceIn(-32768,32767).toShort()
        }
        step(d,i,o,mode,division,fb,if(sine)100 else 70)
        for(v in o)peak=max(peak,abs(v.toInt()))
        if(k*BLOCK>=period*5){
            if(field("delayLimiter").getFloat(d)<0.999f)limited++
            count++
            for(j in o.indices){
                val y=o[j].toDouble();val p=2*PI*80*(k*BLOCK+j)/RATE
                energy+=y*y;ss+=y*sin(p);cc+=y*cos(p);samples++
            }
        }
    }
    val fundamental=2*(ss*ss+cc*cc)/samples
    return Result(sqrt(energy/samples),limited.toDouble()/count,peak,sqrt(max(0.0,energy-fundamental)/max(1e-12,fundamental)))
}
fun main(){
    for(mode in 0..2)for(division in intArrayOf(5,6,8)){
        val old=SchroederReverb(RATE)
        val restored=SchroederReverb(RATE,sendToneV10=true)
        val a=run(old,mode,division,90,26000,false);val b=run(restored,mode,division,90,26000,false)
        check(b.peak<=ceil(0.90*32767).toInt()+1)
        check(b.rms.isFinite())
        if(mode==1){check(a.limited>0.95);check(b.limited<0.40);check(b.rms>a.rms)}
        println("RESTORED_LIMITER mode=$mode division=$division oldBlocks="+a.limited+" newBlocks="+b.limited+" oldRms="+a.rms+" newRms="+b.rms+" peak="+b.peak)
    }
    // Report the tradeoff of the exact 1501 limiter under sustained coherent overload.
    // The final 0.90 hard safety boundary must hold. Do not claim low distortion
    // under artificial overload; log the measured residual explicitly.
    for(division in intArrayOf(5,6,9)){
        val r=run(SchroederReverb(RATE,sendToneV10=true),1,division,90,24000,true)
        check(r.peak<=ceil(0.90*32767).toInt()+1)
        check(r.residual.isFinite())
        println("RESTORED_LIMITER_STRESS division=$division peak="+r.peak+" residual="+r.residual)
    }
    println("PASS: restored 1501 limiter dynamics and final peak safety; overload residual reported")
}
