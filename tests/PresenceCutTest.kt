package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun process(d:SchroederReverb,i:ShortArray,o:ShortArray,n:Int,mode:Int,fb:Int,mask:Int) {
    d.process(i,o,n,0,50,420,14000,false,false,300,
        delayMixPercent=65,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
        delayDivision=5,delayManualMode=false,delayMode=mode,
        delayFeedbackPercent=fb,delayTonePercent=50,
        fxLowEnabled=mask and 1 != 0,fxMidEnabled=mask and 2 != 0,fxHighEnabled=mask and 4 != 0)
}
fun main() {
    // Execute the exact original processor and the new one on the same
    // PCM, using the original code under a distinct class name in this test.
    val frequencies=intArrayOf(200,1000,3200,10000)
    var cases=0
    for(mode in 0..2) for(mask in intArrayOf(7,3,2,4)) for(fb in intArrayOf(0,80)) {
        val d=SchroederReverb(RATE, legacySpectralCleanup=true)
        val old=Baseline1508Processor(RATE)
        val input=ShortArray(BLOCK); val output=ShortArray(BLOCK);val reference=ShortArray(BLOCK)
        val sums=Array(2){Array(4){DoubleArray(4)}}
        var pos=0
        val total=RATE*3
        while(pos<total) {
            val n=min(BLOCK,total-pos)
            for(j in 0 until n) {
                val t=pos+j
                input[j]=if(t>=RATE/2 && t<RATE*3/4) frequencies.sumOf { 1100.0*sin(2*PI*it*t/RATE) }.toInt().toShort() else 0
            }
            process(d,input,output,n,mode,fb,mask)
            old.process(input,reference,n,0,50,420,14000,false,false,300,
                delayMixPercent=65,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
                delayDivision=5,delayManualMode=false,delayMode=mode,
                delayFeedbackPercent=fb,delayTonePercent=50,
                fxLowEnabled=mask and 1 != 0,fxMidEnabled=mask and 2 != 0,fxHighEnabled=mask and 4 != 0)
            for(j in 0 until n) {
                val t=pos+j
                for(k in 0..1) {
                    val start=RATE*(2+k)/2
                    if(t in start+RATE/20 until start+RATE/5) {
                        for(q in frequencies.indices) {
                            val p=2*PI*frequencies[q]*t/RATE
                            val s=sums[k][q]
                            s[0]+=output[j]*sin(p);s[1]+=output[j]*cos(p)
                            s[2]+=reference[j]*sin(p);s[3]+=reference[j]*cos(p)
                        }
                    }
                }
            }
            pos+=n
        }
        for(k in 0..1) {
            if(k==1&&fb==0)continue
            val db=DoubleArray(4){q->
                val s=sums[k][q];val ref=hypot(s[2],s[3])
                if(ref<10000)Double.NaN else 20*log10(hypot(s[0],s[1])/ref)-1.0
            }
            if(db[0].isFinite())check(abs(db[0])<0.15) {"bass body altered: "+db.contentToString()}
            if(db[1].isFinite())check(db[1] in (if(k==0||mode==0) -0.65 else -1.6)..0.1) {"lower mids altered: "+db.contentToString()}
            if(db[2].isFinite()) {
                // First repeat and SHORT retain the 1509 return EQ exactly.
                // High-feedback later repeats additionally use loop damping.
                if(k==0||mode==0)check(db[2] in -3.2..-2.8) {"presence attenuation: "+db.contentToString()}
                else check(db[2] in -8.3..-2.8) {"regenerated presence attenuation: "+db.contentToString()}
            }
            if(db[3].isFinite())check(db[3] in (if(k==0||mode==0) -0.45 else -1.0)..0.1) {"air removed: "+db.contentToString()}
            if(mask==7)check(db.all{it.isFinite()}) {"full-band spectrum missing"}
            println("PRESENCE_COMPARE mode=$mode mask=$mask feedback=$fb echo=${k+1} deltaDb=${db.contentToString()}")
            cases++
        }
    }
    println("PASS (historical spectral reference): $cases real DSP presence comparisons against exact build 1508")
}
