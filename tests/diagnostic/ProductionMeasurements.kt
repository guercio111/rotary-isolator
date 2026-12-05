package com.example.rotaryisolator
import kotlin.math.*
private const val R=48000
private const val B=1024
private fun db(x:Double)=20*log10(x.coerceAtLeast(1e-12))
private fun norm(x:Double)=sqrt(x)
private fun live(mask:Int,mode:Int,fb:Int,move:Boolean,sw:Boolean):DoubleArray {
    val dsp=DiagnosticAdapter()
    val input=ShortArray(B);val output=ShortArray(B)
    val warm=R*12;val total=warm+R*12
    var e=0.0;var high=0.0;var peak=0;var prev=0;var pos=0
    var clipped=0;var nout=0
    val windows=DoubleArray(12)
    while(pos<total){
        val n=minOf(B,total-pos)
        for(i in 0 until n){
            val t=(pos+i).toDouble()/R
            val v=0.18*sin(2*PI*438.3*t)+0.13*sin(2*PI*1787.7*t)+0.08*sin(2*PI*6571.2*t)
            input[i]=(v*32767).roundToInt().toShort()
        }
        val s=(pos-warm).coerceAtLeast(0).toDouble()/R
        val d=if(sw&&pos>=warm) intArrayOf(6,7,8,9)[(s/1.5).toInt()%4] else 6
        val phase=if(move&&pos>=warm) (-80+28*sin(2*PI*3.1*s)+0.7*sin(2*PI*12.7*s)).toFloat() else -80f
        dsp.process(input,output,n,d,mode,mask,fb,50,phase)
        for(i in 0 until n){
            val v=output[i].toInt();val diff=v-prev;prev=v
            if(pos+i>=warm){
                val k=(pos+i-warm)/R
                e+=v.toDouble()*v;high+=diff.toDouble()*diff
                windows[k]+=v.toDouble()*v;peak=max(peak,abs(diff))
                if(abs(v)>=32700)clipped++
                nout++
            }
        }
        pos+=n
    }
    return doubleArrayOf(norm(e/nout),norm(high/nout),peak.toDouble(),100.0*clipped/nout,*windows.map{norm(it/R)}.toDoubleArray())
}
// A tagged 100 ms burst, then silence. Switch to 4,8,16 and return
// to 2 while the 2-beat regeneration is still ringing. Quantify lost tail.
private fun tail(mask:Int,mode:Int,sw:Boolean):DoubleArray {
    val dsp=DiagnosticAdapter()
    val input=ShortArray(B);val output=ShortArray(B)
    repeat(80){dsp.process(input,output,B,6,mode,mask,90,50,0f)}
    val e=DoubleArray(9)
    var pos=0
    while(pos<9*R){
        val n=minOf(B,9*R-pos)
        input.fill(0)
        for(i in 0 until n){
            val t=pos+i
            if(t<R/10)input[i]=(4000*sin(2*PI*3200*t/R)*sin(PI*t/(R/10)).pow(2)).roundToInt().toShort()
        }
        val d=if(sw)when(pos/R){2->7;3->8;4->9;else->6} else 6
        dsp.process(input,output,n,d,mode,mask,90,50,0f)
        for(i in 0 until n){val v=output[i].toDouble();e[(pos+i)/R]+=v*v}
        pos+=n
    }
    return e.map{sqrt(it)}.toDoubleArray()
}
fun main(){
    for(mask in intArrayOf(6,4))for(mode in intArrayOf(1,2)){
        for(fb in intArrayOf(0,90))for(move in booleanArrayOf(false,true))for(sw in booleanArrayOf(false,true)){
            println("LIVE,$mask,$mode,$fb,$move,$sw,${live(mask,mode,fb,move,sw).joinToString(",")}")
        }
        for(sw in booleanArrayOf(false,true))println("TAIL,$mask,$mode,$sw,${tail(mask,mode,sw).joinToString(",")}")
    }
    println("LIVE_METRIC_ORDER,wet_rms,first_difference_rms,max_jump,clipped_pct,one_second_wet_rms")
    println("TAIL_METRIC_ORDER,one_second_l2_norm")
}
