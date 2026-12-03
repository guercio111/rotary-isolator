package com.example.rotaryisolator
import java.io.ByteArrayOutputStream
fun main(){
    val d=DryWetDiagnostic(40f,1000,1)
    // 1 second usable plus 2.25 seconds of padding on each side.
    val x=ShortArray(11000){((it/2)%1000+1000).toShort()}
    val y=ShortArray(11000){if(it%2==0)20000 else -20000}
    check(!d.append(x.copyOfRange(0,1000),y.copyOfRange(0,1000),1000))
    check(d.append(x.copyOfRange(1000,11000),y.copyOfRange(1000,11000),10000))
    fun sample(a:ByteArray,frame:Int,ch:Int):Int {val i=44+frame*4+ch*2;return ((a[i].toInt() and 255) or (a[i+1].toInt() shl 8)).toShort().toInt()}
    for(wet in listOf(false,true)){
        val b=ByteArrayOutputStream();d.writeRaw(b,wet);val a=b.toByteArray()
        check(a.size==44+11000*2)
        for(i in x.indices)check(sample(a,i/2,i%2)==(if(wet)y[i] else x[i]).toInt())
    }
    for(correction in intArrayOf(-250,-39,0,39,250)){
        val b=ByteArrayOutputStream();d.writeWav(b,correction);val a=b.toByteArray()
        check(String(a.copyOfRange(0,4))=="RIFF"&&String(a.copyOfRange(8,12))=="WAVE")
        check(a.size==44+5000*4)
        val original=x[(2250+500+40+correction)*2].toInt()
        check(kotlin.math.abs(sample(a,500,0)-original*0.45f)<=0.5f)
        check(sample(a,2500,0)==9000)
        check(kotlin.math.abs(sample(a,4500,0)-(original+20000)*0.45f)<=0.5f)
        check(sample(a,1500,0)==0&&sample(a,3500,0)==0)
        check(d.stats(correction).over==0)
    }
    println("PASS: raw PCM identity, signed offset selection, comparison headroom and exact frame lengths")
}
