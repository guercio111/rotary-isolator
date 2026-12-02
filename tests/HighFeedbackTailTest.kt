package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun field(name:String)=SchroederReverb::class.java.getDeclaredField(name).apply{isAccessible=true}
private fun step(d:SchroederReverb,i:ShortArray,o:ShortArray,n:Int,division:Int,fb:Int) {
    d.process(i,o,n,0,50,420,14000,false,false,300,
        delayMixPercent=100,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
        delayDivision=division,delayManualMode=false,delayMode=1,
        delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true)
}
fun main() {
    val input=ShortArray(BLOCK);val output=ShortArray(BLOCK)
    var checks=0
    // 80 Hz is an integer number of cycles in each selected interval at
    // 120 BPM. Coherent repeats stress the real regeneration/return path.
    for(division in 5..9) {
        val d=SchroederReverb(RATE)
        val period=24000 * (1 shl (division-5))
        val total=period*12+RATE
        var position=0
        var peak=0
        var limiting=false
        var sum=0.0;var fundamentalSin=0.0;var fundamentalCos=0.0
        var count=0
        while(position<total) {
            val n=min(BLOCK,total-position)
            for(j in 0 until n)input[j]=(24000*sin(2*PI*80*(position+j)/RATE)).toInt().toShort()
            step(d,input,output,n,division,90)
            if(field("delayLimiter").getFloat(d)<0.95f)limiting=true
            for(j in 0 until n) {
                val at=position+j
                peak=max(peak,abs(output[j].toInt()))
                if(at>=total-RATE) {
                    val y=output[j]/32767.0
                    val p=2*PI*80*at/RATE
                    sum+=y*y;fundamentalSin+=y*sin(p);fundamentalCos+=y*cos(p);count++
                }
            }
            position+=n
        }
        check(limiting) {"high feedback stress must exercise limiter"}
        checks++
        check(peak<=ceil(0.85*32767).toInt()+1) {"delay peak exceeded headroom: $peak"}
        checks++
        val energy=sum/count
        val fundamentalEnergy=2*(fundamentalSin*fundamentalSin+fundamentalCos*fundamentalCos)/(count.toDouble()*count)
        val residual=sqrt(max(0.0,energy-fundamentalEnergy)/max(1e-12,fundamentalEnergy))
        println("TAIL_STRESS division=$division peak=$peak residual=$residual")
        check(residual<0.08) {"steady tone excessive distortion: $residual"}
        checks++
        // Release input and verify the regenerated tail remains bounded.
        input.fill(0)
        repeat(ceil((period*2.0)/BLOCK).toInt()){
            step(d,input,output,BLOCK,division,90)
            check(output.all{abs(it.toInt())<=ceil(0.85*32767).toInt()+1})
        }
        checks++
    }
    println("PASS: $checks high-feedback return headroom and tail checks")
}
