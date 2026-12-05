package com.example.rotaryisolator
internal class DiagnosticAdapter {
    private val dsp=StereoFxProcessor(48000,historicalSelectableSend=true,restored1506Audio=true,restored1404Audio=true)
    private val dry=ShortArray(2048);private val wet=ShortArray(2048)
    fun process(input:ShortArray,output:ShortArray,n:Int,d:Int,mode:Int,mask:Int,fb:Int,tone:Int,phase:Float){
        for(i in 0 until n){dry[2*i]=input[i];dry[2*i+1]=input[i]}
        dsp.process(dry,wet,n,0,50,420,14000,false,false,300,delayMixPercent=70,delayBpm=120f,delayEnabled=true,delayDivision=d,delayMode=mode,delayFeedbackPercent=fb,delayTonePercent=tone,fxLowEnabled=mask and 1 != 0,fxMidEnabled=mask and 2 != 0,fxHighEnabled=mask and 4 != 0,fxPhaseOffsetMs=phase)
        for(i in 0 until n)output[i]=wet[2*i]
    }
}
