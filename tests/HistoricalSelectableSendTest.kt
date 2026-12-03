package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val B=1024
fun main(){
    val baseline=StereoFxProcessor(RATE)
    val trial=StereoFxProcessor(RATE,historicalSelectableSend=true)
    val dry=ShortArray(B*2);val a=ShortArray(B*2);val b=ShortArray(B*2)
    var frame=0
    fun run(p:StereoFxProcessor,o:ShortArray,band:Int,division:Int,mode:Int,fb:Int,phase:Float){
        p.process(dry,o,B,0,50,420,14000,false,false,300,
            delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=division,
            delayMode=mode,delayFeedbackPercent=fb,delayTonePercent=50,
            fxLowEnabled=(band and 1)!=0,fxMidEnabled=(band and 2)!=0,fxHighEnabled=(band and 4)!=0,fxPhaseOffsetMs=phase)
    }
    for(k in 0 until 1050){
        for(i in 0 until B){
            dry[2*i]=(4000*sin(2*PI*131*(frame+i)/RATE)+2000*sin(2*PI*1700*(frame+i)/RATE)).roundToInt().toShort()
            dry[2*i+1]=(3200*sin(2*PI*377*(frame+i)/RATE)+1200*sin(2*PI*3900*(frame+i)/RATE)).roundToInt().toShort()
        }
        val mode=(k/350)%3;val div=(k/35)%10;val fb=if(k%70<35)0 else 90
        val phase=if(k%13<6)-5f else 2f
        if(k%173==0){baseline.requestDelayReset();trial.requestDelayReset()}
        run(baseline,a,7,div,mode,fb,phase);run(trial,b,7,div,mode,fb,phase)
        check(a.contentEquals(b)){"Full-band PCM mismatch block "+k}
        check(baseline.getFxPhaseDelayMs()==trial.getFxPhaseDelayMs())
        frame+=B
    }
    val fractions=doubleArrayOf(1.0/16,1.0/8,0.25,0.5,0.75,1.0,2.0,4.0,8.0,16.0)
    for(div in 0..9){
        val results=IntArray(3)
        for((j,band) in intArrayOf(7,6,4).withIndex()){
            val p=StereoFxProcessor(RATE,historicalSelectableSend=true)
            dry.fill(0)
            repeat(100){run(p,b,band,div,1,0,-12f)}
            var peak=0;var index=0
            val blocks=ceil((RATE*0.5*fractions[div]+RATE)/B).toInt()
            for(k in 0 until blocks){
                dry.fill(0);if(k==0){dry[0]=8192;dry[1]=8192}
                run(p,b,band,div,1,0,-12f)
                for(i in 0 until B){
                    val v=abs(b[2*i].toInt())
                    if(v>peak){peak=v;index=k*B+i}
                }
            }
            check(peak>0)
            results[j]=index
        }
        check(results[1]==results[0] && abs(results[2]-results[0])<=2){"Historical send impulse peak moved: "+div+" "+results.joinToString()}
        println("Division "+div+" peaks "+results.joinToString())
    }
    // Exercise the historical voicing separately; no clock or phase-path modification.
    val modern=StereoFxProcessor(RATE,historicalSelectableSend=true)
    val historical=StereoFxProcessor(RATE,historicalSelectableSend=true,historicalVoicing1174=true)
    var differences=0
    for(k in 0 until 1050){
        for(i in 0 until B){
            val n=k*B+i
            dry[2*i]=(2500*sin(2*PI*131*n/RATE)+1700*sin(2*PI*3700*n/RATE)).roundToInt().toShort()
            dry[2*i+1]=(2100*sin(2*PI*377*n/RATE)+1000*sin(2*PI*5100*n/RATE)).roundToInt().toShort()
        }
        val mode=(k/350)%3;val div=(k/35)%10;val fb=if(k%70<35)0 else 90
        val phase=if(k%13<6)-5f else 2f
        if(k%173==0){modern.requestDelayReset();historical.requestDelayReset()}
        run(modern,a,6,div,mode,fb,phase);run(historical,b,6,div,mode,fb,phase)
        check(modern.getFxPhaseDelayMs()==historical.getFxPhaseDelayMs()){"Historical voicing changed phase"}
        for(i in b.indices)check(abs(b[i].toInt())<=29491)
        if(!a.contentEquals(b))differences++
    }
    check(differences>100){"Historical voicing was not exercised"}
    // Real historical single-buffer output: check first and regenerated repeat
    // positions, using settled controls and an isolated quiet impulse.
    for(div in 0..9) for(mode in 0..2) {
        val p=SchroederReverb(RATE,sendToneV10=true,historicalSelectableSend=true,historicalVoicing1174=true)
        val input=ShortArray(B);val output=ShortArray(B)
        fun tick(){p.process(input,output,B,0,50,420,14000,false,false,300,
            delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=div,
            delayMode=mode,delayFeedbackPercent=90,delayTonePercent=50,
            fxLowEnabled=false,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=-12f)}
        repeat(100){tick()}
        val period=(RATE*0.5*fractions[div]).roundToInt()
        val expectedFirst=period-576
        val expectedSecond=expectedFirst+period
        val peaks=IntArray(2);val positions=IntArray(2)
        val blocks=(expectedSecond+256+B-1)/B
        for(k in 0 until blocks){
            input.fill(0);if(k==0)input[0]=8192
            tick()
            for(i in 0 until B){
                val n=k*B+i
                val value=abs(output[i].toInt())
                if(n<expectedFirst-4)check(value==0){"Premature repeat: div "+div+" mode "+mode+" at "+n}
                for(j in 0..1){
                    val expected=if(j==0)expectedFirst else expectedSecond
                    if(abs(n-expected)<=128 && value>peaks[j]){peaks[j]=value;positions[j]=n}
                }
            }
        }
        check(peaks[0]>0 && abs(positions[0]-expectedFirst)<=16){"First repeat displaced: "+div+"/"+mode+" "+positions[0]}
        if(mode!=0)check(peaks[1]>0 && abs(positions[1]-positions[0]-period)<=16){"Regenerated repeat displaced: "+div+"/"+mode+" "+positions.joinToString()}
        else check(peaks[1]==0){"Historical short should have one repeat"}
        println("Historical single buffer "+div+"/"+mode+" peaks "+positions.joinToString()+" amplitudes "+peaks.joinToString())
    }
    // TONE is a return-only shelf, with exact neutral identity and bounded
    // attenuation at every frequency. Sweep both endpoints and intermediate values.
    for(freq in doubleArrayOf(100.0,250.0,700.0,1300.0,1800.0,3100.0,6700.0,12000.0,19000.0)){
        for(tone in 0..100 step 10){
            val old=SchroederReverb.SendTone(RATE)
            val fresh=SchroederReverb.SendTone(RATE,true)
            old.prepare(tone);fresh.prepare(tone)
            var inputEnergy=0.0;var oldEnergy=0.0;var freshEnergy=0.0
            for(n in 0 until RATE){
                val x=(0.2*sin(2*PI*freq*n/RATE)).toFloat()
                val a0=old.tick(x);val b0=fresh.tick(x)
                if(tone==50)check(a0==x && b0==x){"Neutral PCM changed"}
                if(n>=RATE/2){inputEnergy+=x*x;oldEnergy+=a0*a0;freshEnergy+=b0*b0}
            }
            val ratio=sqrt(freshEnergy/inputEnergy)
            check(ratio>=0.499 && ratio<=1.001){"Shelf gain out of range: "+freq+"/"+tone+" "+ratio}
            if(tone==0||tone==100)println("Tone endpoint "+freq+"/"+tone+" old dB="+20*log10(sqrt(oldEnergy/inputEnergy).coerceAtLeast(1e-12))+" new dB="+20*log10(ratio))
        }
    }
    // Production profile at center must remain bit-identical to 1536,
    // including moving divisions, phase, feedback and effect selection.
    val oldProfile=StereoFxProcessor(RATE,historicalSelectableSend=true,historicalVoicing1174=true)
    val newProfile=StereoFxProcessor(RATE,historicalSelectableSend=true,historicalVoicing1174=true,boundedReturnTone=true)
    for(k in 0 until 1050){
        for(i in 0 until B){
            val n=k*B+i
            dry[2*i]=(4000*sin(2*PI*131*n/RATE)+2000*sin(2*PI*1700*n/RATE)).roundToInt().toShort()
            dry[2*i+1]=(3200*sin(2*PI*377*n/RATE)+1200*sin(2*PI*3900*n/RATE)).roundToInt().toShort()
        }
        val mode=(k/350)%3;val div=(k/35)%10;val fb=if(k%70<35)0 else 90
        val phase=if(k%13<6)-5f else 2f
        if(k%173==0){oldProfile.requestDelayReset();newProfile.requestDelayReset()}
        run(oldProfile,a,6,div,mode,fb,phase);run(newProfile,b,6,div,mode,fb,phase)
        check(a.contentEquals(b)){"1536 neutral PCM changed at "+k}
        check(oldProfile.getFxPhaseDelayMs()==newProfile.getFxPhaseDelayMs())
    }
    println("PASS: bounded tone endpoints, exact neutral 1536 PCM identity across all ten divisions; historical repeat timing preserved")
}

// CI trial: historical voicing with unchanged phase path.

// CI trial: historical single-buffer repeat-position regression.

// CI trial: bounded return tone, exact 1536 neutral PCM.
