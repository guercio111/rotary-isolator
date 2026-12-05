package com.example.rotaryisolator
import kotlin.math.*
fun main() {
    val n=2048
    val a=ShortArray(n*2){i->(12000*sin(2*PI*1000*(i/2)/48000)).toInt().toShort()}
    val calc=AudioCheck.Analyzer(n,48000)
    val same=calc.measure(a,a)
    check(abs(same.correlation-1)<1e-9)
    check(abs(same.sumRms-same.dryRms-6.0206)<0.001)
    check(abs(same.bands[2]-3.0103)<0.001)
    val opposite=calc.measure(a,ShortArray(a.size){(-a[it].toInt()).toShort()})
    check(abs(opposite.correlation+1)<1e-9 && opposite.sumPeak < -100)
    check(opposite.bands[2]< -100)
    val high=ShortArray(n*2){24000}
    check(calc.measure(high,high).over==1.0)
    val zero=calc.measure(a,ShortArray(a.size))
    check(zero.correlation.isNaN() && abs(zero.sumRms-zero.dryRms)<1e-9)
    // Verify observer on/off leaves PCM exactly identical with independent engines.
    val p=StereoFxProcessor(48000, historicalSelectableSend=true, restored1506Audio=true)
    val q=StereoFxProcessor(48000, historicalSelectableSend=true, restored1506Audio=true)
    val dry=a.copyOf(2048);val x=ShortArray(2048);val y=ShortArray(2048)
    for (i in 0 until 80) {
        p.beginAudioCheck(true)
        q.beginAudioCheck(false)
        p.process(dry,x,1024,0,50,20,20000,false,false,300,100,120f,true,300,2,500f,false,1,90,50,false,true,true)
        q.process(dry,y,1024,0,50,20,20000,false,false,300,100,120f,true,300,2,500f,false,1,90,50,false,true,true)
        check(x.contentEquals(y)) {"observer changed PCM at block "+i}
    }
    // Bypass must remove the dynamic gain, preserve delay processing, and
    // remain within the protected output ceiling. Exercise each mode.
    for (mode in listOf(1,2,0)) {
        p.setLimiterTestMode(mode)
        for (i in 0 until 40) {
            p.beginAudioCheck(true)
            p.process(dry,x,1024,0,50,20,20000,false,false,300,100,120f,true,300,2,500f,false,1,90,50,false,true,true)
            check(x.all { abs(it.toInt())<=29491 })
            if(mode==2 && i>2) check(p.observedMinGain()==1f && p.observedFraction(1024)==0f)
        }
    }
    println("PASS: known interference, clipping, silence, bit-identical observer output and limiter A/B safety")
}
