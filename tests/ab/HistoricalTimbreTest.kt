package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private val names=arrayOf("1501","1503","1504","1523","1523_old_limiter","1523_unity_return","1523_matched")
private class Engine(val name:String,val processor:Any,val step:(ShortArray,ShortArray,Int,Int,Int,Float,Int)->Unit){
    private val limiter=processor.javaClass.getDeclaredField("delayLimiter").apply{isAccessible=true}
    fun gain()=limiter.getFloat(processor)
}
private fun engine(which:Int):Engine {
    if(which==0){
        val d=Dsp1501(RATE)
        return Engine(names[0],d){input,out,mode,division,feedback,phase,mix->
            d.process(input,out,BLOCK,0,50,420,14000,false,false,300,
                delayMixPercent=mix,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
                delayDivision=division,delayManualMode=false,delayMode=mode,
                delayFeedbackPercent=feedback,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=phase)
        }
    }
    else if(which==1){
        val d=Dsp1503(RATE)
        return Engine(names[1],d){input,out,mode,division,feedback,phase,mix->
            d.process(input,out,BLOCK,0,50,420,14000,false,false,300,
                delayMixPercent=mix,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
                delayDivision=division,delayManualMode=false,delayMode=mode,
                delayFeedbackPercent=feedback,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=phase)
        }
    }
    else if(which==2){
        val d=Dsp1504(RATE)
        return Engine(names[2],d){input,out,mode,division,feedback,phase,mix->
            d.process(input,out,BLOCK,0,50,420,14000,false,false,300,
                delayMixPercent=mix,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
                delayDivision=division,delayManualMode=false,delayMode=mode,
                delayFeedbackPercent=feedback,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=phase)
        }
    }
    else if(which==3){
        val d=SchroederReverb(RATE,sendToneV10=true)
        return Engine(names[3],d){input,out,mode,division,feedback,phase,mix->
            d.process(input,out,BLOCK,0,50,420,14000,false,false,300,
                delayMixPercent=mix,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
                delayDivision=division,delayManualMode=false,delayMode=mode,
                delayFeedbackPercent=feedback,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=phase)
        }
    }
    else if(which==4){
        val d=Dsp1523OldLimiter(RATE,sendToneV10=true)
        return Engine(names[4],d){input,out,mode,division,feedback,phase,mix->
            d.process(input,out,BLOCK,0,50,420,14000,false,false,300,
                delayMixPercent=mix,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
                delayDivision=division,delayManualMode=false,delayMode=mode,
                delayFeedbackPercent=feedback,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=phase)
        }
    }
    else if(which==5){
        val d=Dsp1523UnityReturn(RATE,sendToneV10=true)
        return Engine(names[5],d){input,out,mode,division,feedback,phase,mix->
            d.process(input,out,BLOCK,0,50,420,14000,false,false,300,
                delayMixPercent=mix,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
                delayDivision=division,delayManualMode=false,delayMode=mode,
                delayFeedbackPercent=feedback,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=phase)
        }
    }
    else if(which==6){
        val d=Dsp1523Matched(RATE,sendToneV10=true)
        return Engine(names[6],d){input,out,mode,division,feedback,phase,mix->
            d.process(input,out,BLOCK,0,50,420,14000,false,false,300,
                delayMixPercent=mix,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
                delayDivision=division,delayManualMode=false,delayMode=mode,
                delayFeedbackPercent=feedback,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=phase)
        }
    }
    error("unknown DSP")
}
private data class Measurement(val wave:ShortArray,val rms:Double,val minGain:Float,val limited:Double)
private fun run(which:Int,mode:Int,division:Int,fb:Int,amplitude:Int,kind:Int):Measurement {
    val e=engine(which);val i=ShortArray(BLOCK);val o=ShortArray(BLOCK)
    val period=24000*(1 shl (division-5))
    val blocks=(period*7+RATE)/BLOCK
    val wave=ShortArray(blocks*BLOCK)
    var minGain=1f;var limited=0;var count=0;var energy=0.0
    repeat(40){e.step(i,o,mode,division,fb,0f,70)}
    for(k in 0 until blocks){
        for(j in i.indices){
            val t=k*BLOCK+j; val beat=t%24000
            val v=when(kind){
                0->sin(2*PI*4000*t/RATE)
                1->sin(2*PI*(4000.0+RATE.toDouble()/period/2)*t/RATE)
                else -> (0.50*sin(2*PI*110*t/RATE)+0.30*sin(2*PI*733*t/RATE)+0.20*sin(2*PI*3200*t/RATE))*(0.2+0.8*exp(-beat/2200.0))
            }
            i[j]=(amplitude*v).roundToInt().coerceIn(-32768,32767).toShort()
        }
        e.step(i,o,mode,division,fb,0f,70)
        o.copyInto(wave,k*BLOCK)
        if(k*BLOCK>=period*5){
            val g=e.gain();minGain=min(minGain,g);if(g<0.999f)limited++;count++
            for(v in o)energy+=v.toDouble()*v
        }
    }
    return Measurement(wave,sqrt(energy/(count*BLOCK)),minGain,limited.toDouble()/count)
}
private fun compare(a:ShortArray,b:ShortArray):Double{
    var aa=0.0;var ab=0.0;var bb=0.0
    for(i in a.indices){val x=a[i].toDouble();val y=b[i].toDouble();aa+=x*x;ab+=x*y;bb+=y*y}
    val scale=ab/max(bb,1.0); var error=0.0
    for(i in a.indices){val d=a[i]-scale*b[i];error+=d*d}
    return 10*log10(max(error,1e-12)/max(aa,1.0))
}
fun main(){
    for(mode in 0..2)for(division in intArrayOf(5,6,8))for(fb in intArrayOf(0,90)){
        var reference:Measurement?=null
        for(which in names.indices){
            val a=run(which,mode,division,fb,500,0)
            val b=run(which,mode,division,fb,500,1)
            val music=run(which,mode,division,fb,26000,2)
            if(reference==null)reference=music
            val delta=compare(reference!!.wave,music.wave)
            val comb=20*log10(max(a.rms,0.01)/max(b.rms,0.01))
            println("HIST_AB version=${names[which]} mode=$mode beat=${1 shl(division-5)} fb=$fb combDb=$comb quietRms=${a.rms} musicRms=${music.rms} minLimiter=${music.minGain} limiterBlocks=${music.limited} matchedResidualDb=$delta")
            check(a.rms.isFinite()&&b.rms.isFinite()&&music.rms.isFinite())
        }
    }
    println("PASS: historical A/B diagnostic (synthetic signals, no device playback)")
}
