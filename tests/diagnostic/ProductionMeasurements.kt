package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val B=1024
private const val WINDOW=RATE*8
private const val WARM=RATE*24
private val BEATS=intArrayOf(2,4,8,16)
private fun db(r:Double)=20*log10(r.coerceAtLeast(1e-12))
private fun norm(a:ShortArray):Double=sqrt(a.sumOf{it.toDouble()*it})
private fun difference(a:ShortArray,b:ShortArray):Double{
    var e=0.0
    for(i in a.indices){val x=a[i].toDouble()-b[i];e+=x*x}
    return sqrt(e)
}
// Deterministic two-beat groove vs the same groove with changing notes,
// accents and spectrum on consecutive beats. Not a recording from Android.
private fun source(n:Int,vary:Boolean):Short{
    val beat=n/(RATE/2)
    val f=(n%(RATE/2)).toDouble()/RATE
    val part=if(vary) beat else beat%2
    val bass=55.0*2.0.pow((if(vary) (part*7)%12 else 0)/12.0)
    val chord=if(vary) 220.0*2.0.pow(((part/2)*5%12)/12.0) else 220.0
    val kick=0.29*sin(2*PI*(48*f+2.0*(1-exp(-f*22))))*exp(-f*15)
    val low=0.18*sin(2*PI*bass*f)*sin(PI*f*2).pow(2)
    val mid=(0.11*sin(2*PI*chord*f)+0.085*sin(2*PI*chord*2.01*f))*sin(PI*f*2).pow(2)
    val hatTime=f%0.125
    val hat=(0.10*sin(2*PI*6419*hatTime)+0.065*sin(2*PI*8171*hatTime))*exp(-hatTime*55)
    val accent=if(vary) 0.70+0.30*sin(part*1.17).pow(2) else 1.0
    return ((kick+low+mid+hat)*accent*32767).roundToInt().coerceIn(-32768,32767).toShort()
}
private fun render(d:Int,mode:Int,mask:Int,fb:Int,tone:Int,vary:Boolean):ShortArray{
    val dsp=DiagnosticAdapter();val input=ShortArray(B);val output=ShortArray(B)
    val result=ShortArray(WINDOW)
    var pos=0
    while(pos<WARM+WINDOW){
        val n=minOf(B,WARM+WINDOW-pos)
        for(i in 0 until n)input[i]=source(pos+i,vary)
        dsp.process(input,output,n,d,mode,mask,fb,tone,0f)
        for(i in 0 until n)if(pos+i>=WARM)result[pos+i-WARM]=output[i]
        pos+=n
    }
    return result
}
private fun mixMetrics(a:ShortArray,b:ShortArray,dry:ShortArray):DoubleArray{
    var eWet=0.0;var eMix=0.0;var corr=0.0;var da=0.0;var wa=0.0;var peak=0.0
    var clipped=0
    for(i in a.indices){
        val d=dry[i]/32768.0;val w=a[i]/32768.0;val delta=(a[i]-b[i])/32768.0
        eWet+=w*w;eMix+=(d+w)*(d+w);corr+=d*w;da+=d*d;wa+=w*w
        peak=maxOf(peak,abs(d+w));if(abs(d+w)>1.0)clipped++
    }
    val diff=difference(a,b)/32768.0
    return doubleArrayOf(db(diff/sqrt(eWet)),db(diff/sqrt(eMix)),corr/sqrt(da*wa).coerceAtLeast(1e-12),db(peak),100.0*clipped/a.size)
}
fun main(){
    for(vary in booleanArrayOf(false,true)){
        val dry=ShortArray(WINDOW){source(WARM+it,vary)}
        for(mode in intArrayOf(1,2))for(mask in intArrayOf(6,4)){
            val outputs=BEATS.indices.map{render(it+6,mode,mask,60,50,vary)}
            for(i in 1 until outputs.size){
                val x=mixMetrics(outputs[i-1],outputs[i],dry)
                println("DIVISION,$vary,$mode,$mask,${BEATS[i-1]},${BEATS[i]},${x.joinToString(",")}")
            }
            val base=outputs.last()
            for(fb in intArrayOf(0,90)){
                val x=mixMetrics(base,render(9,mode,mask,fb,50,vary),dry)
                println("FEEDBACK,$vary,$mode,$mask,16,60,$fb,${x.joinToString(",")}")
            }
            for(tone in intArrayOf(0,100)){
                val x=mixMetrics(base,render(9,mode,mask,60,tone,vary),dry)
                println("TONE,$vary,$mode,$mask,16,50,$tone,${x.joinToString(",")}")
            }
        }
    }
    println("METRIC_ORDER,relative_wet_difference_dB,relative_unclipped_dry_wet_difference_dB,correlation,estimated_sum_peak_dBFS,pct_over_full_scale")
}
