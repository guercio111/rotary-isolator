package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun process(d:SchroederReverb,i:ShortArray,o:ShortArray,mode:Int,division:Int,mix:Int) {
    d.process(i,o,BLOCK,0,50,420,14000,false,false,300,
      delayMixPercent=mix,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
      delayDivision=division,delayManualMode=false,delayMode=mode,
      delayFeedbackPercent=0,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=-80f)
}
private data class C(val re:Double,val im:Double){
    operator fun plus(b:C)=C(re+b.re,im+b.im)
    operator fun minus(b:C)=C(re-b.re,im-b.im)
    operator fun times(b:C)=C(re*b.re-im*b.im,re*b.im+im*b.re)
    operator fun times(b:Double)=C(re*b,im*b)
    operator fun div(b:C):C{val p=b.power();return C((re*b.re+im*b.im)/p,(im*b.re-re*b.im)/p)}
    fun power()=re*re+im*im
}
private val one=C(1.0,0.0)
private fun z(f:Double,n:Int):C {val p=-2*PI*f*n/RATE;return C(cos(p),sin(p))}
private fun ap(f:Double,n:Int,g:Double):C {val d=z(f,n);return (C(g,0.0)+d)/(one+d*g)}
private fun diffusion(f:Double):C=ap(f,1,0.55)*ap(f,3,0.55)*ap(f,7,0.55)*ap(f,11,0.55)
private data class Impulse(val start:Int,val values:DoubleArray)
private fun response(mode:Int,division:Int,mix:Int):Impulse {
    val dsp=SchroederReverb(RATE,sendToneV10=true)
    val i=ShortArray(BLOCK);val o=ShortArray(BLOCK)
    repeat(160){process(dsp,i,o,mode,division,mix)}
    val delay=(24000*(1 shl(division-5))-3840)
    val samples=DoubleArray(delay+4096+BLOCK)
    for(k in 0 until ceil(samples.size.toDouble()/BLOCK).toInt()){
        i.fill(0);if(k==0)i[0]=16000
        process(dsp,i,o,mode,division,mix)
        for(j in o.indices)if(k*BLOCK+j<samples.size)samples[k*BLOCK+j]=o[j]/16000.0
    }
    val start=samples.indexOfFirst{abs(it)>1e-8}
    check(start>=0&&abs(start-delay)<10)
    // Keep the entire measured impulse tail within the 4096-sample window.
    val v=samples.copyOfRange(start,min(samples.size,start+4096))
    return Impulse(start+3840,v)
}
private fun wet(f:Double,h:Impulse):C{
    var a=C(0.0,0.0)
    for(j in h.values.indices)if(h.values[j]!=0.0)a=a+z(f,j)*h.values[j]
    return a*z(f,h.start)
}
private fun db(p:Double)=10*log10(max(p,1e-12))
private fun spread(v:List<Double>):Double{
    val a=v.sorted();return a[(a.size*0.95).toInt()]-a[(a.size*0.05).toInt()]
}
fun main(){
    // Frequency-domain probe of actual measured 1524 PCM impulse response.
    // 80ms transport is simulated, not measured on Android. The stereo
    // case is a mathematical upper-bound reference, not an implementable
    // proposed setting: opposite wet phase cancels on mono downmix.
    for(mode in 0..2)for(division in intArrayOf(5,6,8))for(mix in intArrayOf(35,70)){
        val h=response(mode,division,mix)
        val plain=mutableListOf<Double>();val fixed=mutableListOf<Double>()
        val stereo=mutableListOf<Double>();val mono=mutableListOf<Double>()
        var apError=0.0;var identityError=0.0
        for(k in 0..8000){
            // Dense adjacent-frequency scan with non-integer step.
            val f=200.0+k*0.9731
            val w=wet(f,h);val q=diffusion(f)
            val a=one+w;val b=one+w*q
            val l=one+w;val r=one-w
            val st=(l.power()+r.power())*0.5
            plain.add(db(a.power()));fixed.add(db(b.power()))
            stereo.add(db(st));mono.add(db(((l+r)*0.5).power()))
            apError=max(apError,abs(q.power()-1.0))
            identityError=max(identityError,abs(st-(1.0+w.power())))
        }
        check(apError<1e-9&&identityError<1e-9)
        println("DECORR mode=$mode division=$division mix=$mix onsetSamples="+h.start+" monoPlainSpread="+spread(plain)+" monoAllpassSpread="+spread(fixed)+" stereoUpperBoundSpread="+spread(stereo)+" downmixSpread="+spread(mono)+" plainMin="+plain.minOrNull()+" allpassMin="+fixed.minOrNull()+" apMagnitudeError="+apError)
    }
    println("PASS: 18 measured-impulse simulations; no device playback; no production changes")
}
