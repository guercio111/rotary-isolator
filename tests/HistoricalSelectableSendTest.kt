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
    val historical=StereoFxProcessor(RATE,historicalSelectableSend=true,historicalVoicing1174=true,historicalBufferHeadroom=true)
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
        val p=SchroederReverb(RATE,sendToneV10=true,historicalSelectableSend=true,historicalVoicing1174=true,historicalBufferHeadroom=true)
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
    // A/B: same 1536 history, gain, filters and limiter, different internal ceiling only.
    val oldBuffer=SchroederReverb(RATE,sendToneV10=true,historicalSelectableSend=true,historicalVoicing1174=true)
    val headroom=SchroederReverb(RATE,sendToneV10=true,historicalSelectableSend=true,historicalVoicing1174=true,historicalBufferHeadroom=true)
    val inp=ShortArray(B);val oldOut=ShortArray(B);val newOut=ShortArray(B)
    fun drive(p:SchroederReverb,out:ShortArray){p.process(inp,out,B,0,50,420,14000,false,false,300,
        delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=5,delayMode=1,
        delayFeedbackPercent=90,delayTonePercent=50,fxLowEnabled=false,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=-12f)}
    var loudDifferences=0
    for(k in 0 until 700){
        val amp=if(k<300) 1000 else 31000
        for(i in 0 until B)inp[i]=(amp*sin(2*PI*4000*(k*B+i)/RATE)).roundToInt().toShort()
        drive(oldBuffer,oldOut);drive(headroom,newOut)
        check(oldBuffer.getFxPhaseDelayMs()==headroom.getFxPhaseDelayMs())
        if(k<300)check(oldOut.contentEquals(newOut)){"Below clipping, PCM must be identical"}
        else if(!oldOut.contentEquals(newOut))loudDifferences++
        for(v in newOut)check(abs(v.toInt())<=29491)
    }
    check(oldBuffer.historicalBufferClipCount>0){"Stress signal did not exercise historical clipping"}
    check(headroom.historicalBufferClipCount==0L){"Extended buffer clipped"}
    check(loudDifferences>0){"Stress return unchanged despite clipping"}
    println("Headroom A/B: old clips="+oldBuffer.historicalBufferClipCount+" new clips="+headroom.historicalBufferClipCount+" changed loud blocks="+loudDifferences)
    println("PASS: historical single-buffer path; first and regenerated repeat timing in all ten divisions; unchanged phase and output ceiling; low-level PCM identical")
}

// CI trial: historical voicing with unchanged phase path.

// CI trial: historical single-buffer repeat-position regression.

// CI trial: historical buffer headroom A/B.
