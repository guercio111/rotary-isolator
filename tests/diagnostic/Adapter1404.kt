package com.example.rotaryisolator
internal class DiagnosticAdapter {
    private val dsp=SchroederReverb(48000)
    fun process(input:ShortArray,output:ShortArray,n:Int,d:Int,mode:Int,mask:Int,fb:Int,tone:Int,phase:Float){
        dsp.process(input,output,n,0,50,420,14000,false,false,300,delayMixPercent=70,delayBpm=126.91f,delayEnabled=true,delayDivision=d,delayMode=mode,delayFeedbackPercent=fb,delayTonePercent=tone,fxLowEnabled=mask and 1 != 0,fxMidEnabled=mask and 2 != 0,fxHighEnabled=mask and 4 != 0,fxPhaseOffsetMs=phase)
    }
}
