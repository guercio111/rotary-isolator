package com.example.rotaryisolator
import kotlin.math.*
fun main(){
    val rate=48000;val b=1024
    val p=PredictedSumGuard(rate)
    val d=ShortArray(b*2);val w=ShortArray(b*2)
    var frame=0;var before=0;var after=0;var peaks=0
    var unchangedQuiet=0
    for(k in 0 until 150){
        for(i in 0 until b){
            val n=frame+i
            val x=(0.8*sin(2*PI*440*n/rate)*32767).roundToInt().toShort()
            val y=(0.65*sin(2*PI*440*n/rate)*32767).roundToInt().toShort()
            d[2*i]=x;d[2*i+1]=x;w[2*i]=y;w[2*i+1]=y
        }
        val original=w.copyOf()
        p.process(d,w,b,120f,0f,k>=25)
        if(k<25)check(original.contentEquals(w)){"Disabled path changed"}
        if(k>=30)for(i in 0 until b){
            if(abs(d[2*i].toInt()+original[2*i].toInt())>32767)before++
            if(abs(d[2*i].toInt()+w[2*i].toInt())>32767)after++
            if(abs(w[2*i].toInt())>1000)peaks++
        }
        frame+=b
    }
    check(before>0&&after==0&&peaks>1000)
    d.fill(0);w.fill(1000)
    repeat(40){w.fill(1000);p.process(d,w,b,120f,0f,true)}
    check(w.all{it==1000.toShort()}){"Quiet wet level not restored"}
    w.fill(2000);p.process(d,w,b,120f,0f,false)
    check(w.all{it==2000.toShort()})
    println("PASS: predicted aligned peaks "+before+" -> "+after+"; normal bypass exact; quiet repeats unity")
}

// Optional comparison only, original audio path remains available.
