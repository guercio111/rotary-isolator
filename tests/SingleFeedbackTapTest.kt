package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun field(name:String)=SchroederReverb::class.java.getDeclaredField(name).apply{isAccessible=true}
private fun step(d:SchroederReverb,i:ShortArray,o:ShortArray,n:Int,bpm:Float,division:Int,mode:Int,fb:Int=90) {
    d.process(i,o,n,0,50,420,14000,false,false,300,
        delayMixPercent=65,delayBpm=bpm,delayEnabled=true,delayFadeMs=300,
        delayDivision=division,delayManualMode=false,delayMode=mode,
        delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true)
}
fun main() {
    val tap=SchroederReverb::class.java.getDeclaredMethod("singleFeedbackTap",Float::class.javaPrimitiveType,Float::class.javaPrimitiveType,Float::class.javaPrimitiveType).apply{isAccessible=true}
    val from=field("delayTransitionFromSamples");val to=field("delayTransitionToSamples")
    val position=field("delayTransitionPosition");val length=field("delayTransitionLength")
    val switching=field("delayDivisionSwitch")
    val tone=field("delayFeedbackToneState")
    val alpha=field("smoothedDelayFeedbackToneAlpha")
    val dry=field("delayBuffer");val dub=field("dubDirectBuffer")
    val tags=field("delayRegenerationEpoch")
    val pos=field("delayWriteIndex")
    val epoch=field("feedbackEpoch");val previous=field("previousFeedbackEpoch")
    val i=ShortArray(BLOCK);val o=ShortArray(BLOCK)
    var checks=0
    // Disjoint impulses of opposing polarity demonstrate that the two loop
    // taps are never added. Test the actual processor's helper and its use.
    val d=SchroederReverb(RATE)
    for(k in 0..100) {
        val b=k/100f
        val oldOnly=tap.invoke(d,0.2f,0f,b) as Float
        val newOnly=tap.invoke(d,0f,-0.4f,b) as Float
        check(if(b<0.5f)newOnly==0f else oldOnly==0f)
        checks++
    }
    for(mode in 0..2) for(division in intArrayOf(0,1,5,7,9)) {
        val dsp=SchroederReverb(RATE)
        repeat(40){step(dsp,i,o,BLOCK,120f,division,mode)}
        val interval=to.getFloat(dsp)
        val n=length.getInt(dsp)
        val buffer=(if(mode==2)dub else dry).get(dsp) as FloatArray
        val tag=tags.get(dsp) as IntArray
        val write=pos.getInt(dsp)
        val oldDelay=interval
        // Model a pending same-division tempo correction with two
        // stationary read heads, feeding known distinct PCM windows.
        val newDelay=interval*0.99f
        val indexOld=Math.floorMod(write-oldDelay.toInt(),buffer.size)
        val indexNew=Math.floorMod(write-newDelay.toInt(),buffer.size)
        // The shortest interval is 1500 frames; 1% gives separate windows.
        for(k in -3..3) {
            val a=Math.floorMod(indexOld+k,buffer.size)
            val b=Math.floorMod(indexNew+k,buffer.size)
            buffer[a]=0.2f;buffer[b]=-0.4f;tag[a]=0;tag[b]=0
        }
        check(epoch.getInt(dsp)==previous.getInt(dsp))
        from.setFloat(dsp,oldDelay);to.setFloat(dsp,newDelay)
        switching.setBoolean(dsp,true)
        // First quarter of handoff: new loop must not be mixed into old.
        position.setInt(dsp,n/4)
        val p=(n/4).toFloat()/n
        val blend=p*p*(3-2*p)
        val expected=tap.invoke(dsp,0.2f,-0.4f,blend) as Float
        tone.setFloat(dsp,0f)
        step(dsp,i,o,1,120f,division,mode)
        check(abs(tone.getFloat(dsp)-alpha.getFloat(dsp)*expected)<0.00005f) {"production feedback mixed two taps mode=$mode division=$division"}
        checks++
    }
    // Compare steady-state output and memory with the exact 1513 DSP.
    for(mode in 0..2) {
        val dsp=SchroederReverb(RATE, legacySpectralCleanup=true)
        val original=Baseline1513Processor(RATE)
        val ref=ShortArray(BLOCK)
        var sample=0
        var energy=0.0;var refEnergy=0.0
        repeat(180) { block ->
            for(k in 0 until BLOCK) {
                i[k]=(1200*sin(2*PI*997*sample/RATE)+700*sin(2*PI*110*sample/RATE)).toInt().toShort()
                sample++
            }
            step(dsp,i,o,BLOCK,120f,2,mode,65)
            original.process(i,ref,BLOCK,0,50,420,14000,false,false,300,
                delayMixPercent=65,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
                delayDivision=2,delayManualMode=false,delayMode=mode,
                delayFeedbackPercent=65,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true)
            if(block>=40)for(k in 0 until BLOCK) {
                check(abs(o[k].toDouble()-ref[k]*1.1220185)<=2.2) {"steady state changed beyond calibration"}
                energy+=o[k].toDouble()*o[k];refEnergy+=ref[k].toDouble()*ref[k]
            }
        }
        val gainDb=10*log10(energy/refEnergy)
        check(gainDb in 0.97..1.03)
        println("RETURN_GAIN mode=$mode gainDb=$gainDb")
        checks++
    }
    println("PASS: $checks single-loop handoff and calibrated return checks")
}
