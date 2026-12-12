#include <algorithm>
#include <cmath>
#include <cstdint>
#include "internal/DelayDSPKernel.h"
#include "internal/Biquad.h"
// DaisySP upstream SoftLimit/SoftClip, extracted without modification.
// Source: https://github.com/daisyaudio/DaisySP/blob/master/Source/Utility/dsp.h
// Git blob: 619abdb5014b3b167f27457ab635608a0bd2a6a9
/*
Copyright (c) 2020 Electrosmith, Corp, Emilie Gillet
DaisySP, copyright (c) 2020 Electrosmith, Corp. 

Published under the MIT license:

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

-------------------------------------------------------------------------------

Plaits, copyright 2016 Emilie Gillet (emilie.o.gillet@gmail.com)

Published under the MIT license:

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.

-------------------------------------------------------------------------------

Soundpipe, copyright 2015 Paul Batchelor

Published under the MIT license:

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
*/
namespace daisysp {
/** Soft Limiting function ported extracted from pichenettes/stmlib */
inline float SoftLimit(float x)
{
    return x * (27.f + x * x) / (27.f + 9.f * x * x);
}

/** Soft Clipping function extracted from pichenettes/stmlib */
inline float SoftClip(float x)
{
    if(x < -3.0f)
        return -1.0f;
    else if(x > 3.0f)
        return 1.0f;
    else
        return SoftLimit(x);
}


}
namespace frequalizer {
// Unity below knee, slope 1 at knee. Shape only the audible delay return,
// never its feedback tap or the separately rendered reverb.
inline float softWet(float x){
    constexpr float knee=.84f, span=.06f;
    const float a=std::abs(x);
    if(a<=knee)return x;
    return std::copysign(knee+span*daisysp::SoftClip((a-knee)/span),x);
}

// Unity at low levels, smooth bounded peak regeneration in every mode.
inline float softRegeneration(float x){
    constexpr float knee=.58f, span=.26f;
    const float a=std::abs(x);
    return a<=knee?x:std::copysign(knee+span*daisysp::SoftClip((a-knee)/span),x);
}
// Mild non-resonant feedback damping, never applied to the direct first repeat.
// 1713 cleanup A/B: modest extra non-resonant HF damping in the loop
// only. Same unity DC, cutoff, first-repeat gain, tap ages and regeneration.
inline float loopDampingAmount(int mode){return mode==0?.19f:(mode==1?.28f:.14f);}
inline float loopDampingCoefficient(float rate){return 1.f-std::exp(-6.28318530718f*2600.f/rate);}
inline float clamp(float x,float lo,float hi){return std::max(lo,std::min(x,hi));}
// Manual-only balance: suppress dense short echoes, increase slow tail
// audibility without moving a tap or increasing regeneration above unity.
inline float smoothRange(float x,float lo,float hi){
    const float t=clamp((x-lo)/(hi-lo),0.f,1.f);
    return t*t*(3.f-2.f*t);
}
// Extend the proven 1705 non-resonant damping only to the boosted manual
// return. Leave the low-frequency loop gain, first repeat and BEAT path intact.
inline float manualDampingAmount(int mode,float seconds,float fb){
    const float extra=.06f+.07f*smoothRange(seconds,.30f,1.50f);
    return loopDampingAmount(mode)+extra*smoothRange(fb,0.f,.85f);
}
// Independent Short/Long voicing: retain unity through a larger linear
// range, inspired by the EngineX unity-below-knee principle. The same .84
// ceiling and peak guard remain; the established Dub branch is unchanged.
inline float openDelayRegeneration(float x){
    constexpr float knee=.70f,span=.14f;
    const float a=std::abs(x);
    return a<=knee?x:std::copysign(knee+span*daisysp::SoftClip((a-knee)/span),x);
}
inline float beatFeedbackMax(int mode){return mode==0?.72f:(mode==1?.87f:.89f);}
inline float manualFeedbackMax(int mode,float seconds){
    const float base=beatFeedbackMax(mode);
    const float fast=1.f-smoothRange(seconds,.020f,.180f);
    const float slow=smoothRange(seconds,.30f,1.50f);
    const float top=mode==0?.85f:(mode==1?.92f:.93f);
    return base*(1.f-.24f*fast)+(top-base)*slow;
}
inline float manualWetScale(float seconds){
    return 1.f-.12f*(1.f-smoothRange(seconds,.020f,.180f))+.27f*smoothRange(seconds,.30f,1.50f);
}
// The retired tail must fade in from its first valid sample, not from
// the earlier retirement timestamp. A partially filled history otherwise
// becomes audible at full gain after a rapid division switch.
inline float retiredEntryGain(float remaining,int validFrames,int elapsed,int fadeFrames){
    const float validElapsed=float(validFrames)-remaining;
    if(validElapsed<0.f || remaining<=0.f)return 0.f;
    return clamp(std::min(float(elapsed+1),validElapsed+1.f)/float(fadeFrames),0.f,1.f);
}
// Change the recirculation read only at zero loop gain. Never sum two
// correlated feedback taps, slew through old audio, or change the BPM clock.
// The existing audible old/new tap crossfade remains exactly as before.
class FeedbackHandoff {
    float age=0.f, level=1.f;
    int mode=-1;
    bool fading=false;
    const float step, smallChange;
public:
    explicit FeedbackHandoff(float rate):step(1.f/std::max(1.f,std::round(rate*.002f))),smallChange(rate*.001f){}
    void clear(){age=0.f;level=1.f;mode=-1;fading=false;}
    void update(float requested,int requestedMode){
        if(mode<0){age=requested;mode=requestedMode;level=1.f;return;}
        const bool large=std::abs(age-requested)>smallChange || mode!=requestedMode;
        if(!fading && level==1.f && large)fading=true;
        if(fading){
            level=std::max(0.f,level-step);
            if(level<=step*.001f){level=0.f;age=requested;mode=requestedMode;fading=false;}
        } else {
            if(!large)age=requested;
            level=std::min(1.f,level+step);
            if(level>=1.f-step*.001f)level=1.f;
        }
    }
    float tapAge()const{return age;}
    float gain()const{return level*level*(3.f-2.f*level);}
};
// Short output-only continuity bridge for an abrupt history retirement.
// This never enters the feedback loop or moves a delay tap.
class WetDeclick {
    float previous=0.f, correction=0.f;
    int remaining=0;
    const int length;
public:
    explicit WetDeclick(float rate):length(std::max(1,int(rate*.002f))){}
    void clear(){previous=correction=0.f;remaining=0;}
    float process(float x,bool boundary){
        if(boundary){correction=previous-x;remaining=length;}
        if(remaining>0){const float t=float(remaining--)/length;x+=correction*t*t*(3.f-2.f*t);}
        previous=x;return x;
    }
};
// Real upstream kernels: separate audible reads and an unshifted feedback read.
class Channel {
    const float rate;
    lab::AudioContext ctx;
    lab::ContextRenderLock lock;
    lab::DelayDSPKernel oldTap,newTap,feedbackTap,regenOldTap,regenNewTap,regenFeedbackTap,outgoingTap;
    int historyFrames=0, outgoingFrames=0, outgoingValid=0;
    float outgoingAge=0.f;
    bool wasActive=false;
    int historyDivision=-1; bool divisionPending=false;
    float historyFade=0.f;
    FeedbackHandoff feedbackHandoff;
    WetDeclick wetDeclick;
    lab::Biquad lowBand,upperBand,highBand,dubFilter,dubHighpass,toneLow,toneHigh;
    float previous=0,wet=0,regen=0,modeDub=0,l=1,m=1,h=1,toneDb=0;
    float alpha,bandAlpha,peakRelease;
    float sendPeak=0.f,feedbackPeak=0.f;
    float loopLow=0.f,loopDamping=0.f,loopAlpha=0.f,manualWet=1.f;
    int tail=0,fadeLength,coeffFrames=0;
    bool started=false;
    static float tick(lab::Biquad& filter,float x){float y=0;filter.process(&x,&y,1);return y;}
    float tap(lab::DelayDSPKernel& kernel,float x,float age){
        kernel.setExternalDelayFrames(clamp(age,1.f,34.f*rate-2.f));
        float y=0;kernel.process(lock,&x,&y,1);return y;
    }
public:
    explicit Channel(float sr):rate(sr),ctx(sr),lock(&ctx),oldTap(34.0,sr),newTap(34.0,sr),feedbackTap(34.0,sr),regenOldTap(34.0,sr),regenNewTap(34.0,sr),regenFeedbackTap(34.0,sr),outgoingTap(34.0,sr),feedbackHandoff(sr),wetDeclick(sr){
        alpha=1-std::exp(-1.f/(sr*.015f));bandAlpha=1-std::exp(-1.f/(sr*.006f));fadeLength=std::max(1,int(sr*.008f));
        // Faster recovery after loud hits; retain instantaneous peak protection.
        peakRelease=std::exp(-1.f/(sr*.012f));
        loopAlpha=loopDampingCoefficient(sr);
        lowBand.setLowpassParams(250.0/(sr*.5),0);
        upperBand.setHighpassParams(250.0/(sr*.5),0);
        highBand.setHighpassParams(2500.0/(sr*.5),0);
        dubFilter.setLowpassParams(4200.0/(sr*.5),0);
        dubHighpass.setHighpassParams(65.0/(sr*.5),0);
        toneLow.setLowShelfParams(1000.0/(sr*.5),0);toneHigh.setHighShelfParams(3500.0/(sr*.5),0);
    }
    void clear(){
        oldTap.reset();newTap.reset();feedbackTap.reset();regenOldTap.reset();regenNewTap.reset();regenFeedbackTap.reset();outgoingTap.reset();feedbackHandoff.clear();wetDeclick.clear();
        outgoingFrames=outgoingValid=0;outgoingAge=0.f;
        historyFrames=0;wasActive=false;historyDivision=-1;divisionPending=false;historyFade=0.f;
        lowBand.reset();upperBand.reset();highBand.reset();dubFilter.reset();dubHighpass.reset();toneLow.reset();toneHigh.reset();
        manualWet=1.f;previous=wet=regen=modeDub=toneDb=sendPeak=feedbackPeak=loopLow=loopDamping=0;l=m=h=1;tail=coeffFrames=0;started=false;
    }
    void reset(){if(started && !tail)tail=fadeLength;}
#ifdef LABSOUND_HOST_TEST
    float diagRequested=0.f,diagSafe=0.f,diagHandoff=1.f;
    bool diagRetiring=false;
#endif
    float process(float x,float oldAge,float newAge,float blend,float feedbackAge,bool enabled,int mode,float mix,float fb,float tone,bool lo,bool mi,bool hi,int division=-1){
        // Keep the direct delay line primed at zero LEVEL for immediate
        // reopening, but do not secretly regenerate echoes while closed.
        // Only explicit OFF or RST clears history.
        const bool active=enabled && mix>0.f;
        if(!started&&!enabled)return 0;
        if(!started){started=true;modeDub=mode==2?1.f:0.f;loopDamping=loopDampingAmount(mode);}
        if(!enabled&&!tail)reset();
        // Feedback-only A/B: raise maximum regeneration; preserve curve, timing, routing and safety.
        const bool manual=division==10;
        const float periodSeconds=feedbackAge/rate;
        const float maxRegen=manual?manualFeedbackMax(mode,periodSeconds):beatFeedbackMax(mode);
        const float target=maxRegen*std::pow(clamp(fb,0,1),.65f);
        manualWet+=((manual?manualWetScale(periodSeconds):1.f)-manualWet)*alpha;
        regen+=((active?target:0.f)-regen)*alpha;modeDub+=((mode==2?1.f:0.f)-modeDub)*alpha;wet+=((active&&!tail?std::pow(clamp(mix,0,1),.65f):0.f)-wet)*alpha;
        l+=((lo?1.f:0.f)-l)*bandAlpha;m+=((mi?1.f:0.f)-m)*bandAlpha;h+=((hi?1.f:0.f)-h)*bandAlpha;
        const float bass=tick(lowBand,x),treble=tick(highBand,x),middle=x-bass-treble;
        // 1616 A/B: MID+HIGH must not use the phase-rotated subtraction x-LP(x).
        // A direct Butterworth HP removes the +2.09 dB overshoot near 318 Hz.
        // Continuous weights preserve smooth band changes; all other settled masks
        // (including HIGH only and full-band) retain their original responses.
        const float upper=tick(upperBand,x);
        const float upperWeight=std::max(0.f,std::min(m,h)-l);
        const float send=bass*l+middle*m+treble*h+upperWeight*(upper-(x-bass));
        // Experimental Dub Echo: band-limited recirculation and unity-gain soft knee.
        // Concept reference: https://github.com/Cd1s/EngineX-OS/issues/88
        // Independent implementation using existing LabSound and DaisySP kernels;
        // no EngineX source imported, no change to the clock or delay read ages.
        const float bandlimited=tick(dubFilter,tick(dubHighpass,previous));
        // Preserve the exact 1700 Dub filter; Short/Long remain spectrally open.
        // Soft-knee protection is shared but the three feedback gains differ.
        const float filtered=softRegeneration(bandlimited);
        const float open=openDelayRegeneration(previous);
        const float rawFeedback=open+(filtered-open)*modeDub;
        const float dampingTarget=manual?manualDampingAmount(mode,periodSeconds,fb):loopDampingAmount(mode);
        loopDamping+=(dampingTarget-loopDamping)*alpha;
        if(!active || fb<=0.f || tail)loopLow=0.f;
        else loopLow+=loopAlpha*(rawFeedback-loopLow);
        const float feedback=rawFeedback+loopDamping*(loopLow-rawFeedback);
        if(division>=0 && division!=historyDivision){divisionPending=historyDivision>=0;historyDivision=division;}
        const float priorAge=feedbackHandoff.tapAge();
        feedbackHandoff.update(std::max(1.f,feedbackAge-1.f),mode);
        const float currentAge=feedbackHandoff.tapAge();
        // Handoff changes the loop read at zero gain. Retire the old epoch,
        // keeping its already-written tail audible at its original delay.
        const bool retiring=active && wasActive && priorAge>0.f && std::abs(currentAge-priorAge)>rate*.001f && (division<0 || divisionPending);
        if(retiring){
            divisionPending=false;
            outgoingAge=priorAge+1.f;outgoingFrames=0;outgoingValid=historyFrames;
            historyFrames=0;sendPeak=feedbackPeak=loopLow=0.f;
        }
        // Peak envelopes constrain only recirculation when it would overload.
        // Leave the first repeat, linear low-level tails and delay timing untouched.
        const float direct=.48f*send;
        // No peak-memory carryover from closed LEVEL or inactive regeneration.
        // The delay history still primes the direct first repeat as in 1623.
        if(active && fb>0.f && !tail){
            sendPeak=std::max(std::abs(direct),sendPeak*peakRelease);
            feedbackPeak=std::max(std::abs(feedback),feedbackPeak*peakRelease);
        } else {
            sendPeak=feedbackPeak=0.f;
        }
        const float requestedGain=regen*feedbackHandoff.gain();
        const float available=std::max(0.f,.85f-sendPeak);
        const float safeGain=std::min(requestedGain,available/std::max(1e-6f,feedbackPeak));
        const float injection=(enabled&&!tail)?direct:0.f;
        if(active&&!wasActive){divisionPending=false;historyFrames=0;historyFade=0.f;outgoingValid=0;}
        wasActive=active;
        if(active)historyFrames=std::min(historyFrames+1,int(34.f*rate));
        historyFade=active?1.f:std::max(0.f,historyFade-1.f/fadeLength);
        const float regenerated=(enabled&&!tail&&active)?safeGain*feedback:0.f;
        // Epoch gate: stale ring samples cannot re-enter after LEVEL reopens.
        // No allocation or large buffer clear on the audio thread at LEVEL changes.
        auto valid=[&](float age){return historyFrames>=std::ceil(age)+1.f?1.f:0.f;};
#ifdef LABSOUND_HOST_TEST
        diagRequested=requestedGain;diagSafe=safeGain;diagHandoff=feedbackHandoff.gain();diagRetiring=retiring;
#endif
        const float da=tap(oldTap,injection,oldAge), db=tap(newTap,injection,newAge);
        const float ra=tap(regenOldTap,regenerated,oldAge), rb=tap(regenNewTap,regenerated,newAge);
        const float rf=tap(regenFeedbackTap,regenerated,feedbackHandoff.tapAge());
        // Fade in only the audible regenerated history; loop timing and direct
        // first repeat retain their original sample-accurate gates.
        auto audibleValid=[&](float age){
            const float t=clamp((historyFrames-std::ceil(age))/(rate*.002f),0.f,1.f);
            return t*t*(3.f-2.f*t);
        };
        const float a=da+ra*audibleValid(oldAge)*historyFade;
        const float b=db+rb*audibleValid(newAge)*historyFade;
        previous=tap(feedbackTap,injection,feedbackHandoff.tapAge())+(active?rf*valid(feedbackHandoff.tapAge()):0.f);
        // Read retired history at fixed age, never feed it into the new loop.
        const float retired=tap(outgoingTap,regenerated,std::max(1.f,outgoingAge));
        float retiredWet=0.f;
        if(outgoingValid>0 && active){
            const float remaining=outgoingAge-float(outgoingFrames);
            if(remaining>0.f && remaining<=outgoingValid){
                const float edge=clamp(remaining/float(fadeLength),0.f,1.f);
                const float start=retiredEntryGain(remaining,outgoingValid,outgoingFrames,fadeLength);
                retiredWet=retired*edge*start;
            }
            if(++outgoingFrames>=std::ceil(outgoingAge))outgoingValid=0;
        }
        const float delayed=a+(b-a)*clamp(blend,0,1)+retiredWet;
        toneDb+=(tone-toneDb)*alpha;
        if((coeffFrames++ & 31)==0){
            toneLow.setLowShelfParams(1500.0/(rate*.5),-24.f*std::max(0.f,toneDb));
            toneHigh.setHighShelfParams(2500.0/(rate*.5),24.f*std::min(0.f,toneDb));
        }
        const float colored=tick(toneHigh,tick(toneLow,delayed));
        const float fade=tail?float(tail)/fadeLength:1.f;
        const float y=wetDeclick.process(colored*wet*fade*manualWet,retiring);
        if(tail && --tail==0)clear();
        return std::isfinite(y)?y:0.f;
    }
};
class Stereo {
    Channel left;
public:
    explicit Stereo(float sr):left(sr){}
    void reset(){left.reset();}
    void process(const int16_t* in,int16_t* out,int n,const float* oldAge,const float* newAge,const float* blend,const float* feedbackAge,bool enabled,int mode,int mix,int feedback,int tone,bool lo,bool mi,bool hi,int division=-1){
        const float m=clamp(mix/100.f,0,1),fb=clamp(feedback/90.f,0,1),t=clamp((tone-50)/50.f,-1,1);
        for(int i=0;i<n;++i){
            // 1600 clean baseline, mono send and a single LabSound delay loop.
            // Dry playback is external; existing reverb return remains untouched.
            const float mono=(float(in[2*i])+float(in[2*i+1]))/65536.f;
            const float a=softWet(left.process(mono,oldAge[i],newAge[i],blend[i],feedbackAge[i],enabled,mode,m,fb,t,lo,mi,hi,division));
            const float b=a;
            // Diagnostic: invert only the delay WET return. Reverb, loop and clock unchanged.
            out[2*i]=int16_t(clamp(out[2*i]/32768.f-a,-.90f,.90f)*32767.f);
            out[2*i+1]=int16_t(clamp(out[2*i+1]/32768.f-b,-.90f,.90f)*32767.f);
        }
    }
};
}
#ifdef LABSOUND_HOST_TEST
#include <cassert>
#include <iostream>
int main(){
    using frequalizer::Channel;
    // DaisySP transfer: exact bypass, symmetry, monotonicity and smooth knee.
    {
        float prior=0.f;
        for(int i=0;i<=20000;++i){
            const float x=i*.0001f;
            const float y=frequalizer::softWet(x);
            assert(std::isfinite(y) && y>=prior-1e-6f && y<=.900001f);
            assert(frequalizer::softWet(-x)==-y);
            if(x<=.84f)assert(y==x);
            prior=y;
        }
        assert(frequalizer::softWet(.9f)<.9f && frequalizer::softWet(.9f)>.85f);
        assert(std::abs((frequalizer::softWet(.8401f)-.84f)/.0001f-1.f)<.002f);
        std::cout<<"DAISY_SOFT_WET knee=.84 ceiling=.90 normal_signal_identity=1"<<std::endl;
    }

    // Compare steady MID+HIGH versus full band using actual upstream filters.
    // Feedback off; neutral tone; identical stationary read ages.
    for(int sr:{44100,48000}){
        Channel all(sr),upper(sr);
        const int period=sr/4;
        double allEnergy=0,upperEnergy=0;
        for(int i=0;i<sr*3;++i){
            const float x=.1f*std::sin(6.283185307179586*318*i/sr);
            const float a=all.process(x,period,period,1,period,true,1,1,0,0,true,true,true);
            const float b=upper.process(x,period,period,1,period,true,1,1,0,0,false,true,true);
            if(i>=2*sr){allEnergy+=double(a)*a;upperEnergy+=double(b)*b;}
        }
        const double ratio=std::sqrt(upperEnergy/allEnergy);
        assert(ratio>.82 && ratio<.88);
        std::cout<<"MID_HIGH_DIRECT rate="<<sr<<" ratio_318Hz="<<ratio<<std::endl;
    }
    // A history retirement may abruptly change the wet return. Verify exact
    // continuity, smooth bounded recovery, rapid retrigger and steady identity.
    for(int sr:{44100,48000}){
        frequalizer::WetDeclick d(sr);
        assert(d.process(.25f,false)==.25f);
        float y=d.process(-.25f,true);
        assert(std::abs(y-.25f)<1e-6f);
        for(int i=1;i<=int(sr*.002f);++i){
            const float next=d.process(-.25f,false);
            assert(next<=y+1e-6f && next>=-.250001f);
            assert(std::abs(next-y)<.02f);y=next;
        }
        assert(d.process(-.25f,false)==-.25f);
        y=d.process(.2f,true);
        assert(std::abs(y+.25f)<1e-6f);
        for(int i=0;i<13;++i)y=d.process(.2f,false);
        assert(std::abs(d.process(-.1f,true)-y)<1e-6f);
        d.clear();assert(d.process(.125f,false)==.125f);
        std::cout<<"WET_DECLICK rate="<<sr<<" continuity=1 recovery_ms=2 steady_identity=1"<<std::endl;
    }
    // Regression: a retired delay with only part of its history populated
    // must not jump to full gain when its first valid sample arrives.
    // For fully populated history the original 1692 envelope is identical.
    for(int sr:{44100,48000}){
        const int fade=int(sr*.008f);
        for(int age:{sr/32,sr/16,sr/4,sr/2,4*sr}){
            for(int valid:{1,fade/2,fade,age/2,age,age+fade}){
                if(valid<=0)continue;
                float previous=0.f;
                const int first=std::max(0,age-valid);
                for(int elapsed=std::max(0,first-1);elapsed<std::min(age,first+fade+2);++elapsed){
                    const float gain=frequalizer::retiredEntryGain(float(age-elapsed),valid,elapsed,fade);
                    assert(gain>=0.f && gain<=1.f);
                    assert(gain-previous<=1.f/fade+1e-6f);
                    if(elapsed==first)assert(gain<=1.f/fade+1e-6f);
                    if(valid>=age)assert(gain==frequalizer::clamp(float(elapsed+1)/fade,0.f,1.f));
                    previous=gain;
                }
            }
        }
        assert(frequalizer::retiredEntryGain(100.5f,100,1000,fade)==0.f);
        assert(frequalizer::retiredEntryGain(99.5f,100,1001,fade)<=1.5f/fade+1e-6f);
        std::cout<<"RETIRED_ENTRY rate="<<sr<<" partial_history_ramp=1 full_history_identity=1"<<std::endl;
    }
    // Rapid beat / effect changes: old loop fades to zero before selecting
    // the latest requested age, then recovers in 2 ms. No clock changes.
    {
        frequalizer::FeedbackHandoff handoff(48000);
        const float ages[]={1499,2999,5999,11999,17999,23999,47999,95999,191999,383999};
        handoff.update(ages[0],0);
        assert(handoff.gain()==1 && handoff.tapAge()==ages[0]);
        float prevGain=1,prevAge=ages[0];
        int changes=0;
        for(int i=0;i<12000;++i){
            const int div=(i/35)%10,mode=(i/71)%3;
            handoff.update(ages[div],mode);
            const float g=handoff.gain(),a=handoff.tapAge();
            assert(g>=0 && g<=1 && std::abs(g-prevGain)<.017f);
            if(a!=prevAge){assert(g==0);++changes;}
            prevGain=g;prevAge=a;
        }
        for(int i=0;i<200;++i)handoff.update(ages[9],2);
        assert(changes>0 && handoff.tapAge()==ages[9] && handoff.gain()==1);
        // Same beat, change FX: the single loop also transitions quietly.
        handoff.update(ages[9],0);
        assert(handoff.gain()<1 && handoff.tapAge()==ages[9]);
        for(int i=0;i<200;++i)handoff.update(ages[9],0);
        assert(handoff.gain()==1 && handoff.tapAge()==ages[9]);
        // Continuous small clock corrections must never suppress feedback.
        for(int i=0;i<48000;++i){
            const float a=ages[9]+float(i%32)*.1f;
            handoff.update(a,0);
            assert(handoff.gain()==1 && handoff.tapAge()==a);
        }
        std::cout<<"FEEDBACK_HANDOFF transitions="<<changes<<" settled=1 clock_jitter_gain=1"<<std::endl;
    }
    // Exercise the real Channel through fast live beat/effect switches.
    // The WET sample at a retirement boundary is continuous even with
    // populated feedback history. The existing impulse/control tests below
    // separately protect first-repeat timing and settled feedback strength.
    for(int sr:{44100,48000}) for(bool highOnly:{false,true}){
        Channel c(sr);
        const int periods[]={sr/32,sr/16,sr/8,sr/4,sr/2};
        float previous=0.f,maxBoundary=0.f;int boundaries=0;
        for(int i=0;i<sr*5;++i){
            const int div=(i/(sr/10))%5,mode=(i/(sr/7))%3;
            const float x=.12f*std::sin(6.283185307179586*731*i/sr)+.08f*std::sin(6.283185307179586*3200*i/sr);
            const float y=c.process(x,periods[div],periods[div],1,periods[div],true,mode,1,1,0,false,!highOnly,true,div);
            assert(std::isfinite(y));
            if(c.diagRetiring){
                ++boundaries;
                maxBoundary=std::max(maxBoundary,std::abs(y-previous));
                assert(std::abs(y-previous)<1e-6f);
            }
            previous=y;
        }
        assert(boundaries>20);
        std::cout<<"WET_TRANSITION rate="<<sr<<" high_only="<<highOnly<<" retirements="<<boundaries<<" max_boundary_step="<<maxBoundary<<std::endl;
    }
    // Mono routing: exact duplicate WET even with unequal stereo source.
    {
        frequalizer::Stereo fx(48000);
        constexpr int n=1024,period=128;
        int16_t input[2*n]={},output[2*n]={};
        float a[n],b[n],blend[n],fb[n];
        for(int i=0;i<n;++i){a[i]=b[i]=fb[i]=period;blend[i]=1;}
        for(int i=0;i<48;++i)fx.process(input,output,n,a,b,blend,fb,true,1,100,0,50,true,true,true);
        input[0]=20000;input[1]=0;
        fx.process(input,output,n,a,b,blend,fb,true,1,100,0,50,true,true,true);
        for(int i=0;i<n;++i)assert(output[2*i]==output[2*i+1]);
        assert(output[2*period]<-4790 && output[2*period]>=-4800);
        std::cout<<"MONO_LABSOUND first="<<output[2*period]<<" stereo_equal=1"<<std::endl;
    }
    // LEVEL zero primes direct audio only, so opening is immediate even at
    // the longest beat. Closed LEVEL must not accumulate feedback.
    for(int mode=0;mode<3;++mode)for(int period:{1500,24000,384000}){
        Channel c(48000);
        auto run=[&](float x,float mix){return c.process(x,period,period,1,period,true,mode,mix,1,0,true,true,true);};
        for(int i=0;i<period+48000;++i)assert(run(.25f,0)==0);
        float peak=0;
        for(int i=0;i<720;++i)peak=std::max(peak,std::abs(run(.25f,1)));
        assert(peak>.07f && peak<.14f);
        c.reset();
        for(int i=0;i<384;++i)run(0,0);
        for(int i=0;i<=period+1024;++i)assert(std::abs(run(0,1))<1e-8);
        std::cout<<"LEVEL_PRIMED mode="<<mode<<" period="<<period<<" peak_15ms="<<peak<<" explicit_reset_clean=1"<<std::endl;
    }
    // Continuous render beyond two 34-second history wraps, followed by
    // real control changes on the SAME instance (no reset between changes).
    {
        Channel c(48000);
        float peak=0.f;
        for(int i=0;i<75*48000;++i){
            const int sec=i/48000,mode=(sec/5)%3,period=sec%10<5?24000:96000;
            const float x=.18f*std::sin(6.283185307179586*731*i/48000)+.10f*std::sin(6.283185307179586*6301*i/48000);
            const float y=c.process(x,period,period,1,period,true,mode,1,.65f,0,false,true,true);
            assert(std::isfinite(y));peak=std::max(peak,std::abs(y));
        }
        // Select a short period, zero feedback, and a known continuous source.
        auto measure=[&](float mix,float tone,float fb){
            double e=0;
            for(int i=0;i<96000;++i){
                const float x=.18f*std::sin(6.283185307179586*1000*i/48000)+.1f*std::sin(6.283185307179586*8000*i/48000);
                const float y=c.process(x,2400,2400,1,2400,true,1,mix,fb,tone,true,true,true);
                assert(std::isfinite(y));
                if(i>=72000)e+=y*y;
            }
            return std::sqrt(e/24000);
        };
        const double open=measure(1,0,0),closed=measure(0,0,0),reopen=measure(1,0,0);
        const double dark=measure(1,-1,0),feedback=measure(1,0,.9f);
        assert(open>.01 && closed<1e-6 && std::abs(reopen-open)<.002);
        assert(dark<open*.95 && feedback>open*1.25);
        std::cout<<"LIVE_AFTER_75S peak="<<peak<<" send="<<open<<" closed="<<closed<<" reopen="<<reopen<<" tone_dark="<<dark<<" fb="<<feedback<<std::endl;
    }
    // Real LabSound control sweeps with MID+HIGH (user's normal selection).
    // Windowed input bursts isolate repeat amplitude from phase overlap.
    auto energy=[](int mode,float hz,float mix,float fb,float tone,int repeat,bool onlyHigh=false){
        Channel c(48000);
        constexpr int period=24000, burst=4096;
        auto run=[&](float x){return c.process(x,period,period,1,period,true,mode,mix,fb,tone,false,!onlyHigh,true);};
        for(int i=0;i<48000;++i)run(0);
        double e=0;
        for(int i=0;i<(repeat+1)*period;++i){
            const float x=i<burst?float(.20*std::sin(6.283185307179586*hz*i/48000)*std::pow(std::sin(3.141592653589793*i/burst),2)):0;
            const float y=run(x);
            if(i>=repeat*period && i<repeat*period+burst+1024)e+=y*y;
        }
        return std::sqrt(e/(burst+1024));
    };
    for(int mode=0;mode<3;++mode)for(bool highOnly:{false,true}){
        const double full=energy(mode,1000,1,0,0,1,highOnly);
        const double mid=energy(mode,1000,.5f,0,0,1,highOnly);
        const double zero=energy(mode,1000,0,0,0,1,highOnly);
        assert(full>0 && zero==0 && std::abs(mid/full-std::pow(.5,.65))<.003);
        const double second0=energy(mode,1000,1,0,0,2,highOnly);
        const double second50=energy(mode,1000,1,.5f,0,2,highOnly);
        const double second100=energy(mode,1000,1,1,0,2,highOnly);
        assert(second0<1e-8 && second50>0 && second100>second50);
        assert(std::abs(second50/second100-std::pow(.5,.65))<.005);
        const double toneLeft=20*std::log10(energy(mode,8000,1,0,-1,1,highOnly)/energy(mode,8000,1,0,0,1,highOnly));
        const double toneRight=20*std::log10(energy(mode,500,1,0,1,1,highOnly)/energy(mode,500,1,0,0,1,highOnly));
        assert(toneLeft< -18 && toneRight< -13);
        std::cout<<"CONTROLS_1603 mode="<<mode<<" high_only="<<highOnly<<" send_50_ratio="<<mid/full<<" fb_50_second="<<second50/full<<" fb_100_second="<<second100/full<<" tone_left_db="<<toneLeft<<" tone_right_db="<<toneRight<<std::endl;
    }
    // A coherent hot input can still overload the external Android mix.
    // Quantify native wet peak at -6 dBFS and at near-full input, never
    // imply that the software test measures the Samsung output mixer.
    for(int mode=0;mode<3;++mode)for(float amplitude:{.5f,.95f}){
        Channel c(48000);
        float peak=0;int over=0;
        for(int i=0;i<480000;++i){
            float x=amplitude*std::sin(6.283185307179586*1000*i/48000);
            float y=c.process(x,24000,24000,1,24000,true,mode,1,1,0,false,true,true);
            if(i>=432000){peak=std::max(peak,std::abs(y));if(std::abs(y)>.9f)++over;}
        }
        std::cout<<"HEADROOM_1603 mode="<<mode<<" input_peak="<<amplitude<<" wet_peak="<<peak<<" would_clip="<<over<<std::endl;
        if(amplitude==.5f)assert(peak<.90f && over==0);
    }
    // Coherent high-frequency stress at -6 dBFS, both preferred band masks.
    for(int sr:{44100,48000})for(int mode=0;mode<3;++mode)for(bool highOnly:{false,true}){
        Channel c(sr);
        const int period=sr/2;
        float peak=0;
        for(int i=0;i<sr*10;++i){
            const float x=.5f*std::sin(6.283185307179586*4000*i/sr);
            const float y=c.process(x,period,period,1,period,true,mode,1,1,0,false,!highOnly,true);
            assert(std::isfinite(y));
            peak=std::max(peak,std::abs(y));
        }
        std::cout<<"FEEDBACK_HEADROOM rate="<<sr<<" mode="<<mode<<" high_only="<<highOnly<<" peak="<<peak<<std::endl;
        assert(peak<.90f);
    }
    // Repeated hot/quiet use on one live instance: after old echoes have
    // decayed, the same quiet input must recover its original steady gain.
    // No RST, no app restart and no beat-clock intervention between passes.
    for(int sr:{44100,48000})for(int mode=0;mode<3;++mode)for(bool highOnly:{false,true}){
        Channel c(sr);
        const int period=sr/32;
        auto sample=[&](int i,float amp,float mix,float fb){
            const float x=amp*std::sin(6.283185307179586*3000.0*i/sr);
            return c.process(x,period,period,1,period,true,mode,mix,fb,0,false,!highOnly,true);
        };
        auto quiet=[&](){
            double e=0;
            for(int i=0;i<sr*2;++i){
                const float y=sample(i,.06f,1,1);
                assert(std::isfinite(y));
                if(i>=sr)e+=double(y)*y;
            }
            return std::sqrt(e/sr);
        };
        const double initial=quiet();
        for(int pass=0;pass<3;++pass){
            for(int i=0;i<sr*2;++i)assert(std::isfinite(sample(i,.95f,1,1)));
            const double recovered=quiet();
            assert(initial>0 && std::abs(recovered/initial-1)<.015);
            for(int i=0;i<sr/4;++i)assert(std::isfinite(sample(i,.15f,0,1)));
            const double reopened=quiet();
            assert(std::abs(reopened/initial-1)<.015);
            std::cout<<"RECOVERY rate="<<sr<<" mode="<<mode<<" high_only="<<highOnly<<" pass="<<pass<<" ratio="<<recovered/initial<<" reopened="<<reopened/initial<<std::endl;
        }
    }
    // Long-beat diagnostic: fixed 120 BPM, actual upstream kernels, same live
    // instance throughout. Synthetic repeated transient plus two steady tones.
    // Report protection activity separately from timing handoff activity.
    // Diagnostic only: no production changes or assertion of listening quality.
    for(int beat:{1,2,4,8,16})for(int mode:{0,1,2})for(bool highOnly:{false,true}){
        constexpr int sr=48000;
        const int period=sr*beat/2;
        Channel c(sr);
        struct Stats {double e=0,ratio=0,attack=0;int n=0,limited=0,handoff=0,attacks=0;float peak=0;};
        Stats w[3];
        for(int i=0;i<sr*72;++i){
            const int pos=i%(sr/2);
            const float burst=std::exp(-float(pos)/(sr*.025f));
            const float x=.15f*std::sin(6.283185307179586*731*i/sr)+.12f*std::sin(6.283185307179586*3200*i/sr)+.42f*burst*std::sin(6.283185307179586*5100*i/sr);
            const float y=c.process(x,period,period,1,period,true,mode,1,1,0,false,!highOnly,true);
            assert(std::isfinite(y));
            const int sec=i/sr;
            const int k=sec>=64?2:sec>=32&&sec<40?1:sec>=8&&sec<16?0:-1;
            if(k>=0){
                auto& s=w[k];s.e+=double(y)*y;s.peak=std::max(s.peak,std::abs(y));++s.n;
                s.ratio+=c.diagRequested>1e-6f?c.diagSafe/c.diagRequested:1.f;
                if(c.diagSafe+1e-5f<c.diagRequested)++s.limited;
                if(c.diagHandoff<.999f)++s.handoff;
                if(pos<sr/100){s.attack+=double(y)*y;++s.attacks;}
            }
        }
        for(int k=0;k<3;++k){const auto& s=w[k];
            std::cout<<"LONG_LIVE beat="<<beat<<" mode="<<mode<<" high_only="<<highOnly<<" window="<<k<<" rms="<<std::sqrt(s.e/s.n)<<" attack_rms="<<std::sqrt(s.attack/s.attacks)<<" peak="<<s.peak<<" gain_ratio="<<s.ratio/s.n<<" limited_fraction="<<double(s.limited)/s.n<<" handoff_fraction="<<double(s.handoff)/s.n<<std::endl;
        }
    }
    // Isolate old regenerated history at a brief LEVEL closure, compared
    // with an otherwise identical direct-only history. Both receive exactly
    // the same controls after closure. Fixed clock, no production changes.
    for(int beat:{1,2,4,8,16})for(int mode:{0,1,2}){
        constexpr int sr=48000;
        const int period=sr*beat/2, closed=sr/4;
        Channel accumulated(sr),directOnly(sr);
        auto tick=[&](Channel& c,float x,float mix,float fb){
            return c.process(x,period,period,1,period,true,mode,mix,fb,0,false,true,true);
        };
        for(int i=0;i<period*5;++i){
            const int pos=i%(sr/2);
            const float x=.12f*std::sin(6.283185307179586*731*i/sr)+.18f*std::exp(-float(pos)/(sr*.025f))*std::sin(6.283185307179586*3200*i/sr);
            tick(accumulated,x,1,1);
            tick(directOnly,x,1,0);
        }
        for(int i=0;i<closed;++i){
            tick(accumulated,0,0,1);
            tick(directOnly,0,0,1);
        }
        double residual=0,reference=0;float peak=0;
        for(int i=0;i<period;++i){
            const float a=tick(accumulated,0,1,1),b=tick(directOnly,0,1,1);
            assert(std::isfinite(a)&&std::isfinite(b));
            const float d=a-b;
            residual+=double(d)*d;reference+=double(b)*b;
            peak=std::max(peak,std::abs(d));
        }
        assert(std::sqrt(residual/period)<.002); // stale regenerated history must not dominate reopened direct signal
        std::cout<<"REOPEN_HISTORY beat="<<beat<<" mode="<<mode<<" residual_rms="<<std::sqrt(residual/period)<<" reference_rms="<<std::sqrt(reference/period)<<" residual_peak="<<peak<<std::endl;
    }
    // Keep an explicit independent check of the new calibrated gain targets.
    // Dub retains its previous transfer and maximum, not the open-delay knee.
    assert(frequalizer::beatFeedbackMax(0)==.72f);
    assert(frequalizer::beatFeedbackMax(1)==.87f);
    assert(frequalizer::beatFeedbackMax(2)==.89f);
    assert(std::abs(frequalizer::manualFeedbackMax(0,2.f)-.85f)<1e-6f);
    assert(std::abs(frequalizer::manualFeedbackMax(1,2.f)-.92f)<1e-6f);
    assert(std::abs(frequalizer::manualFeedbackMax(2,2.f)-.93f)<1e-6f);
    for(int i=0;i<=2000;++i){
        float x=i*.001f;
        float y=frequalizer::openDelayRegeneration(x);
        assert(std::isfinite(y)&&y<=.840001f);
        if(x<=.70f)assert(y==x);
        assert(std::abs(frequalizer::openDelayRegeneration(-x)+y)<1e-6f);
    }
    for(bool highOnly:{false,true}){
        const double shortTail=energy(0,1000,1,1,0,4,highOnly)/energy(0,1000,1,1,0,1,highOnly);
        const double longTail=energy(1,1000,1,1,0,4,highOnly)/energy(1,1000,1,1,0,1,highOnly);
        assert(shortTail>.2 && longTail>shortTail*1.35 && longTail<1);
        std::cout<<"SHORT_LONG_VOICING high_only="<<highOnly<<" short_tail="<<shortTail<<" long_tail="<<longTail<<std::endl;
    }
    // Quantify the change against the 1713 one-pole loop response.
    // More attenuation of repeated upper-band content, essentially unchanged
    // low-frequency loop gain. Existing real impulse and band-mask tests below
    // continue checking the native processing path and original tap timing.
    for(int mode=0;mode<3;++mode){
        const double a=frequalizer::loopDampingCoefficient(48000),q=1-a;
        auto magnitude=[&](double hz,double d){
            const double w=6.283185307179586*hz/48000;
            const double den=1-2*q*std::cos(w)+q*q;
            const double re=1-d+d*a*(1-q*std::cos(w))/den;
            const double im=-d*a*q*std::sin(w)/den;
            return std::sqrt(re*re+im*im);
        };
        const double old=mode==0?.14:(mode==1?.22:.10);
        const double now=frequalizer::loopDampingAmount(mode);
        const double low=magnitude(500,now)/magnitude(500,old);
        const double high=magnitude(6500,now)/magnitude(6500,old);
        assert(low>.99 && low<=1.000001 && high<.98 && high>.90);
        std::cout<<"CLEAN_1713 mode="<<mode<<" low_ratio="<<low<<" high_ratio="<<high<<std::endl;
    }
    // Quiet tails retain the full requested gain, without dynamic reduction.
    // Count eight consecutive non-overlapping burst windows for all three FX.
    for(int mode=0;mode<3;++mode)for(bool highOnly:{false,true}){
        const double first=energy(mode,3000,1,1,0,1,highOnly);
        const double eighth=energy(mode,3000,1,1,0,8,highOnly);
        assert(first>0 && eighth>0);
        const double ratio=eighth/first;
        if(mode<2){
            const double a=frequalizer::loopDampingCoefficient(48000),q=1-a,d=frequalizer::loopDampingAmount(mode);
            const double w=6.283185307179586*3000/48000;
            const double den=1-2*q*std::cos(w)+q*q;
            const double re=1-d+d*a*(1-q*std::cos(w))/den;
            const double im=-d*a*q*std::sin(w)/den;
            const double expected=std::pow((mode==0?.72:.87)*std::sqrt(re*re+im*im),7);
            assert(std::abs(ratio-expected)<.008);
        }
        std::cout<<"LONG_TAIL mode="<<mode<<" high_only="<<highOnly<<" eighth_ratio="<<ratio<<std::endl;
    }
    // At 250 ms the manual and BEAT loop gains/return gains are equal.
    // Compare their actual second-repeat energy at low and high frequencies;
    // preserve first-repeat energy, and keep low-frequency decay essentially intact.
    for(int mode=0;mode<3;++mode){
        auto tailEnergy=[&](float hz,bool manual,int repeat){
            constexpr int sr=48000,period=12000,burst=2048;
            Channel c(sr);
            auto run=[&](float x){return c.process(x,period,period,1,period,true,mode,1,1,0,true,true,true,manual?10:4);};
            for(int i=0;i<sr;++i)run(0);
            double sum=0;
            for(int i=0;i<repeat*period+burst+512;++i){
                const float x=i<burst?float(.15*std::sin(6.283185307179586*hz*i/sr)*std::pow(std::sin(3.141592653589793*i/burst),2)):0.f;
                const float y=run(x);
                assert(std::isfinite(y));
                if(i>=repeat*period)sum+=double(y)*y;
            }
            return std::sqrt(sum);
        };
        const double first=tailEnergy(3000,true,1)/tailEnergy(3000,false,1);
        const double low=tailEnergy(500,true,2)/tailEnergy(500,false,2);
        const double high=tailEnergy(6500,true,2)/tailEnergy(6500,false,2);
        assert(std::abs(first-1)<.002);
        assert(low>.98 && low<1.005);
        assert(high<.98 && high>.85);
        std::cout<<"MANUAL_CLEAN mode="<<mode<<" first_ratio="<<first<<" low_ratio="<<low<<" high_ratio="<<high<<std::endl;
    }
    // Manual balance on the actual native channel at three periods.
    // Beat path retains its exact original impulse timing tests below.
    for(int mode=0;mode<3;++mode){
        float first[3]={},second[3]={};
        const int manualPeriods[]={960,12000,72000};
        for(int j=0;j<3;++j){
            const int period=manualPeriods[j];
            Channel c(48000);
            auto run=[&](float x){return c.process(x,period,period,1,period,true,mode,1,1,0,true,true,true,10);};
            for(int i=0;i<48000;++i)run(0);
            for(int i=0;i<2*period+128;++i){
                float y=run(i==0?.25f:0.f);
                assert(std::isfinite(y));
                if(i<period)assert(std::abs(y)<1e-6f);
                if(i>=period&&i<period+128)first[j]=std::max(first[j],std::abs(y));
                if(i>=2*period&&i<2*period+128)second[j]=std::max(second[j],std::abs(y));
            }
        }
        assert(first[0]<first[1] && first[1]<first[2]);
        assert(second[0]<second[1] && second[1]<second[2]);
        assert(second[2]<first[2]);
        std::cout<<"MANUAL_BALANCE mode="<<mode<<" short="<<second[0]<<" mid="<<second[1]<<" slow="<<second[2]<<std::endl;
    }
    const int periods[]={1500,3000,6000,12000,18000,24000,48000,96000,192000,384000};
    for(int mode=0;mode<3;++mode){
        Channel channel(48000);
        for(int period:periods){
            channel.clear();
            auto run=[&](float x,float fb){return channel.process(x,period,period,1,period,true,mode,1,fb,0,true,true,true);};
            for(int i=0;i<48000;++i)run(0,1);
            int first=-1;float firstAmp=0,second=0,third=0,maxTail=0;
            for(int i=0;i<=3*period+64;++i){
                float y=run(i==0?.5f:0.f,1);
                assert(std::isfinite(y));
                if(first<0&&std::abs(y)>1e-5)first=i;
                if(i==period)firstAmp=y;
                if(i==2*period)second=y;
                if(i==3*period)third=y;
                if(i>=2*period)maxTail=std::max(maxTail,std::abs(y));
            }
            std::cout<<"LABSOUND mode="<<mode<<" period="<<period<<" first="<<first<<" amplitude="<<firstAmp<<" second="<<second<<" third="<<third<<" tail="<<maxTail<<std::endl;
            assert(first==period);
            assert(std::abs(firstAmp-.24f)<.002f);
            assert(maxTail>.001f);
            if(mode<2){
                const float expected=(mode==0?.72f:.87f)*(1-frequalizer::loopDampingAmount(mode)*(1-frequalizer::loopDampingCoefficient(48000)));
                assert(std::abs(second/firstAmp-expected)<.003f);
                assert(std::abs(third/firstAmp-expected*expected)<.004f);
            }
        }
    }
}
#else
#include <jni.h>
#include <new>
using frequalizer::Stereo;
extern "C" JNIEXPORT jlong JNICALL Java_com_example_rotaryisolator_LabSoundNative_create(JNIEnv* env,jobject,jint rate){
    try{return reinterpret_cast<jlong>(new Stereo(rate));}
    catch(...){env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),"LabSound allocation failed");return 0;}
}
extern "C" JNIEXPORT void JNICALL Java_com_example_rotaryisolator_LabSoundNative_destroy(JNIEnv*,jobject,jlong handle){delete reinterpret_cast<Stereo*>(handle);}
extern "C" JNIEXPORT void JNICALL Java_com_example_rotaryisolator_LabSoundNative_render(JNIEnv* env,jobject,jlong handle,jshortArray input,jshortArray output,jint n,jfloatArray oldAge,jfloatArray newAge,jfloatArray blend,jfloatArray feedbackAge,jboolean enabled,jint mode,jint mix,jint fb,jint tone,jboolean low,jboolean mid,jboolean high,jboolean reset,jint division){
    auto* state=reinterpret_cast<Stereo*>(handle);
    if(!state||n<0||env->GetArrayLength(input)<2*n||env->GetArrayLength(output)<2*n||env->GetArrayLength(oldAge)<n||env->GetArrayLength(newAge)<n||env->GetArrayLength(blend)<n||env->GetArrayLength(feedbackAge)<n)return;
    jshort* in=env->GetShortArrayElements(input,nullptr);jshort* out=env->GetShortArrayElements(output,nullptr);
    jfloat* a=env->GetFloatArrayElements(oldAge,nullptr);jfloat* b=env->GetFloatArrayElements(newAge,nullptr);jfloat* c=env->GetFloatArrayElements(blend,nullptr);jfloat* d=env->GetFloatArrayElements(feedbackAge,nullptr);
    if(in&&out&&a&&b&&c&&d){
        if(reset)state->reset();
        state->process(in,out,n,a,b,c,d,enabled,mode,mix,fb,tone,low,mid,high,division);
    }
    if(in)env->ReleaseShortArrayElements(input,in,JNI_ABORT);if(out)env->ReleaseShortArrayElements(output,out,0);
    if(a)env->ReleaseFloatArrayElements(oldAge,a,JNI_ABORT);if(b)env->ReleaseFloatArrayElements(newAge,b,JNI_ABORT);if(c)env->ReleaseFloatArrayElements(blend,c,JNI_ABORT);if(d)env->ReleaseFloatArrayElements(feedbackAge,d,JNI_ABORT);
}
#endif
