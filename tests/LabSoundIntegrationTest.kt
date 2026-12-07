package com.example.rotaryisolator

import kotlin.math.*

// Actual production path, not a surrogate delay implementation.
fun main() {
    val rate=48000
    val n=1024
    val p=StereoFxProcessor(rate,n,historicalSelectableSend=true,restored1506Audio=true)
    val input=ShortArray(2*n)
    val output=ShortArray(2*n)
    p.setLimiterTestMode(17)
    fun block(div:Int, mode:Int, fb:Int, impulse:Boolean=false) {
        input.fill(0)
        if(impulse){ input[0]=16384; input[1]=16384 }
        p.process(input,output,n,0,50,20,20000,false,false,300,
            100,120f,true,300,div,500f,false,mode,fb,50,true,true,true)
    }
    fun warm(div:Int,mode:Int,fb:Int) {
        p.requestDelayReset()
        repeat(48){block(div,mode,fb)}
    }
    val periods=intArrayOf(1500,3000,6000,12000,18000,24000,48000,96000,192000,384000)
    try {
        for((div,period) in periods.withIndex()) {
            warm(div,1,0)
            check(abs(p.rawTapMs()-period*1000f/rate)<.1f) {"tap mismatch div=$div ${p.rawTapMs()}"}
            var first=-1
            var peak=0
            for(b in 0..(period+1024)/n) {
                block(div,1,0,b==0)
                for(i in 0 until n) {
                    check(output[2*i]==output[2*i+1]) {"mono mismatch"}
                    val a=abs(output[2*i].toInt())
                    if(a>100 && first<0) first=b*n+i
                    peak=max(peak,a)
                }
            }
            println("JNI_DIVISION div=$div expected=$period first=$first peak=$peak")
            check(first==period) {"production JNI division $div expected $period got $first"}
            check(peak in 7800..7900)
        }
        // Verify actual feedback tail at the same division, without touching phase.
        for(mode in 0..2) {
            val period=6000
            warm(2,mode,90)
            val repeatPeaks=IntArray(6)
            for(b in 0..(period*6)/n) {
                block(2,mode,90,b==0)
                for(i in 0 until n) {
                    val frame=b*n+i
                    val repeat=frame/period
                    if(repeat in 1..6)
                        repeatPeaks[repeat-1]=max(repeatPeaks[repeat-1],abs(output[2*i].toInt()))
                }
            }
            println("JNI_FEEDBACK mode=$mode peaks=${repeatPeaks.joinToString()}")
            check(repeatPeaks[0]>1000 && repeatPeaks[1]>100)
            if(mode<2)check(abs(repeatPeaks[1].toFloat()/repeatPeaks[0]-(if(mode==0).42f else .80f))<.015)
        }
    } finally { p.closeNative() }
}
