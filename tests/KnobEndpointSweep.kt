package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val B=1024
private fun db(r:Double)=20*log10(r.coerceAtLeast(1e-10))
private data class Measurement(val wet:Double,val sum:Double,val peak:Double,val repeat:Double)
fun main(){
    val dsp=SchroederReverb(RATE,sendToneV10=true,historicalSelectableSend=true,historicalVoicing1174=true)
    val input=ShortArray(B);val output=ShortArray(B)
    fun tick(mode:Int,band:Int,division:Int,level:Int,feedback:Int,tone:Int){
        dsp.process(input,output,B,0,50,420,14000,false,false,300,
            delayMixPercent=level,delayBpm=120f,delayEnabled=true,delayDivision=division,
            delayMode=mode,delayFeedbackPercent=feedback,delayTonePercent=tone,
            fxLowEnabled=(band and 1)!=0,fxMidEnabled=(band and 2)!=0,fxHighEnabled=(band and 4)!=0,fxPhaseOffsetMs=0f)
    }
    fun measure(mode:Int,band:Int,division:Int,level:Int,feedback:Int,tone:Int,frequency:Double):Measurement{
        dsp.clear()
        var wet=0.0;var sum=0.0;var dry=0.0;var peak=0.0
        for(k in 0 until 150){
            for(i in 0 until B){
                val n=k*B+i
                val x=if(frequency>0) sin(2*PI*frequency*n/RATE)*0.20 else
                    0.075*(sin(2*PI*700*n/RATE)+sin(2*PI*1300*n/RATE)+sin(2*PI*3100*n/RATE)+sin(2*PI*6700*n/RATE))
                input[i]=(x*32767).roundToInt().toShort()
            }
            tick(mode,band,division,level,feedback,tone)
            if(k>=125)for(i in 0 until B){
                val x=input[i]/32768.0;val y=output[i]/32768.0
                dry+=x*x;wet+=y*y;sum+=(x+y)*(x+y);peak=max(peak,abs(y))
            }
        }
        // Independent impulse probe: measure first and second repeat energy,
        // not perceived echo strength against an already-playing periodic source.
        dsp.clear();input.fill(0);repeat(100){tick(mode,band,division,level,feedback,tone)}
        val period=if(division==2)6000 else 24000
        var first=0.0;var second=0.0
        for(k in 0 until (2*period+2048+B-1)/B){
            input.fill(0);if(k==0)input[0]=8192
            tick(mode,band,division,level,feedback,tone)
            for(i in 0 until B){
                val n=k*B+i;val y=output[i]/32768.0
                if(n in period until period+1024)first+=y*y
                if(n in 2*period until 2*period+1024)second+=y*y
            }
        }
        return Measurement(db(sqrt(wet/dry)),db(sqrt(sum/dry)),peak,db(sqrt(second/first.coerceAtLeast(1e-12))))
    }
    println("SWEEP,mode,band,division,knob,value,freq,wet_dB_vs_dry,synthetic_sum_dB_vs_dry,wet_peak,second_vs_first_dB")
    fun row(mode:Int,band:Int,div:Int,knob:String,v:Int,level:Int,fb:Int,tone:Int,freq:Double){
        val m=measure(mode,band,div,level,fb,tone,freq)
        check(m.wet.isFinite()&&m.sum.isFinite()&&m.repeat.isFinite())
        println("SWEEP,$mode,$band,$div,$knob,$v,$freq,${m.wet},${m.sum},${m.peak},${m.repeat}")
    }
    for(mode in 0..2)for(band in intArrayOf(6,4,7)){
        for(v in 0..100 step 10)row(mode,band,5,"tone",v,70,45,v,0.0)
        for(v in 0..90 step 10)row(mode,band,5,"feedback",v,70,v,50,0.0)
        for(v in 0..100 step 10)row(mode,band,5,"level",v,v,45,50,0.0)
    }
    for(mode in 0..2)for(band in intArrayOf(6,4))for(div in intArrayOf(2,5))
        for(freq in doubleArrayOf(1000.0,1001.0,4000.0,4001.0,8000.0))
            for(v in intArrayOf(0,45,90))row(mode,band,div,"feedback_sine",v,70,v,50,freq)
    println("PASS: knob sweep complete; sum is synthetic, not an Android mixer measurement")
}

// Run endpoint sweep on the unmodified 1536 audio processor.
