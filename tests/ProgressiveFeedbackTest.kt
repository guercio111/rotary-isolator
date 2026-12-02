package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun runComparison(mode:Int,division:Int,fb:Int):Array<DoubleArray> {
    val d=SchroederReverb(RATE, legacySpectralCleanup=true)
    val old=Baseline1509Processor(RATE)
    val input=ShortArray(BLOCK);val output=ShortArray(BLOCK);val reference=ShortArray(BLOCK)
    val frequencies=intArrayOf(200,1000,3200,10000)
    val period=24000*(1 shl(division-5))
    val onset=RATE
    val total=onset+period*3+RATE/5
    val sums=Array(3){Array(4){DoubleArray(4)}}
    var pos=0
    while(pos<total) {
        val n=min(BLOCK,total-pos)
        for(j in 0 until n) {
            val t=pos+j
            input[j]=if(t in onset until onset+RATE/5) frequencies.sumOf { 1000.0*sin(2*PI*it*(t-onset)/RATE) }.toInt().toShort() else 0
        }
        d.process(input,output,n,0,50,420,14000,false,false,300,
            delayMixPercent=65,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
            delayDivision=division,delayManualMode=false,delayMode=mode,
            delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true)
        old.process(input,reference,n,0,50,420,14000,false,false,300,
            delayMixPercent=65,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
            delayDivision=division,delayManualMode=false,delayMode=mode,
            delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true)
        for(j in 0 until n) {
            val t=pos+j
            if(t<onset+2*period || mode==0 || fb<=20) {
                // The only intended difference in these paths is the +1 dB
                // linear return calibration; tolerate 16-bit quantization.
                check(abs(output[j].toDouble()-reference[j]*1.1220185)<=2.2) {"calibrated path differs mode=$mode beat=$division fb=$fb sample=$t"}
            }
            for(k in 0..2) {
                val start=onset+period*(k+1)
                if(t in start+RATE/25 until start+RATE*4/25) for(q in frequencies.indices) {
                    val p=2*PI*frequencies[q]*(t-start)/RATE; val s=sums[k][q]
                    s[0]+=output[j]*sin(p);s[1]+=output[j]*cos(p)
                    s[2]+=reference[j]*sin(p);s[3]+=reference[j]*cos(p)
                }
            }
        }
        pos+=n
    }
    return Array(3){k->DoubleArray(4){q->
        val s=sums[k][q];val ref=hypot(s[2],s[3])
        if(ref<10000)Double.NaN else 20*log10(hypot(s[0],s[1])/ref)-1.0
    }}
}
fun main() {
    var cases=0
    for(mode in 1..2) for(division in intArrayOf(5,7,9)) {
        runComparison(mode,division,20)
        val medium=runComparison(mode,division,60)
        val max=runComparison(mode,division,90)
        println("PROGRESSIVE_LOOP mode=$mode division=$division medium=${medium[1].contentToString()} maxSecond=${max[1].contentToString()} maxThird=${max[2].contentToString()}")
        check(max[0].all{abs(it)<0.025})
        check(max[1][2] in -5.2..-4.8)
        check(medium[1][2] in -4.7..-0.1)
        check(max[1][2]<medium[1][2])
        check(max[2][2] in -10.6..-9.4)
        for(k in 1..2){
            check(abs(max[k][0])<0.15)
            check(max[k][1] in -1.7..0.1)
            if(max[k][3].isFinite())check(max[k][3] in -1.2..0.1) {"high-band retention mode=$mode beat=$division echo=${k+1} deltaDb=${max[k][3]}"}
        }
        cases++
    }
    runComparison(0,5,90)
    println("PASS (historical spectral reference): $cases progressive feedback spectral comparisons; first repeat, low feedback and SHORT calibrated against 1509")
}
