package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun process(d:SchroederReverb,i:ShortArray,o:ShortArray,n:Int,division:Int,mode:Int,fb:Int) {
    d.process(i,o,n,0,50,420,14000,false,false,300,
        delayMixPercent=65,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
        delayDivision=division,delayManualMode=false,delayMode=mode,
        delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true)
}
private data class Spectrum(val low:Double,val high:Double)
private fun burst(division:Int,mode:Int,fb:Int):Array<Spectrum> {
    val d=SchroederReverb(RATE, legacySpectralCleanup=true)
    val input=ShortArray(BLOCK);val output=ShortArray(BLOCK)
    repeat(40){process(d,input,output,BLOCK,division,mode,fb)}
    val period=24000*(1 shl (division-5))
    val total=3*period+RATE/8
    val sums=Array(3){DoubleArray(4)}
    var pos=0
    while(pos<total) {
        val n=min(BLOCK,total-pos)
        for(j in 0 until n) {
            val t=pos+j
            input[j]=if(t<RATE/8) (2800*sin(2*PI*200*t/RATE)+2800*sin(2*PI*4000*t/RATE)).toInt().toShort() else 0
        }
        process(d,input,output,n,division,mode,fb)
        for(j in 0 until n) {
            val t=pos+j
            val repeat=t/period
            val offset=t%period
            if(repeat in 1..3 && offset in RATE/40 until RATE*3/40) {
                val y=output[j]/32767.0;val s=sums[repeat-1]
                val p=2*PI*200*offset/RATE;val q=2*PI*4000*offset/RATE
                s[0]+=y*sin(p);s[1]+=y*cos(p);s[2]+=y*sin(q);s[3]+=y*cos(q)
            }
        }
        pos+=n
    }
    return Array(3){k->val s=sums[k];Spectrum(hypot(s[0],s[1]),hypot(s[2],s[3]))}
}
fun main() {
    var cases=0
    // Compare first and third audible echoes from actual DSP, not a shelf
    // equation. Distinct test tones expose upper-mid accumulation.
    for(mode in 1..2) for(division in 5..9) {
        val high=burst(division,mode,90)
        val zero=burst(division,mode,0)
        check(high[0].low>1&&high[0].high>1)
        check(abs(high[0].low-zero[0].low)<0.02) {"first echo low changed"}
        check(abs(high[0].high-zero[0].high)<0.02) {"first echo high changed"}
        val lowRatio=high[2].low/high[0].low
        val highRatio=high[2].high/high[0].high
        check(lowRatio in 0.20..0.95) {"kick/body tail lost: $lowRatio"}
        check(highRatio<lowRatio*0.70) {"insufficient upper-mid damping: $highRatio vs $lowRatio"}
        println("CLEAN_TAIL mode=$mode division=$division lowRetention=$lowRatio highRetention=$highRatio")
        cases++
    }
    println("PASS (historical spectral reference): $cases real DSP clean-regeneration spectral cases")
}
