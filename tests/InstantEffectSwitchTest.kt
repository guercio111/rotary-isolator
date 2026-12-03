package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun field(name:String)=SchroederReverb::class.java.getDeclaredField(name).apply{isAccessible=true}
private fun step(d:SchroederReverb,i:ShortArray,o:ShortArray,n:Int,division:Int,mode:Int,fb:Int=0) {
    d.process(i,o,n,0,50,420,14000,false,false,300,
        delayMixPercent=65,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
        delayDivision=division,delayManualMode=false,delayMode=mode,
        delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true)
}
private fun rms(x:ShortArray,n:Int):Double=sqrt((0 until n).sumOf{x[it].toDouble()*x[it]}/n)
fun main() {
    val i=ShortArray(BLOCK); val o=ShortArray(BLOCK)
    val active=field("activeDelayMode");val oldMode=field("previousDelayMode")
    val epoch=field("feedbackEpoch")
    val oldEpoch=field("previousFeedbackEpoch")
    val pos=field("delayWriteIndex")
    val reset=field("delayResetFadeOutRemaining")
    val fadeIn=field("delayResetFadeInRemaining")
    val dry=field("delayBuffer");val dub=field("dubDirectBuffer")
    val to=field("delayTransitionToSamples");val from=field("delayTransitionFromSamples")
    val fractions=doubleArrayOf(1.0/16,1.0/8,1.0/4,1.0/2,3.0/4,1.0,2.0,4.0,8.0,16.0)
    var cases=0
    for(division in 0..9) {
        val d=SchroederReverb(RATE, sendToneV10=true)
        var sample=0
        fun audio(n:Int,mode:Int,fb:Int=0) {
            for(k in 0 until n) {
                i[k]=(3500*sin(2*PI*997*sample/RATE)+1800*sin(2*PI*110*sample/RATE)).toInt().toShort()
                sample++
            }
            step(d,i,o,n,division,mode,fb)
        }
        val period=24000*fractions[division]
        repeat(ceil((period+RATE*1.5)/BLOCK).toInt()){audio(BLOCK,0)}
        check(rms(o,BLOCK)>100)
        val before=pos.getInt(d)
        val historyStart=before-512
        val original=(dry.get(d) as FloatArray).copyOfRange(historyStart,before)
        val dubOriginal=(dub.get(d) as FloatArray).copyOfRange(historyStart,before)
        // Audio samples naturally cross zero. Require non-silent history
        // over a window and preserve every sample, not one arbitrary sample.
        check(original.any{abs(it)>0.01f}&&dubOriginal.any{abs(it)>0.01f}) {"missing warm history beat=$division"}
        for(mode in intArrayOf(1,2,0,2,1,0)) {
            val p=pos.getInt(d);val previous=epoch.getInt(d)
            val reference=rms(o,BLOCK)
            audio(BLOCK,mode)
            check(active.getInt(d)==mode)
            check(epoch.getInt(d)!=previous)
            check(pos.getInt(d)==p+BLOCK) {"mode switch reset write cursor"}
            check(reset.getInt(d)==0&&fadeIn.getInt(d)==0) {"mode switch ran RST"}
            check(abs(to.getFloat(d)-period)<1f&&abs(from.getFloat(d)-period)<1f)
            check(rms(o,BLOCK)>reference*0.50) {"audible gap on beat=$division mode=$mode"}
            check(o.count{abs(it.toInt())>10}>BLOCK*0.9) {"unexpected mute beat=$division mode=$mode"}
            check((dry.get(d) as FloatArray).copyOfRange(historyStart,before).contentEquals(original)) {"original send history altered beat=$division mode=$mode"}
            check((dub.get(d) as FloatArray).copyOfRange(historyStart,before).contentEquals(dubOriginal)) {"DUB send history altered beat=$division mode=$mode"}
            cases++
            println("LIVE_MODE_SWITCH beat=$division mode=$mode rmsBefore=$reference rmsAfter=${rms(o,BLOCK)}")
        }
        // Faster than the 1..12 ms handoff: commit the latest mode once the
        // current transition ends, without restarting it or erasing history.
        val beforeQueue=epoch.getInt(d)
        audio(16,2)
        val firstEpoch=epoch.getInt(d)
        check(firstEpoch!=beforeQueue)
        check(active.getInt(d)==2 && oldMode.getInt(d)==0)
        check(oldEpoch.getInt(d)==beforeQueue)
        audio(16,1)
        check(active.getInt(d)==2&&epoch.getInt(d)==firstEpoch)
        repeat(3){audio(BLOCK,1)}
        check(active.getInt(d)==1)
        check(epoch.getInt(d)!=firstEpoch)
        check(oldMode.getInt(d)==1&&oldEpoch.getInt(d)==epoch.getInt(d))
        check(reset.getInt(d)==0)
        // An explicit RST still clears BOTH send histories.
        d.requestDelayReset()
        i.fill(0)
        repeat(2){step(d,i,o,BLOCK,division,1)}
        check((dry.get(d) as FloatArray).all{it==0f})
        // HP state was cleared at silence; zero input cannot revive DUB history.
        check((dub.get(d) as FloatArray).all{it==0f})
    }
    // High-feedback change: old regeneration is not accepted by new mode.
    val d=SchroederReverb(RATE, sendToneV10=true)
    repeat(40){step(d,i,o,BLOCK,0,1,80)}
    i[0]=20000;step(d,i,o,BLOCK,0,1,80);i.fill(0)
    repeat(8){step(d,i,o,BLOCK,0,1,80)}
    val old=epoch.getInt(d)
    val reg=field("delayRegeneration").get(d) as FloatArray
    val tags=field("delayRegenerationEpoch").get(d) as IntArray
    val idx=tags.indices.firstOrNull{tags[it]==old&&abs(reg[it])>0.01f}?:error("no old regenerated PCM")
    step(d,i,o,16,0,2,80)
    check(oldEpoch.getInt(d)==old&&epoch.getInt(d)!=old)
    val tap=SchroederReverb::class.java.getDeclaredMethod("readDelayTap",Float::class.javaPrimitiveType,Int::class.javaPrimitiveType,Int::class.javaPrimitiveType).apply{isAccessible=true}
    val offset=((pos.getInt(d)-idx+reg.size)%reg.size).toFloat()
    val fresh=tap.invoke(d,offset,epoch.getInt(d),2) as Float
    check(abs(fresh-(dub.get(d) as FloatArray)[idx])<1e-6f)
    println("PASS: $cases live effect switches across ten divisions, queued rapid changes, preserved histories, isolated feedback and explicit RST")
}
