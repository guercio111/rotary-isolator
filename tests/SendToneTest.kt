package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun gain(p:Int,hz:Double):Double {
    val f=SchroederReverb.SendTone(RATE)
    f.prepare(p)
    var a=0.0; var b=0.0
    for(i in 0 until RATE) {
        val x=sin(2*PI*hz*i/RATE).toFloat()
        val y=f.tick(x)
        check(y.isFinite())
        if(i>=RATE/2){a+=x*x;b+=y*y}
    }
    return 10*log10(b/a)
}
private fun step(d:SchroederReverb,i:ShortArray,o:ShortArray,mode:Int,division:Int,p:Int,mask:Int){
    d.process(i,o,BLOCK,0,50,420,14000,false,false,300,
        delayMixPercent=55,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
        delayDivision=division,delayManualMode=false,delayMode=mode,
        delayFeedbackPercent=90,delayTonePercent=p,
        fxLowEnabled=mask and 1 != 0,fxMidEnabled=mask and 2 != 0,fxHighEnabled=mask and 4 != 0)
}
fun main(){
    for(hz in doubleArrayOf(100.0,250.0,1000.0,6000.0,10000.0)){
        val left=gain(0,hz);val flat=gain(50,hz);val right=gain(100,hz)
        println("SEND_TONE hz=$hz lowDb=$left flatDb=$flat highDb=$right")
        check(abs(flat)<0.001)
        if(hz==250.0)check(left in -3.2..-2.8)
        if(hz==6000.0)check(right in -3.2..-2.8)
        if(hz==100.0)check(left> -1 && right< -60)
        if(hz==10000.0)check(left< -50 && right> -1)
    }
    // With TONE centered, the new full-band production path must be
    // sample-identical to the old all-band path for every effect.
    for(mode in 0..2){
        val old=SchroederReverb(RATE);val fresh=SchroederReverb(RATE,sendToneV10=true)
        val i=ShortArray(BLOCK);val a=ShortArray(BLOCK);val b=ShortArray(BLOCK)
        for(k in 0..95){
            for(j in i.indices)i[j]=(1500*sin(2*PI*123*(k*BLOCK+j)/RATE)+900*sin(2*PI*3900*(k*BLOCK+j)/RATE)).toInt().toShort()
            step(old,i,a,mode,1,50,7);step(fresh,i,b,mode,1,50,k%8)
            check(a.contentEquals(b)){"flat or routing regression mode=$mode block=$k"}
        }
    }
    // Knob motion cannot alter even one sample of the regeneration memory.
    val field=SchroederReverb::class.java.getDeclaredField("delayRegeneration").apply{isAccessible=true}
    val index=SchroederReverb::class.java.getDeclaredField("delayWriteIndex").apply{isAccessible=true}
    for(mode in 0..2){
        val a=SchroederReverb(RATE,sendToneV10=true);val b=SchroederReverb(RATE,sendToneV10=true)
        val i=ShortArray(BLOCK);val x=ShortArray(BLOCK);val y=ShortArray(BLOCK)
        for(k in 0..99){
            for(j in i.indices)i[j]=(1200*sin(2*PI*997*(k*BLOCK+j)/RATE)).toInt().toShort()
            step(a,i,x,mode,1,50,7);step(b,i,y,mode,1,k%101,0)
        }
        check(index.getInt(a)==index.getInt(b))
        check((field.get(a) as FloatArray).contentEquals(field.get(b) as FloatArray)){"TONE changed feedback mode=$mode"}
    }
    println("PASS: new SEND TONE endpoints, neutral identity, bypass of all eight old masks and unchanged regeneration PCM")
}
