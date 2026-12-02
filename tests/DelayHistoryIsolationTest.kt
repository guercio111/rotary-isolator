package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun field(name:String)=SchroederReverb::class.java.getDeclaredField(name).apply { isAccessible=true }
private fun step(d:SchroederReverb,i:ShortArray,o:ShortArray,n:Int,division:Int,fb:Int) {
    d.process(i,o,n,0,50,420,14000,false,false,300,
        delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
        delayDivision=division,delayManualMode=false,delayMode=1,
        delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true)
}
fun main() {
    val i=ShortArray(BLOCK); val o=ShortArray(BLOCK)
    val epoch=field("feedbackEpoch");val previous=field("previousFeedbackEpoch")
    val active=field("activeDelayDivision")
    val dry=field("delayBuffer");val wet=field("delayRegeneration");val tags=field("delayRegenerationEpoch")
    val pos=field("delayWriteIndex")
    val tap=SchroederReverb::class.java.getDeclaredMethod("readDelayTap",Float::class.javaPrimitiveType,Int::class.javaPrimitiveType).apply{isAccessible=true}
    var cases=0
    for(target in 6..9) {
        val d=SchroederReverb(RATE)
        repeat(40){step(d,i,o,BLOCK,2,80)}
        i[0]=20000;step(d,i,o,BLOCK,2,80);i.fill(0)
        repeat(60){step(d,i,o,BLOCK,2,80)}
        val before=epoch.getInt(d)
        val a=dry.get(d) as FloatArray;val b=wet.get(d) as FloatArray;val t=tags.get(d) as IntArray
        val oldRepeat=t.indices.firstOrNull{t[it]==before && abs(b[it])>0.04f}
            ?:error("test must contain actual regenerated PCM")
        val original=a.indices.firstOrNull{abs(a[it])>0.1f}?:error("missing original history")
        val oldDry=a[original]
        // Test actual read tap with a previously generated repeat in its memory.
        step(d,i,o,48,target,80)
        val after=epoch.getInt(d)
        check(after!=before);check(previous.getInt(d)==before)
        check(active.getInt(d)==target)
        check(a[original]==oldDry) {"original send was erased"}
        val offset=((pos.getInt(d)-oldRepeat+a.size)%a.size).toFloat()
        val old=(tap.invoke(d,offset,before) as Float)
        val fresh=(tap.invoke(d,offset,after) as Float)
        check(abs(old-(a[oldRepeat]+b[oldRepeat]))<1e-6f)
        check(abs(fresh-a[oldRepeat])<1e-6f) {"previous feedback leaked into new division"}
        // Rapidly queue another division during the fade. It must not be
        // marked active until the actual new tap/epoch has been installed.
        val next=if(target==9)6 else target+1
        step(d,i,o,48,next,80)
        check(active.getInt(d)==target)
        check(epoch.getInt(d)==after)
        repeat(3){step(d,i,o,BLOCK,next,80)}
        check(active.getInt(d)==next)
        check(epoch.getInt(d)!=after)
        check(previous.getInt(d)==epoch.getInt(d))
        val expected=RATE*0.5f*floatArrayOf(2f,4f,8f,16f)[next-6]
        check(abs(field("delayTransitionToSamples").getFloat(d)-expected)<1f)
        d.requestDelayReset()
        repeat(2){step(d,i,o,BLOCK,next,80)}
        check(a.all{it==0f}) {"RST retained original history"}
        check(t[oldRepeat]!=epoch.getInt(d)) {"RST retained old regeneration"}
        cases++
    }
    println("PASS: $cases real DSP feedback memory and queued division cases")
}
