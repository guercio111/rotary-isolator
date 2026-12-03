package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val B=1024
fun main(){
    val p=StereoFxProcessor(RATE,historicalSelectableSend=true,restored1506Audio=true,complementaryFxBands=true)
    val dry=ShortArray(B*2);val wet=ShortArray(B*2)
    val fractions=doubleArrayOf(1.0/16,1.0/8,0.25,0.5,0.75,1.0,2.0,4.0,8.0,16.0)
    fun run(div:Int,mode:Int,fb:Int,tone:Int,phase:Float=0f){
        p.process(dry,wet,B,0,50,420,14000,false,false,300,
            delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=div,
            delayMode=mode,delayFeedbackPercent=fb,delayTonePercent=tone,
            fxLowEnabled=false,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=phase)
    }
    fun reset(div:Int,mode:Int,fb:Int,tone:Int,phase:Float=0f){
        dry.fill(0);p.requestDelayReset();repeat(110){run(div,mode,fb,tone,phase)}
    }
    for(div in 0..9)for(mode in 0..2){
        reset(div,mode,90,50,-5f)
        val period=(RATE*0.5*fractions[div]).toInt()
        val expected=period-240
        val peak=IntArray(2);val where=IntArray(2)
        for(k in 0 until ceil((period*2+1024.0)/B).toInt()){
            dry.fill(0);if(k==0){dry[0]=10000;dry[1]=10000}
            run(div,mode,90,50,-5f)
            for(i in 0 until B){
                val n=k*B+i;val v=abs(wet[2*i].toInt())
                for(j in 0..1)if(abs(n-expected-j*period)<128&&v>peak[j]){
                    peak[j]=v;where[j]=n
                }
            }
        }
        check(peak.all{it>0}&&abs(where[0]-expected)<=16&&abs(where[1]-where[0]-period)<=16){"Timing changed "+div+"/"+mode+" "+where.joinToString()}
        println("TIMING,$div,$mode,"+where.joinToString(","))
    }
    fun bursts(div:Int,mode:Int,fb:Int,tone:Int):DoubleArray{
        reset(div,mode,fb,tone)
        val period=(RATE*0.5*fractions[div]).toInt()
        val e=DoubleArray(3)
        for(k in 0 until ceil((3.0*period+4096)/B).toInt()){
            for(i in 0 until B){
                val n=k*B+i;val v=if(n<2048) (5000*sin(2*PI*7000*n/RATE)*sin(PI*n/2048).pow(2)).roundToInt().toShort() else 0
                dry[2*i]=v;dry[2*i+1]=v
            }
            run(div,mode,fb,tone)
            for(i in 0 until B){
                val n=k*B+i;val j=n/period-1
                if(j in 0..2&&n%period<4096){val v=wet[2*i]/32768.0;e[j]+=v*v}
            }
        }
        return e
    }
    for(mode in 0..2){
        val zero=bursts(6,mode,0,50);val high=bursts(6,mode,90,50)
        val dark=bursts(6,mode,90,0);val bright=bursts(6,mode,90,100)
        check(high[1]>zero[1]+1e-6){"Feedback ineffective mode "+mode}
        check(bright[0]>dark[0]){"Tone ineffective mode "+mode}
        println("CONTROLS,$mode,secondAtZero="+zero[1]+",secondAtMax="+high[1]+",toneDark="+dark[0]+",toneBright="+bright[0])
    }
    // Synthetic mixer diagnostic only: same wet PCM, compare hypothetical
    // aligned versus 1 ms offset dry sums without moving production phase.
    for(div in 6..9){
        reset(div,1,90,50)
        val period=(RATE*0.5*fractions[div]).toInt()
        var aligned=0;var shifted=0;var samples=0;var peak=0.0
        fun music(n:Int):Double{
            val t=Math.floorMod(n,24000).toDouble()/RATE
            return 0.52*sin(2*PI*440*t)+0.26*sin(2*PI*880*t)+0.12*sin(2*PI*1760*t)
        }
        for(k in 0 until ceil(4.0*period/B).toInt()){
            for(i in 0 until B){val v=(music(k*B+i)*32767).roundToInt().toShort();dry[2*i]=v;dry[2*i+1]=v}
            run(div,1,90,50)
            if(k*B>=period*2)for(i in 0 until B){
                val wetSample=wet[2*i]/32768.0
                val sum=dry[2*i]/32768.0+wetSample
                if(abs(sum)>1)aligned++
                if(abs(music(k*B+i-48)+wetSample)>1)shifted++
                peak=max(peak,abs(sum));samples++
            }
        }
        println("SYNTHETIC_SUM,$div,alignedOver=$aligned,shiftedOver=$shifted,samples=$samples,peak=$peak")
    }
    println("PASS: restored 1506 controls, all ten division timings and aligned-sum diagnostic")
}

// Production trial: current synchronization and recovered 1506 audio.
