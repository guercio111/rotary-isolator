package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val B=1024
private const val BPM=126.91
private const val LAT=326.20
private const val WARM=RATE*24
private const val WINDOW=RATE*8
private val BEAT=60.0/BPM
private val MULT=doubleArrayOf(1.0,2.0,4.0,8.0,16.0)
private fun db(x:Double)=20*log10(x.coerceAtLeast(1e-12))
private fun source(n:Int):Double {
    val t=n.toDouble()/RATE
    val phase=t/BEAT-floor(t/BEAT)
    val part=floor(t/BEAT).toInt()
    val hatPhase=phase*4-floor(phase*4)
    val freq=220.0*2.0.pow(((part/2)*5%12)/12.0)
    val kick=.24*sin(2*PI*(30*phase+2.0*(1-exp(-phase*15))))*exp(-phase*8)
    val melody=.12*sin(2*PI*freq*phase*BEAT)*sin(PI*phase).pow(2)
    val hat=.11*(sin(2*PI*3200*hatPhase*BEAT/4)+.5*sin(2*PI*7111*hatPhase*BEAT/4))*exp(-hatPhase*12)
    return kick+melody+hat
}
private fun render(d:Int,fb:Int,mask:Int,err:Double,jitter:Boolean):DoubleArray {
    val dsp=DiagnosticAdapter();val input=ShortArray(B);val output=ShortArray(B)
    val transport=(LAT*RATE/1000).roundToInt()
    val dry=DoubleArray(WINDOW);val wet=DoubleArray(WINDOW);val mix=DoubleArray(WINDOW)
    var pos=0
    while(pos<WARM+WINDOW){
        val n=minOf(B,WARM+WINDOW-pos)
        for(i in 0 until n)input[i]=(source(pos+i)*32767).roundToInt().coerceIn(-32768,32767).toShort()
        // Residual correction is a deliberately simulated stress condition, not a measured jitter trace.
        val q=if(jitter) .8*sin(2*PI*.7*pos/RATE) else 0.0
        val period=BEAT*MULT[d]*1000
        var phase=-LAT+err+q
        // At long subdivisions 1404/1496 and 1567 use the same coordinates
        // for this measured latency. At 1 beat only, the older DSP wraps.
        if(d==0)phase=-LAT+err+q
        dsp.process(input,output,n,d+5,1,mask,fb,50,phase.toFloat())
        for(i in 0 until n)if(pos+i>=WARM){
            val k=pos+i-WARM
            // WET sample produced from the capture timeline at t arrives at t+LAT.
            // Compare it to the original source at that future physical time.
            dry[k]=source(pos+i+transport)
            wet[k]=output[i]/32768.0
            mix[k]=dry[k]+wet[k]
        }
        pos+=n
    }
    var dd=0.0;var ww=0.0;var dw=0.0;var mm=0.0;var peak=0.0;var clip=0
    var prev=0.0;var diff=0.0
    for(i in dry.indices){
        val a=dry[i];val b=wet[i];val m=mix[i]
        dd+=a*a;ww+=b*b;dw+=a*b;mm+=m*m
        peak=max(peak,abs(m));if(abs(m)>1)clip++
        if(i>0)diff+=(m-prev)*(m-prev)
        prev=m
    }
    return doubleArrayOf(db(sqrt(ww/dd)),dw/sqrt(dd*ww).coerceAtLeast(1e-12),db(peak),100.0*clip/WINDOW,db(sqrt(mm/dd)),db(sqrt(diff/mm)))
}
fun main(){
    for(d in 1..4)for(mask in intArrayOf(6,4))for(fb in intArrayOf(0,90)){
        for(err in doubleArrayOf(0.0,1.0,3.0)){
            println("TRANSPORT,${MULT[d]},$mask,$fb,$err,false,${render(d,fb,mask,err,false).joinToString(",")}")
        }
        println("TRANSPORT,${MULT[d]},$mask,$fb,0.0,true,${render(d,fb,mask,0.0,true).joinToString(",")}")
    }
    println("METRIC_ORDER,wet_relative_to_dry_dB,correlation,estimated_peak_dBFS,pct_over_full_scale,mix_relative_to_dry_dB,normalized_first_difference_dB")
}
