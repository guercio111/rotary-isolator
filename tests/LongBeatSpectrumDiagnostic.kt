package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val B=1024
fun main(){
    val p=SchroederReverb(RATE,sendToneV10=true,historicalSelectableSend=true,historicalVoicing1174=true)
    val input=ShortArray(B);val output=ShortArray(B)
    fun tick(div:Int,mode:Int,fb:Int,band:Int,phase:Float){
        p.process(input,output,B,0,50,420,14000,false,false,300,
            delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=div,
            delayMode=mode,delayFeedbackPercent=fb,delayTonePercent=50,
            fxLowEnabled=(band and 1)!=0,fxMidEnabled=(band and 2)!=0,fxHighEnabled=(band and 4)!=0,fxPhaseOffsetMs=phase)
    }
    fun db(x:Double)=20*log10(x.coerceAtLeast(1e-10))
    // Separate short sinusoidal bursts at three frequencies, collect each repeat
    // in the true beat window. The input is silent after the burst.
    val freqs=doubleArrayOf(800.0,3000.0,7000.0)
    val fractions=doubleArrayOf(1.0/16,1.0/8,0.25,0.5,0.75,1.0,2.0,4.0,8.0,16.0)
    for(div in 6..9)for(mode in 0..2)for(band in intArrayOf(6,4))for(fb in intArrayOf(30,90)){
        p.clear();input.fill(0);repeat(100){tick(div,mode,fb,band,0f)}
        val period=(24000*fractions[div]).toInt()
        val energy=Array(4){DoubleArray(3)}
        val outside=DoubleArray(4)
        val count=(4*period+4096+B-1)/B
        for(k in 0 until count){
            for(i in 0 until B){
                val n=k*B+i
                val j=n/1024;val u=n%1024
                val v=if(j<3) 0.18*sin(2*PI*freqs[j]*u/RATE)*sin(PI*u/1024).pow(2) else 0.0
                input[i]=(v*32767).roundToInt().toShort()
            }
            tick(div,mode,fb,band,0f)
            for(i in 0 until B){
                val n=k*B+i; val r=n/period-1
                val within=n%period;val v=output[i]/32768.0
                if(r in 0..3){
                    if(within<3072)energy[r][within/1024]+=v*v
                    else if(within>4096)outside[r]+=v*v
                }
            }
        }
        println("TAIL,$div,$mode,$band,$fb,"+energy.map{e->e.joinToString(":"){db(sqrt(it/1024)).format()}}.joinToString(",")+",outside="+outside.joinToString(":"){it.format()})
    }
    // A settled impulse train verifies actual positions after a live switch,
    // with an independent no-switch reference for the same target division.
    // Probe separately whether old regenerated history survives the switch.
    for(from in 6..8)for(to in 6..9)if(from!=to){
        p.clear();input.fill(0);repeat(100){tick(from,1,90,6,0f)}
        val oldPeriod=(24000*fractions[from]).toInt()
        val targetPeriod=(24000*fractions[to]).toInt()
        val before=(oldPeriod+2048+B-1)/B
        for(k in 0 until before){input.fill(0);if(k==0)input[0]=10000;tick(from,1,90,6,0f)}
        var nonzero=0;var first=-1;var last=-1
        val after=(targetPeriod*2+4096+B-1)/B
        for(k in 0 until after){
            input.fill(0);tick(to,1,90,6,0f)
            for(i in 0 until B)if(abs(output[i].toInt())>20){
                val n=k*B+i;if(first<0)first=n;last=n;nonzero++
            }
        }
        println("SWITCH,$from,$to,oldHistorySamples=$nonzero,first=$first,last=$last")
        p.clear();input.fill(0);repeat(100){tick(from,1,90,6,0f)}
        repeat(8){tick(to,1,90,6,0f)}
        val peaks=IntArray(2);val positions=IntArray(2)
        for(k in 0 until after){
            input.fill(0);if(k==0)input[0]=8192;tick(to,1,90,6,0f)
            for(i in 0 until B){
                val n=k*B+i;val v=abs(output[i].toInt())
                for(j in 0..1)if(abs(n-(j+1)*targetPeriod)<=128&&v>peaks[j]){peaks[j]=v;positions[j]=n}
            }
        }
        check(peaks.all{it>0}&&abs(positions[0]-targetPeriod)<=16&&abs(positions[1]-positions[0]-targetPeriod)<=16){"Repeat displacement $from->$to "+positions.joinToString()}
        println("TIMING,$from,$to,"+positions.joinToString(","))
    }
    println("PASS: long-beat spectral diagnostic and settled live-switch impulse timing")
}
private fun Double.format()=java.lang.String.format(java.util.Locale.US,"%.5f",this)

// Run long-beat spectrum and timing diagnosis against untouched 1536.
