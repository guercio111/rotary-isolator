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
        val p=SchroederReverb(RATE,sendToneV10=true,historicalSelectableSend=true,historicalVoicing1174=true,isolateHistoricalMemory=true)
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
    // Test the production isolation flag, retaining exact 1536 PCM at a
    // fixed division and checking that old regenerated history cannot enter
    // the new division. The original source history must remain audible.
    val oldMemory=SchroederReverb(RATE,sendToneV10=true,historicalSelectableSend=true,historicalVoicing1174=true)
    val isolated=SchroederReverb(RATE,sendToneV10=true,historicalSelectableSend=true,historicalVoicing1174=true,isolateHistoricalMemory=true)
    val inp=ShortArray(B);val oldOut=ShortArray(B);val newOut=ShortArray(B)
    fun drive(p:SchroederReverb,out:ShortArray,div:Int,mode:Int=1){p.process(inp,out,B,0,50,420,14000,false,false,300,
        delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=div,
        delayMode=mode,delayFeedbackPercent=90,delayTonePercent=50,fxLowEnabled=false,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=0f)}
    for((from,to) in arrayOf(6 to 7,6 to 8,7 to 9,8 to 9)){
        oldMemory.clear();isolated.clear();inp.fill(0)
        repeat(100){drive(oldMemory,oldOut,from);drive(isolated,newOut,from)}
        val oldPeriod=(24000*fractions[from]).toInt()
        val newPeriod=(24000*fractions[to]).toInt()
        val before=(oldPeriod+2048+B-1)/B
        for(k in 0 until before){
            inp.fill(0);if(k==0)inp[0]=10000
            drive(oldMemory,oldOut,from);drive(isolated,newOut,from)
            check(oldOut.contentEquals(newOut)){"Fixed division PCM changed"}
        }
        val directAt=newPeriod-before*B
        val staleAt=directAt+oldPeriod
        var oldStale=0;var newStale=0;var oldDirect=0;var newDirect=0
        inp.fill(0)
        for(k in 0 until (staleAt+2048+B-1)/B){
            drive(oldMemory,oldOut,to);drive(isolated,newOut,to)
            check(oldMemory.getFxPhaseDelayMs()==isolated.getFxPhaseDelayMs())
            for(i in 0 until B){
                val n=k*B+i
                if(n in directAt until directAt+1024){
                    oldDirect=max(oldDirect,abs(oldOut[i].toInt()));newDirect=max(newDirect,abs(newOut[i].toInt()))
                }
                if(n in staleAt until staleAt+1024){
                    oldStale=max(oldStale,abs(oldOut[i].toInt()));newStale=max(newStale,abs(newOut[i].toInt()))
                }
            }
        }
        check(oldDirect>0&&newDirect==oldDirect){"Original source history lost"}
        check(oldStale>20&&newStale<=1){"Old feedback survived: "+oldStale+"/"+newStale}
        println("Memory switch "+from+"->"+to+" direct "+oldDirect+"/"+newDirect+" stale "+oldStale+"/"+newStale)
    }
    // Actual production flag in the existing all-division impulse tests.
    println("PASS: exact historical steady PCM; original source history retained; previous regeneration isolated on live switches")
}

// CI trial: historical voicing with unchanged phase path.

// CI trial: historical single-buffer repeat-position regression.

// CI trial: isolate historical feedback memory without altering the beat clock.
