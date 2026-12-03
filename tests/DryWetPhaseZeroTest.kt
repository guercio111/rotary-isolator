package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private val fractions=doubleArrayOf(1.0/16,1.0/8,1.0/4,1.0/2,3.0/4,1.0,2.0,4.0,8.0,16.0)
private fun process(d:SchroederReverb,i:ShortArray,o:ShortArray,mode:Int,division:Int,offset:Float,mix:Int) {
    d.process(i,o,BLOCK,0,50,420,14000,false,false,300,
      delayMixPercent=mix,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
      delayDivision=division,delayManualMode=false,delayMode=mode,
      delayFeedbackPercent=0,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=offset)
}
// Simulate the transport as a fixed FIFO AFTER the real DSP. 80 ms is an
// illustrative assumption, not a measurement of the user's tablet.
private fun measure(mode:Int,division:Int,alignment:Double,mix:Int,frequency:Double):DoubleArray {
    val dsp=SchroederReverb(RATE,sendToneV10=true)
    val period=24000*fractions[division];val periodMs=period*1000/RATE
    val latency=80.0
    var offset=alignment-latency
    if(division<5){offset%=periodMs;if(offset>periodMs/2)offset-=periodMs;if(offset< -periodMs/2)offset+=periodMs}
    val queue=DoubleArray((RATE*latency/1000).roundToInt())
    var write=0;val i=ShortArray(BLOCK);val o=ShortArray(BLOCK)
    repeat(40){process(dsp,i,o,mode,division,offset.toFloat(),mix)}
    val warm=ceil((period+RATE*0.5)/BLOCK).toInt()
    val measureBlocks=ceil(RATE*0.5/BLOCK).toInt()
    var dry=0.0;var wet=0.0;var combined=0.0;var cross=0.0;var imag=0.0;var real=0.0;var count=0
    for(k in 0 until warm+measureBlocks){
        for(j in i.indices)i[j]=(1000*sin(2*PI*frequency*(k*BLOCK+j)/RATE)).roundToInt().toShort()
        process(dsp,i,o,mode,division,offset.toFloat(),mix)
        for(j in i.indices){
            val y=queue[write];queue[write]=o[j].toDouble();write=(write+1)%queue.size
            if(k>=warm){
                val x=i[j].toDouble();dry+=x*x;wet+=y*y;combined+=(x+y)*(x+y);cross+=x*y
                val phase=2*PI*frequency*(k*BLOCK+j)/RATE
                real+=y*sin(phase);imag+=y*cos(phase);count++
            }
        }
    }
    val g=10*log10(max(wet,1e-12)/dry)
    val total=10*log10(max(combined,1e-12)/dry)
    val corr=cross/sqrt(max(dry*wet,1e-12))
    check(g.isFinite()&&total.isFinite()&&corr.isFinite())
    // The energy identity quantifies interference without assigning it to
    // an Android mixer or claiming actual audible distortion on hardware.
    check(abs(combined-dry-wet-2*cross)<max(1.0,combined*1e-8))
    return doubleArrayOf(g,total,corr,atan2(imag,real))
}
fun main(){
    // Adjacent frequencies differ by half a cycle per effective delay.
    // Stationary delay changes phase, not its own magnitude response.
    // Test all divisions and all three effects at two send levels, centered
    // and offset by 0.125 ms (half a cycle at 4 kHz).
    for(mode in 0..2)for(division in 0..9)for(mix in intArrayOf(35,70)){
        val period=24000*fractions[division]
        val periodMs=period*1000/RATE
        val latency=80.0
        var offset=-latency
        if(division<5){offset%=periodMs;if(offset>periodMs/2)offset-=periodMs;if(offset< -periodMs/2)offset+=periodMs}
        val effective=(periodMs+offset+latency)/1000
        val f1=4000.0;val f2=f1+0.5/effective
        val a=measure(mode,division,0.0,mix,f1)
        val b=measure(mode,division,0.0,mix,f2)
        val c=measure(mode,division,0.125,mix,f1)
        val d=measure(mode,division,0.125,mix,f2)
        println("PHASE_AB mode=$mode division=$division mix=$mix effectiveMs="+effective*1000+" wetCentered="+a[0]+","+b[0]+" sumCentered="+a[1]+","+b[1]+" wetOffset="+c[0]+","+d[0]+" sumOffset="+c[1]+","+d[1]+" corrCentered="+a[2]+","+b[2]+" corrOffset="+c[2]+","+d[2])
    }
    println("PASS: fixed transport dry/wet simulation; 60 scenarios at feedback zero")
}
