package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val B=1024
private val divisors=doubleArrayOf(1.0/16,1.0/8,1.0/4,0.5,0.75,1.0,2.0,4.0,8.0,16.0)
private typealias Run = (ShortArray,ShortArray,Int)->Unit
private fun processor(v:String,mode:Int,division:Int,fb:Int,band:Int,phase:Float):Run {
    val low=band==0;val mid=band!=2;val high=true
    return when(v){
        "812"->{val p=Audio812(RATE);{i,o,n->p.process(i,o,n,0,50,420,14000,false,false,300,delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=division,delayMode=mode,delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=low,fxMidEnabled=mid,fxHighEnabled=high,fxPhaseOffsetMs=phase)}}
        "1174"->{val p=Audio1174(RATE);{i,o,n->p.process(i,o,n,0,50,420,14000,false,false,300,delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=division,delayMode=mode,delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=low,fxMidEnabled=mid,fxHighEnabled=high,fxPhaseOffsetMs=phase)}}
        "1501"->{val p=Audio1501(RATE);{i,o,n->p.process(i,o,n,0,50,420,14000,false,false,300,delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=division,delayMode=mode,delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=low,fxMidEnabled=mid,fxHighEnabled=high,fxPhaseOffsetMs=phase)}}
        "1525"->{val p=SchroederReverb(RATE,sendToneV10=true);{i,o,n->p.process(i,o,n,0,50,420,14000,false,false,300,delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=division,delayMode=mode,delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=low,fxMidEnabled=mid,fxHighEnabled=high,fxPhaseOffsetMs=phase)}}
        else->{val p=Audio1525BandDiagnostic(RATE,sendToneV10=true);{i,o,n->p.process(i,o,n,0,50,420,14000,false,false,300,delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=division,delayMode=mode,delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=low,fxMidEnabled=mid,fxHighEnabled=high,fxPhaseOffsetMs=phase)}}
    }
}
private fun impulse(v:String,mode:Int,division:Int,fb:Int,band:Int,phase:Float=0f):DoubleArray {
    val process=processor(v,mode,division,fb,band,phase)
    val input=ShortArray(B);val output=ShortArray(B)
    repeat(100){process(input,output,B)}
    val period=(RATE*0.5*divisors[division]).roundToInt()
    val size=period*3+RATE/10
    val a=DoubleArray(size)
    var pos=0
    while(pos<size){
        val n=minOf(B,size-pos);input.fill(0);if(pos==0)input[0]=8192
        process(input,output,n)
        for(j in 0 until n)a[pos+j]=output[j]/8192.0
        pos+=n
    }
    return a
}
private fun peak(a:DoubleArray,start:Int,end:Int):Int{
    var k=start.coerceAtLeast(0)
    for(i in k until minOf(end,a.size))if(abs(a[i])>abs(a[k]))k=i
    return k
}
private fun rms(a:DoubleArray,start:Int,end:Int):Double = sqrt((start.coerceAtLeast(0) until minOf(end,a.size)).sumOf{a[it]*a[it]})
private fun amplitude(a:DoubleArray,start:Int,end:Int,hz:Double):Double{
    var re=0.0;var im=0.0
    for(i in start.coerceAtLeast(0) until minOf(end,a.size)){val t=2*PI*hz*(i-start)/RATE;re+=a[i]*cos(t);im-=a[i]*sin(t)}
    return sqrt(re*re+im*im)
}
private fun f(v:Double)="%.5f".format(java.util.Locale.US,v)
fun main(){
    println("HISTORICAL IMPULSE: all engines receive identical PCM; no physical mixer or clock modeled")
    println("version,mode,division,feedback,band,peak_frame,first_energy,second_over_first,third_over_first,amp100,amp1000,amp6000")
    for(v in listOf("812","1174","1501","1525","1525-band"))for(mode in 0..2)for(fb in listOf(0,90))for(band in listOf(0,1,2)){
        // Compare steady 1-beat with no phase compensation, not historical clock behavior.
        val a=impulse(v,mode,5,fb,band)
        val p=RATE/2;val start=p-RATE/100;val end=p+RATE/10
        val pk=peak(a,start,end);val e=rms(a,start,end)
        check(e>0.00001){"Missing first echo: "+v}
        println(listOf(v,mode,5,fb,band,pk,f(e),f(rms(a,2*p-RATE/100,2*p+RATE/10)/e),f(rms(a,3*p-RATE/100,3*p+RATE/10)/e),f(amplitude(a,start,end,100.0)),f(amplitude(a,start,end,1000.0)),f(amplitude(a,start,end,6000.0))).joinToString(","))
    }
    // Prove the diagnostic full-band branch is identical to production, including
    // all divisions at a fixed phase; do not make a claim about physical timing.
    for(div in 0..9){
        val a=impulse("1525",1,div,0,0,-12f)
        val b=impulse("1525-band",1,div,0,0,-12f)
        check(a.contentEquals(b)){"Full-band diagnostic differs division "+div}
        val mid=impulse("1525-band",1,div,0,1,-12f)
        val pa=peak(a,0,a.size);val pb=peak(mid,0,mid.size)
        println("BAND_PEAK division="+div+" full="+pa+" mid_high="+pb+" delta_samples="+(pb-pa))
    }
    println("PASS: original 1525 PCM identity of diagnostic bypass across all 10 divisions; historical comparison completed")
}
