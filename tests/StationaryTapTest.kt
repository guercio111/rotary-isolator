package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun checkNear(a:Float,b:Float,msg:String) {
    check(abs(a-b)<0.02f) {"$msg: $a != $b"}
}
private fun field(name:String)=SchroederReverb::class.java.getDeclaredField(name).apply { isAccessible=true }
private fun step(dsp:SchroederReverb, input:ShortArray, output:ShortArray, n:Int,
                 beat:Int, bpm:Float, phase:Float, feedback:Int=65) {
    dsp.process(input,output,n,0,50,420,14000,false,false,300,
        delayMixPercent=70,delayBpm=bpm,delayEnabled=true,delayFadeMs=300,
        delayDivision=beat,delayManualMode=false,delayMode=1,
        delayFeedbackPercent=feedback,delayTonePercent=50,
        fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=phase)
}
fun main() {
    val input=ShortArray(BLOCK)
    val out=ShortArray(BLOCK)
    val previous=field("previousHandoffPhaseSamples")
    val fixed=field("fixedPhaseHandoff")
    val from=field("delayTransitionFromSamples")
    val to=field("delayTransitionToSamples")
    var cases=0
    // Actual production DSP, nonzero continuous PCM, all five long divisions.
    for(beat in 5..9) for(bpm in floatArrayOf(90f,127f,170f)) {
        val dsp=SchroederReverb(RATE, sendToneV10=true)
        var sample=0
        fun tone(n:Int) {
            for(i in 0 until n) {
                input[i]=(7000*sin(2*PI*440*sample/RATE)+3500*sin(2*PI*733*sample/RATE)).toInt().toShort()
                sample++
            }
        }
        repeat(40) { tone(BLOCK);step(dsp,input,out,BLOCK,beat,bpm,-20f) }
        checkNear(dsp.getFxPhaseDelayMs(),-20f,"initial phase")
        val interval=to.getFloat(dsp)
        tone(48);step(dsp,input,out,48,beat,bpm,-28f)
        check(fixed.getBoolean(dsp)) {"phase change must be a fixed-tap handoff"}
        checkNear(previous.getFloat(dsp),-20f*RATE/1000f,"old tap")
        checkNear(dsp.getFxPhaseDelayMs(),-28f,"new tap")
        checkNear(from.getFloat(dsp),interval,"feedback old interval")
        checkNear(to.getFloat(dsp),interval,"feedback new interval")
        tone(48);step(dsp,input,out,48,beat,bpm,-24f)
        check(fixed.getBoolean(dsp))
        checkNear(previous.getFloat(dsp),-20f*RATE/1000f,"old tap stationary")
        checkNear(dsp.getFxPhaseDelayMs(),-28f,"new tap stationary")
        repeat(3) { tone(BLOCK);step(dsp,input,out,BLOCK,beat,bpm,-24f) }
        checkNear(dsp.getFxPhaseDelayMs(),-24f,"queued phase applied")
        checkNear(to.getFloat(dsp),interval,"repeat interval preserved")
        repeat(10) { tone(BLOCK);step(dsp,input,out,BLOCK,beat,bpm,-24f)
            check(!fixed.getBoolean(dsp))
            checkNear(dsp.getFxPhaseDelayMs(),-24f,"fixed phase")
        }
        cases++
    }
    println("PASS: $cases real DSP long-division stationary phase handoff cases")
}
