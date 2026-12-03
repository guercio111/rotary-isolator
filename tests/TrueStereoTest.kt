package com.example.rotaryisolator
import kotlin.math.*
private const val RATE=48000
private const val BLOCK=1024
private fun dsp(d:SchroederReverb,i:ShortArray,o:ShortArray,mode:Int,division:Int,mix:Int,fb:Int) {
    d.process(i,o,BLOCK,0,50,420,14000,false,false,300,
      delayMixPercent=mix,delayBpm=120f,delayEnabled=true,delayFadeMs=300,
      delayDivision=division,delayManualMode=false,delayMode=mode,
      delayFeedbackPercent=fb,delayTonePercent=50,fxLowEnabled=true,fxMidEnabled=true,fxHighEnabled=true,fxPhaseOffsetMs=-80f)
}
private fun mid(l:Short,r:Short)=((l.toInt()+r.toInt())/2).toShort()
private fun run(mode:Int,division:Int,side:Double,fb:Int) {
    val mono=SchroederReverb(RATE,sendToneV10=true)
    val left=SchroederReverb(RATE,sendToneV10=true)
    val right=SchroederReverb(RATE,sendToneV10=true)
    val l=ShortArray(BLOCK);val r=ShortArray(BLOCK);val m=ShortArray(BLOCK)
    val wl=ShortArray(BLOCK);val wr=ShortArray(BLOCK);val wm=ShortArray(BLOCK)
    val latency=3840;val delay=24000*(1 shl(division-5))
    val ql=ShortArray(latency);val qr=ShortArray(latency);val qm=ShortArray(latency)
    var pos=0
    var monoEnergy=0.0;var stereoEnergy=0.0;var drySide=0.0;var wetSide=0.0
    var dryPower=0.0;var monoCross=0.0;var stereoCross=0.0
    var maxFoldError=0;var maxMonoError=0;var monoNs=0L;var stereoNs=0L;var timed=0
    repeat(80){dsp(mono,m,wm,mode,division,70,fb);dsp(left,l,wl,mode,division,70,fb);dsp(right,r,wr,mode,division,70,fb)}
    val warm=delay*3+RATE/2
    for(k in 0 until ceil((warm+RATE).toDouble()/BLOCK).toInt()){
        for(j in l.indices){
            val t=k*BLOCK+j;val p=t.toDouble()/RATE
            val center=900*sin(2*PI*4000*p)+900*sin(2*PI*110*p)*(0.4+0.6*exp(-(t%24000)/1800.0))
            val s=side*(700*sin(2*PI*1703*p)+600*sin(2*PI*4000.5*p))
            l[j]=(center+s).roundToInt().toShort();r[j]=(center-s).roundToInt().toShort();m[j]=mid(l[j],r[j])
        }
        var start=System.nanoTime();dsp(mono,m,wm,mode,division,70,fb);val mt=System.nanoTime()-start
        start=System.nanoTime();dsp(left,l,wl,mode,division,70,fb);dsp(right,r,wr,mode,division,70,fb);val st=System.nanoTime()-start
        if(k*BLOCK>=warm){monoNs+=mt;stereoNs+=st;timed++}
        for(j in l.indices){
            val a=ql[pos].toDouble();val b=qr[pos].toDouble();val c=qm[pos].toDouble()
            ql[pos]=wl[j];qr[pos]=wr[j];qm[pos]=wm[j];pos=(pos+1)%latency
            if(k*BLOCK+j>=warm){
                val x=l[j].toDouble();val y=r[j].toDouble()
                dryPower+=(x*x+y*y)/2
                monoEnergy+=((x+c)*(x+c)+(y+c)*(y+c))/2
                stereoEnergy+=((x+a)*(x+a)+(y+b)*(y+b))/2
                monoCross+=(x+y)*c;stereoCross+=x*a+y*b
                drySide+=(x-y)*(x-y)/4;wetSide+=(a-b)*(a-b)/4
                maxFoldError=max(maxFoldError,abs(((a+b)/2-c).roundToInt()))
                if(side==0.0)maxMonoError=max(maxMonoError,max(abs((a-c).roundToInt()),abs((b-c).roundToInt())))
            }
        }
    }
    check(maxMonoError==0) {"identical mono must remain bit-identical"}
    check(mono.getFxPhaseDelayMs()==left.getFxPhaseDelayMs()&&left.getFxPhaseDelayMs()==right.getFxPhaseDelayMs())
    check(side==0.0||wetSide>0)
    println("STEREO_AB mode=$mode division=$division side=$side fb=$fb monoMixDb="+(10*log10(monoEnergy/dryPower))+" stereoMixDb="+(10*log10(stereoEnergy/dryPower))+" monoInterference="+monoCross/dryPower+" stereoInterference="+stereoCross/dryPower+" wetSideDb="+(10*log10(max(wetSide,1e-12)/max(drySide,1e-12)))+" monoFoldMaxPcm=$maxFoldError identicalMonoMaxPcm=$maxMonoError monoMs="+monoNs/1e6/timed+" stereoMs="+stereoNs/1e6/timed)
}
fun main(){
    for(mode in 0..2)for(division in intArrayOf(5,6))for(side in doubleArrayOf(0.0,1.0,2.0))for(fb in intArrayOf(0,90))run(mode,division,side,fb)
    println("PASS: 36 true stereo simulations, identical phase coordinates, mono identity; CPU timings are host-only")
}
