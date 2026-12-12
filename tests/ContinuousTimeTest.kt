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
    check(abs(r.milliseconds(40f,0)-200f)<.01f)
    check(abs(r.milliseconds(20f,1)-150f)<.01f)
    check(abs(r.milliseconds(60f,1)-1200f)<.01f)
    for(mode in 0..2) {
        for(p in 0..999) check(r.milliseconds(p/10f,mode)<r.milliseconds((p+1)/10f,mode))
        for(ms in listOf(20f,31.25f,150f,200f,500f,1200f,4000f,8000f,24000f)) {
            check(abs(r.milliseconds(r.percent(ms,mode),mode)-ms)<.03f)
            for(next in 0..2) {
                val mapped=r.percent(r.milliseconds(r.percent(ms,mode),mode),next)
                check(abs(r.milliseconds(mapped,next)-ms)<.05f)
            }
        }
        val timing=NativeFxTiming(48000, continuousTime = true)
        val trace=RawTapTrace(256)
        for(ms in listOf(20f,47f,500f,1234f,8000f,16000f,24000f,93f)) {
            repeat(20) { timing.render(trace,256,120f,2,true,ms,mode,0f,0f,false) }
            check(abs(trace.feedbackNext[255]-ms*48f)<2f) { "manual $mode $ms: "+trace.feedbackNext[255] }
        }
        repeat(30) { timing.render(trace,256,120f,2,false,93f,mode,0f,0f,false) }
        check(abs(trace.feedbackNext[255]-6000f)<2f)
    }
    println("CONTINUOUS_TIME_OK 20..24000 ms all modes; beat return")
}
