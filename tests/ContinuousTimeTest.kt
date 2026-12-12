package com.example.rotaryisolator

import kotlin.math.abs

fun main() {
    val r=ContinuousTimeRange
    check(r.milliseconds(0f)==20f)
    check(abs(r.milliseconds(100f)-24000f)<.01f)
    for (ms in listOf(20f,31.25f,500f,1000f,2000f,4000f,8000f,16000f,24000f)) {
        check(abs(r.milliseconds(r.percent(ms))-ms)<.02f)
    }
    check(abs(r.percent(500f)-40f)<.001f)
    check(abs(r.percent(4000f)-85f)<.001f)
    for (p in 0..999) check(r.milliseconds(p/10f)<r.milliseconds((p+1)/10f))
    for(mode in 0..2) {
        val timing=NativeFxTiming(48000, continuousTime = true)
        val trace=RawTapTrace(256)
        for(ms in listOf(20f,47f,500f,1234f,8000f,16000f,24000f,93f)) {
            repeat(20) { timing.render(trace,256,120f,2,true,ms,mode,0f,0f,false) }
            check(abs(trace.feedbackNext[255]-ms*48f)<2f) { "manual $mode $ms: "+trace.feedbackNext[255] }
        }
        // Knob sweep at block cadence, including alternating phase projections.
        // Neither the interval nor the audible phase can jump independently.
        val installed=trace.feedbackNext[255]
        val audible=trace.next[255]
        for(i in 0 until 30) {
            timing.render(trace,256,120f,2,true,200f+i*30f,mode,0f,if(i%2==0) 35f else -35f,false)
            check(abs(trace.feedbackNext[255]-installed)<2f)
            check(abs(trace.next[255]-audible)<2f)
        }
        repeat(30) { timing.render(trace,256,120f,2,true,1100f,mode,0f,-35f,false) }
        check(abs(trace.feedbackNext[255]-1100f*48f)<2f)
        check(abs(trace.next[255]-1065f*48f)<2f)
        repeat(30) { timing.render(trace,256,120f,2,false,93f,mode,0f,0f,false) }
        check(abs(trace.feedbackNext[255]-6000f)<2f)
    }
    println("CONTINUOUS_TIME_OK 20..24000 ms all modes; beat return")
}
