package com.example.rotaryisolator
import java.io.ByteArrayOutputStream
fun main(){
    val d=DryWetDiagnostic(1f,1000,1)
    val x=ShortArray(2002){if(it%2==0)30000 else -30000}
    val y=ShortArray(2002){if(it%2==0)20000 else -20000}
    check(!d.append(x.copyOfRange(0,1000),y.copyOfRange(0,1000),1000))
    check(d.append(x.copyOfRange(1000,2002),y.copyOfRange(1000,2002),1002))
    check(d.stats()==DryWetDiagnostic.Stats(50000,2000,2000))
    val b=ByteArrayOutputStream();d.writeWav(b);val a=b.toByteArray()
    check(String(a.copyOfRange(0,4))=="RIFF"&&String(a.copyOfRange(8,12))=="WAVE")
    check(a.size==44+5000*4)
    fun sample(frame:Int,ch:Int):Int {val i=44+frame*4+ch*2;return ((a[i].toInt() and 255) or (a[i+1].toInt() shl 8)).toShort().toInt()}
    check(sample(500,0)==13500&&sample(2500,0)==9000&&sample(4500,0)==22500)
    check(sample(1500,0)==0&&sample(3500,0)==0)
    check(sample(4500,1)==-22500)
    println("PASS: local WAV sections, shared headroom, exact sample counts and overs statistics")
}
