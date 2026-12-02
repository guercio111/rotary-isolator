package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun process(d:SchroederReverb,i:ShortArray,o:ShortArray,n:Int,division:Int,mode:Int,feedback:Int,phase:Float,high:Boolean=true,low:Boolean=true,mid:Boolean=true) {
    d.process(i,o,n,0,50,420,14000,false,false,300,
        delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
        delayDivision=division,delayManualMode=false,delayMode=mode,
        delayFeedbackPercent=feedback,delayTonePercent=50,fxLowEnabled=low,fxMidEnabled=mid,fxHighEnabled=high,
        fxPhaseOffsetMs=phase)
}
private fun markerTrain(division:Int,mode:Int) {
    val dsp=SchroederReverb(RATE)
    val input=ShortArray(BLOCK); val out=ShortArray(BLOCK)
    val period=24000*(1 shl(division-5))
    val phase=-290f
    val correction=(phase*RATE/1000).roundToInt()
    repeat(80){process(dsp,input,out,BLOCK,division,mode,90,phase)}
    // Nonperiodic coded burst: unlike a regular kick, these three unequal
    // events cannot be confused with each other at different beat divisions.
    val marks=intArrayOf(0,3791,10817)
    val values=intArrayOf(4500,-8000,13000)
    val expected=IntArray(9){k->period*(k/3+1)+correction+marks[k%3]}
    val peaks=IntArray(9);val locations=IntArray(9){-1}
    val total=expected.last()+RATE/10
    var p=0
    while(p<total){
        val n=min(BLOCK,total-p);input.fill(0)
        for(k in marks.indices)if(marks[k] in p until p+n)input[marks[k]-p]=values[k].toShort()
        process(dsp,input,out,n,division,mode,90,phase)
        for(j in 0 until n){
            val a=abs(out[j].toInt());val t=p+j
            for(k in expected.indices) if(abs(t-expected[k])<=RATE/100 && a>peaks[k]){
                peaks[k]=a;locations[k]=t
            }
        }
        p+=n
    }
    for(k in expected.indices){
        check(peaks[k]>3) {"missing marker mode=$mode beat=${1 shl(division-5)} marker=$k peaks=${peaks.contentToString()}"}
        check(abs(locations[k]-expected[k])<RATE*0.003) {"wrong marker timing mode=$mode division=$division marker=$k"}
    }
    val intervals=IntArray(6){locations[it+3]-locations[it]}
    println("LONG_MARKER mode=$mode beats=${1 shl(division-5)} targetFrames=$period intervals=${intervals.contentToString()} peaks=${peaks.contentToString()}")
}
private fun spectralGain(division:Int,mode:Int,frequency:Double,feedback:Int,high:Boolean,low:Boolean,mid:Boolean):Double{
    val d=SchroederReverb(RATE)
    val i=ShortArray(BLOCK); val o=ShortArray(BLOCK)
    val period=24000*(1 shl(division-5))
    var pos=0;var energy=0.0;var count=0
    // Five repeats of low-amplitude sustained PCM; avoid the output limiter
    // so constructive/destructive interference is measured in the loop itself.
    val total=period*6
    while(pos<total){
        val n=min(BLOCK,total-pos)
        for(j in 0 until n)i[j]=(500*sin(2*PI*frequency*(pos+j)/RATE)).roundToInt().toShort()
        process(d,i,o,n,division,mode,feedback,0f,high,low,mid)
        for(j in 0 until n)if(pos+j>=period*5){
            energy+=o[j].toDouble()*o[j];count++
        }
        pos+=n
    }
    return sqrt(energy/count)
}
// Model Android's parallel playback: original PCM plus the separate wet
// AudioTrack. The 80 ms transport is illustrative, not a device measurement.
private fun mixedSpectralGain(division:Int,mode:Int,frequency:Double,feedback:Int,mid:Boolean):DoubleArray {
    val dsp=SchroederReverb(RATE)
    val input=ShortArray(BLOCK); val wet=ShortArray(BLOCK)
    val fractions=doubleArrayOf(1.0/16,1.0/8,1.0/4,1.0/2,3.0/4,1.0,2.0,4.0,8.0,16.0)
    val period=(RATE*0.5*fractions[division]).roundToInt()
    val transport=RATE*80/1000
    var phase=-80f
    if(division<5) {
        val periodMs=period*1000f/RATE
        phase%=periodMs
        if(phase>periodMs*0.5f)phase-=periodMs
        if(phase< -periodMs*0.5f)phase+=periodMs
    }
    val history=ShortArray(transport)
    var head=0;var pos=0;var dryEnergy=0.0;var wetEnergy=0.0;var mixEnergy=0.0;var count=0
    val settle=max(period*6,RATE)
    val total=settle+max(period,RATE/2)
    while(pos<total) {
        val n=min(BLOCK,total-pos)
        for(j in 0 until n)input[j]=(1000*sin(2*PI*frequency*(pos+j)/RATE)).roundToInt().toShort()
        process(dsp,input,wet,n,division,mode,feedback,phase,high=true,low=false,mid=mid)
        for(j in 0 until n) {
            val w=history[head].toDouble()
            history[head]=wet[j]; head=(head+1)%transport
            if(pos+j>=settle){
                val dry=input[j].toDouble()
                dryEnergy+=dry*dry;wetEnergy+=w*w;mixEnergy+=(dry+w)*(dry+w);count++
            }
        }
        pos+=n
    }
    check(count>0 && dryEnergy>0 && wetEnergy>0 && mixEnergy>0)
    return doubleArrayOf(10*log10(wetEnergy/dryEnergy),10*log10(mixEnergy/dryEnergy))
}
private fun diagnoseDryWetSum() {
    val fractions=doubleArrayOf(1.0/16,1.0/8,1.0/4,1.0/2,3.0/4,1.0,2.0,4.0,8.0,16.0)
    for(mode in 0..2) for(division in 0..9) for(mid in booleanArrayOf(true,false)) {
        val seconds=fractions[division]*0.5
        val frequencies=doubleArrayOf(round(4000*seconds)/seconds,(round(4000*seconds)+0.5)/seconds)
        val zero=frequencies.map{mixedSpectralGain(division,mode,it,0,mid)}
        val max=frequencies.map{mixedSpectralGain(division,mode,it,90,mid)}
        val dryWetZero=abs(zero[0][1]-zero[1][1])
        val dryWetMax=abs(max[0][1]-max[1][1])
        val feedbackOnlyContrast=abs((max[0][0]-zero[0][0])-(max[1][0]-zero[1][0]))
        val mixedFeedbackContrast=abs((max[0][1]-zero[0][1])-(max[1][1]-zero[1][1]))
        println("DRY_WET mode=$mode beat=${fractions[division]} mid=$mid transportMs=80 wetFeedbackContrastDb=$feedbackOnlyContrast mixContrastZeroDb=$dryWetZero mixContrastMaxDb=$dryWetMax mixFeedbackContrastDb=$mixedFeedbackContrast")
    }
    println("PASS: 60 dry/wet parallel playback model cases (not hardware loopback)")
}

fun main(){
    for(mode in 0..2)for(division in 6..9)markerTrain(division,mode)
    // Nearby frequencies differ by just half a cycle per delay period.
    // Quantify the change induced by feedback, relative to feedback zero;
    // Compare full-band control to the user's two actual FX masks:
    // MID+HIGH and HIGH alone, always with LOW disabled in both.
    // 4 kHz lies within HIGH, rather than measuring stop-band leakage.
    for(mode in 1..2)for(division in intArrayOf(6,9))for(mask in intArrayOf(7,6,4)){
        val low=mask and 1 != 0
        val mid=mask and 2 != 0
        val high=mask and 4 != 0
        val seconds=(1 shl(division-5))*0.5
        val frequencies=doubleArrayOf(4000.0,4000.0+0.5/seconds)
        val gains=frequencies.map{f->
            val no=spectralGain(division,mode,f,0,high,low,mid)
            val yes=spectralGain(division,mode,f,90,high,low,mid)
            check(no>10.0&&yes>1.0)
            20*log10(yes/no)
        }
        println("LOOP_COMB mode=$mode beats=${1 shl(division-5)} low=$low mid=$mid high=$high frequencies=${frequencies.contentToString()} gainDb=$gains contrastDb=${abs(gains[0]-gains[1])}")
    }
    println("PASS: all twelve long-division marker trains and twelve sustained-signal spectral diagnostics in full-band, MID+HIGH and HIGH-only masks")
    diagnoseDryWetSum()
}
