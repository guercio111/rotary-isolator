package com.example.rotaryisolator

import kotlin.math.*

/** Run the actual production audio processor, not a duplicate timing formula. */
private const val RATE = 48000
private const val BLOCK = 1024
private val fractions = doubleArrayOf(1.0/16,1.0/8,1.0/4,1.0/2,3.0/4,1.0,2.0,4.0,8.0,16.0)
private val names = arrayOf("1/16","1/8","1/4","1/2","3/4","1","2","4","8","16")
private var checks = 0

private fun verify(ok: Boolean, label: String) {
    checks++
    check(ok) { label }
}

private fun process(dsp: SchroederReverb, input: ShortArray, out: ShortArray, count: Int,
                    bpm: Float, division: Int, mode: Int, feedback: Int, phaseMs: Float) {
    dsp.process(input,out,count,
        mixPercent=0,roomSize=50,hpHz=420,lpHz=14000,freeze=false,inputEnabled=false,fadeMs=300,
        delayMixPercent=70,delayBpm=bpm,delayEnabled=true,delayFadeMs=300,
        delayDivision=division,delayManualMode=false,delayMode=mode,
        delayFeedbackPercent=feedback,delayTonePercent=50,
        fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=phaseMs)
}

private fun wrap(ms: Double,p: Double): Double {
    var r=ms%p
    if(r>p/2)r-=p
    if(r< -p/2)r+=p
    return r
}

private fun measure(bpm: Float, division: Int, mode: Int, feedback: Int, phaseMs: Float) {
    val dsp=SchroederReverb(RATE, sendToneV10=true)
    val input=ShortArray(BLOCK)
    val output=ShortArray(BLOCK)
    val period=60000.0/bpm*fractions[division]
    val expected=(period+phaseMs)*RATE/1000
    // Warm up gain and settle both read taps before sending one impulse.
    repeat(40) { process(dsp,input,output,BLOCK,bpm,division,mode,feedback,phaseMs) }
    val total=ceil((period*(if(feedback==0)1 else 2)+abs(phaseMs)+25)*RATE/1000).toInt()
    val second=expected+period*RATE/1000
    var firstPeak=0
    var firstAt=-1
    var secondPeak=0
    var secondAt=-1
    var earliest=-1
    var pos=0
    while(pos<total) {
        val n=min(BLOCK,total-pos)
        input.fill(0)
        if(pos==0)input[0]=20000
        process(dsp,input,output,n,bpm,division,mode,feedback,phaseMs)
        for(i in 0 until n) {
            val a=abs(output[i].toInt())
            val at=pos+i
            if(a>15&&earliest<0)earliest=at
            if(at<second-period*RATE/1000*0.4) {
                if(a>firstPeak){firstPeak=a;firstAt=at}
            } else if(a>secondPeak){secondPeak=a;secondAt=at}
        }
        pos+=n
    }
    val label="BPM=$bpm mode=$mode beat=${names[division]} phase=$phaseMs feedback=$feedback"
    val firstMs=firstAt*1000.0/RATE
    val error=abs(firstAt-expected)*1000.0/RATE
    println("DSP_TIMING $label expected=${"%.3f".format(java.util.Locale.US,period+phaseMs)}ms actual=${"%.3f".format(java.util.Locale.US,firstMs)}ms peak=$firstPeak firstSample=$earliest secondSample=$secondAt secondPeak=$secondPeak")
    verify(firstPeak>100,"$label missing audible first repeat")
    verify(error<1.0,"$label first delay error $error ms")
    if(feedback>0){
        verify(secondPeak>10,"$label missing feedback repeat")
        verify(abs((secondAt-firstAt)*1000.0/RATE-period)<2.0,"$label wrong repeat interval")
    }
}

fun main() {
    // All ten buttons, all three voicings. Each trial is a fresh real DSP
    // with an isolated impulse, so a repeating kick cannot disguise delay length.
    val phase = FxPhaseTrim()
    for(mode in 0..2) for(division in fractions.indices) {
        val period=60000.0/127*fractions[division]
        measure(127f,division,mode,0,phase.playbackOffsetMs(division,false,-290.0,period).toFloat())
    }
    // Test the short subdivisions at other tempos and both feedback/first echo.
    for(bpm in floatArrayOf(90f,150f,180f)) for(division in 0..1) {
        val period=60000.0/bpm*fractions[division]
        measure(bpm,division,1,65,wrap(-173.5,period).toFloat())
    }
    for(division in 5..8) {
        val period=60000.0/127*fractions[division]
        measure(127f,division,1,65,phase.playbackOffsetMs(division,false,-290.0,period).toFloat())
    }
    println("PASS: $checks real DSP impulse timing assertions")
}
