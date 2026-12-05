package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val B=1024
private val BEATS=doubleArrayOf(1.0/16,1.0/8,0.25,0.5,0.75,1.0,2.0,4.0,8.0,16.0)
private fun period(d:Int)=(RATE*0.5*BEATS[d]).roundToInt()
private fun db(r:Double)=20*log10(r.coerceAtLeast(1e-12))
private fun runBurst(d:Int,mode:Int,mask:Int,fb:Int,tone:Int):DoubleArray {
    val dsp=DiagnosticAdapter()
    val input=ShortArray(B);val output=ShortArray(B)
    val p=period(d);val burst=minOf(2048,p/3);val phase=-5f
    fun block(n:Int) { dsp.process(input,output,n,d,mode,mask,fb,tone,phase) }
    repeat(55){block(B)}
    val starts=intArrayOf(p-240,2*p-240)
    val energy=DoubleArray(2);val peak=IntArray(2);val pos=IntArray(2){-1}
    val total=starts[1]+burst+512
    var offset=0
    while(offset<total){
        val n=minOf(B,total-offset)
        input.fill(0)
        for(i in 0 until n){
            val t=offset+i
            if(t<burst) input[i]=(4200*sin(2*PI*7000*t/RATE)*sin(PI*t/burst).pow(2)).roundToInt().toShort()
        }
        block(n)
        for(i in 0 until n){
            val t=offset+i;val x=output[i].toInt()
            for(j in 0..1)if(t in (starts[j]-8) until (starts[j]+burst+256)){
                energy[j]+=x.toDouble()*x
                if(abs(x)>peak[j]){peak[j]=abs(x);pos[j]=t}
            }
        }
        offset+=n
    }
    return doubleArrayOf(sqrt(energy[0]),sqrt(energy[1]),pos[0].toDouble(),pos[1].toDouble())
}
private fun fader(d:Int,mode:Int,mask:Int,move:Boolean):DoubleArray {
    val dsp=DiagnosticAdapter();val input=ShortArray(B);val output=ShortArray(B)
    val warm=period(d)+RATE;val total=warm+RATE*2
    var offset=0;var previous=0;var square=0.0;var sum=0.0;var count=0;var peak=0;var over=0
    val histogram=IntArray(65536)
    while(offset<total){
        val n=minOf(B,total-offset)
        for(i in 0 until n){
            val t=(offset+i).toDouble()/RATE
            input[i]=(2600*sin(2*PI*437.13*t)+1800*sin(2*PI*1871.5*t)+1200*sin(2*PI*6133.7*t)).roundToInt().toShort()
        }
        val step=(offset-warm).coerceAtLeast(0)/B
        val phase=if(move&&offset>=warm) (-40f+80f*abs((step%12)-6)/6f) else 0f
        dsp.process(input,output,n,d,mode,mask,60,50,phase)
        for(i in 0 until n){
            val v=output[i].toInt();val diff=abs(v-previous);previous=v
            if(offset+i>=warm){
                square+=diff.toDouble()*diff;sum+=v.toDouble()*v;count++
                peak=maxOf(peak,diff);histogram[diff.coerceAtMost(65535)]++
                if(diff>12000)over++
            }
        }
        offset+=n
    }
    var cumulative=0;var p99=0
    for(i in histogram.indices){cumulative+=histogram[i];if(cumulative>=count*0.99){p99=i;break}}
    return doubleArrayOf(sqrt(square/count),sqrt(sum/count),p99.toDouble(),peak.toDouble(),100.0*over/count)
}
fun main(){
    println("TIMING,beat,expected_interval_frames,measured_interval_frames,first_peak_frame,second_peak_frame")
    for(d in BEATS.indices){
        val x=runBurst(d,1,6,90,50)
        println("TIMING,${BEATS[d]},${period(d)},${x[3]-x[2]},${x[2]},${x[3]}")
    }
    println("CONTROL,beat,mode,mask,feedback,tone,first_norm,second_norm,second_relative_db")
    for(mode in 0..2)for(mask in intArrayOf(6,4)){
        for(fb in intArrayOf(0,22,45,67,90)){
            val x=runBurst(6,mode,mask,fb,50)
            println("CONTROL,2,$mode,$mask,$fb,50,${x[0]},${x[1]},${db(x[1]/x[0].coerceAtLeast(1.0))}")
        }
        for(tone in intArrayOf(0,25,75,100)){
            val x=runBurst(6,mode,mask,90,tone)
            println("CONTROL,2,$mode,$mask,90,$tone,${x[0]},${x[1]},${db(x[1]/x[0].coerceAtLeast(1.0))}")
        }
        for(d in intArrayOf(7,8,9)){
            for(fb in intArrayOf(0,90)){
                val x=runBurst(d,mode,mask,fb,50)
                println("CONTROL,${BEATS[d]},$mode,$mask,$fb,50,${x[0]},${x[1]},${db(x[1]/x[0].coerceAtLeast(1.0))}")
            }
        }
    }
    println("FADER,beat,mode,mask,moving,derivative_rms,wet_rms,p99_jump,max_jump,pct_over_12000")
    for(d in intArrayOf(6,9))for(mode in intArrayOf(1,2))for(mask in intArrayOf(6,4))for(move in booleanArrayOf(false,true)){
        val x=fader(d,mode,mask,move)
        println("FADER,${BEATS[d]},$mode,$mask,$move,${x.joinToString(",")}")
    }
}
