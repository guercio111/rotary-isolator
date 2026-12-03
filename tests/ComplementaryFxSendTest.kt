package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val B=1024
private const val W=24000
fun main(){
    val freqs=intArrayOf(320,500,800,1100,1500,2000,2500,3200,4000,5000,6500,8000,10000)
    val wave=DoubleArray(W){i->freqs.indices.sumOf{j->0.012*sin(2*PI*freqs[j]*i/RATE+0.73*j*j)}}
    val cosines=Array(freqs.size){j->DoubleArray(W){i->cos(2*PI*freqs[j]*i/RATE)}}
    val sines=Array(freqs.size){j->DoubleArray(W){i->sin(2*PI*freqs[j]*i/RATE)}}
    val dry=ShortArray(B);val wet=ShortArray(B)
    fun db(x:Double)=20*log10(x.coerceAtLeast(1e-12))
    fun fmt(x:Double)=String.format(java.util.Locale.US,"%.3f",x)
    // Same production tap scheduler and same band selection, only voicing differs.
    // The deliberately low signal level ensures no clipping anywhere in the
    // hypothetical dry + wet sum. The two signals are captured separately here.
    val metrics=mutableMapOf<String,Double>()
    for(complementary in listOf(false,true)) {
        val p=SchroederReverb(RATE,sendToneV10=false,historicalSelectableSend=true,restored1506Audio=true,complementaryFxBands=complementary)
        for(div in 6..9)for(mode in 0..2)for(band in intArrayOf(6,4))for(phase in floatArrayOf(0f,1f)){
            p.clear();dry.fill(0)
            fun run(){p.process(dry,wet,B,0,50,420,14000,false,false,300,
                delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=div,
                delayMode=mode,delayFeedbackPercent=0,delayTonePercent=50,
                fxLowEnabled=false,fxMidEnabled=band==6,fxHighEnabled=true,fxPhaseOffsetMs=phase)}
            repeat(110){run()}
            val period=RATE*(1 shl (div-6))
            val start=period+4096
            val dr=DoubleArray(W);val we=DoubleArray(W)
            var peak=0.0;var peakWet=0.0
            for(k in 0 until ceil((start+W).toDouble()/B).toInt()){
                for(i in 0 until B)dry[i]=(wave[(k*B+i)%W]*32767).roundToInt().toShort()
                run()
                for(i in 0 until B){
                    val n=k*B+i-start
                    if(n in 0 until W){
                        dr[n]=dry[i]/32768.0;we[n]=wet[i]/32768.0
                        peak=max(peak,abs(dr[n]+we[n]));peakWet=max(peakWet,abs(we[n]))
                    }
                }
            }
            check(peak<0.7 && peakWet<0.5){"Headroom diagnostic unexpectedly high peak"}
            val sumGain=DoubleArray(freqs.size);val wetGain=DoubleArray(freqs.size)
            val delta=DoubleArray(freqs.size)
            for(j in freqs.indices){
                var drc=0.0;var drs=0.0;var wec=0.0;var wes=0.0
                for(i in 0 until W){
                    drc+=dr[i]*cosines[j][i];drs+=dr[i]*sines[j][i]
                    wec+=we[i]*cosines[j][i];wes+=we[i]*sines[j][i]
                }
                val dm=hypot(drc,drs);val wm=hypot(wec,wes)
                sumGain[j]=db(hypot(drc+wec,drs+wes)/dm)
                wetGain[j]=db(wm/dm)
                // Relative phase only, measured from the actual DSP output.
                delta[j]=atan2(drc*wes-drs*wec,drc*wec+drs*wes)*180/PI
            }
            val key=(if(complementary)"complementary" else "1548")
            if(phase==0f)metrics["$key/$div/$mode/$band"]=sumGain.maxOrNull()!!-sumGain.minOrNull()!!
            println("COHERENT,$key,$div,$mode,$band,$phase,peak="+fmt(peak)+",sumRippleDb="+fmt(sumGain.maxOrNull()!!-sumGain.minOrNull()!!)+",wetRippleDb="+fmt(wetGain.maxOrNull()!!-wetGain.minOrNull()!!)+",sum="+sumGain.joinToString(":"){fmt(it)}+",phase="+delta.joinToString(":"){fmt(it)})
        }
    }
    for(div in 6..9)for(mode in 0..2)for(band in intArrayOf(6,4)){
        val old=metrics.getValue("1548/$div/$mode/$band")
        val fresh=metrics.getValue("complementary/$div/$mode/$band")
        println("RIPPLE,$div,$mode,$band,old="+fmt(old)+",new="+fmt(fresh))
        check(fresh<old){"No aligned spectral improvement $div/$mode/$band: $old -> $fresh"}
    }
    println("PASS: complementary crossover reduces aligned spectral ripple across all tested modes and long divisions")
}

// Diagnostic only. No timing or production audio modifications.

// Compare both MID+HIGH and HIGH alone before producing the trial APK.
