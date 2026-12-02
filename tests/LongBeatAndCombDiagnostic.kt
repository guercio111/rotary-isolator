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

// Compare actual production DSP with historical shaping on isolated,
// non-overlapping tone bursts. No dry/wet gain compensation in the test.
private fun restoredSpectrum(mode:Int,division:Int,mid:Boolean,feedback:Int,frequency:Double,legacy:Boolean):DoubleArray {
    val dsp=SchroederReverb(RATE,legacySpectralCleanup=legacy)
    val input=ShortArray(BLOCK); val output=ShortArray(BLOCK)
    val fractions=doubleArrayOf(1.0/16,1.0/8,1.0/4,1.0/2,3.0/4,1.0,2.0,4.0,8.0,16.0)
    val period=(RATE*0.5*fractions[division]).roundToInt()
    repeat(40){process(dsp,input,output,BLOCK,division,mode,feedback,0f,true,false,mid)}
    val duration=min(period/2,RATE/10)
    val sums=Array(3){DoubleArray(2)}
    var pos=0
    while(pos<3*period+duration){
        val n=min(BLOCK,3*period+duration-pos)
        for(j in 0 until n){val t=pos+j;input[j]=if(t<duration)(1000*sin(2*PI*frequency*t/RATE)).roundToInt().toShort() else 0}
        process(dsp,input,output,n,division,mode,feedback,0f,true,false,mid)
        for(j in 0 until n){
            val t=pos+j;val k=t/period;val offset=t%period
            if(k in 1..3 && offset in duration/4 until duration*3/4){
                val p=2*PI*frequency*offset/RATE
                sums[k-1][0]+=output[j]*sin(p);sums[k-1][1]+=output[j]*cos(p)
            }
        }
        pos+=n
    }
    return DoubleArray(3){hypot(sums[it][0],sums[it][1])}
}
private fun verifyRestoredVoicing(){
    for(mode in 0..2)for(division in 0..9)for(mid in booleanArrayOf(true,false)){
        val legacy=restoredSpectrum(mode,division,mid,90,3200.0,true)
        val restored=restoredSpectrum(mode,division,mid,90,3200.0,false)
        val firstDb=20*log10(restored[0]/legacy[0])
        check(firstDb in 2.5..3.5) {"first echo presence not restored mode=$mode division=$division mid=$mid gain=$firstDb"}
        for(k in 1..2)if(legacy[k]>100)check(restored[k]>=legacy[k]*0.98) {"tail lost level mode=$mode division=$division mid=$mid echo=$k"}
        println("RESTORED_VOICING mode=$mode division=$division mid=$mid firstGainDb=$firstDb legacy=${legacy.contentToString()} restored=${restored.contentToString()}")
    }
    println("PASS: 60 restored production voicing cases")
}

fun main(){
    verifyRestoredVoicing()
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
}
