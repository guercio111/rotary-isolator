#include <algorithm>
#include <cmath>
#include <cstdint>
#include "internal/DelayDSPKernel.h"
#include "internal/Biquad.h"
namespace frequalizer {
inline float clamp(float x,float lo,float hi){return std::max(lo,std::min(x,hi));}
// Real upstream kernels: separate audible reads and an unshifted feedback read.
class Channel {
    const float rate;
    lab::AudioContext ctx;
    lab::ContextRenderLock lock;
    lab::DelayDSPKernel oldTap,newTap,feedbackTap;
    lab::Biquad lowBand,highBand,dubFilter,toneLow,toneHigh;
    float previous=0,wet=0,regen=0,modeDub=0,l=1,m=1,h=1,toneDb=0;
    float alpha,bandAlpha;
    int tail=0,fadeLength,coeffFrames=0;
    bool started=false;
    static float tick(lab::Biquad& filter,float x){float y=0;filter.process(&x,&y,1);return y;}
    float tap(lab::DelayDSPKernel& kernel,float x,float age){
        kernel.setExternalDelayFrames(clamp(age,1.f,34.f*rate-2.f));
        float y=0;kernel.process(lock,&x,&y,1);return y;
    }
public:
    explicit Channel(float sr):rate(sr),ctx(sr),lock(&ctx),oldTap(34.0,sr),newTap(34.0,sr),feedbackTap(34.0,sr){
        alpha=1-std::exp(-1.f/(sr*.015f));bandAlpha=1-std::exp(-1.f/(sr*.006f));fadeLength=std::max(1,int(sr*.008f));
        lowBand.setLowpassParams(250.0/(sr*.5),0);
        highBand.setHighpassParams(2500.0/(sr*.5),0);
        dubFilter.setLowpassParams(3200.0/(sr*.5),0);
        toneLow.setLowShelfParams(1000.0/(sr*.5),0);toneHigh.setHighShelfParams(3500.0/(sr*.5),0);
    }
    void clear(){
        oldTap.reset();newTap.reset();feedbackTap.reset();
        lowBand.reset();highBand.reset();dubFilter.reset();toneLow.reset();toneHigh.reset();
        previous=wet=regen=modeDub=toneDb=0;l=m=h=1;tail=coeffFrames=0;started=false;
    }
    void reset(){if(started && !tail)tail=fadeLength;}
    float process(float x,float oldAge,float newAge,float blend,float feedbackAge,bool enabled,int mode,float mix,float fb,float tone,bool lo,bool mi,bool hi){
        if(!started&&!enabled)return 0;
        if(!started){started=true;modeDub=mode==2?1.f:0.f;}
        if(!enabled&&!tail)reset();
        // 1601: distinguish decay profiles while retaining the clean 1600 path.
        // SHORT has a restrained second repeat, LONG has a transparent sustained
        // tail, DUB retains its existing filtered loop with more persistence.
        const float target=(mode==0?.12f:(mode==1?.55f:.56f))*fb;
        regen+=(target-regen)*alpha;modeDub+=((mode==2?1.f:0.f)-modeDub)*alpha;wet+=(mix-wet)*alpha;
        l+=((lo?1.f:0.f)-l)*bandAlpha;m+=((mi?1.f:0.f)-m)*bandAlpha;h+=((hi?1.f:0.f)-h)*bandAlpha;
        const float bass=tick(lowBand,x),treble=tick(highBand,x),middle=x-bass-treble;
        const float send=bass*l+middle*m+treble*h;
        const float filtered=tick(dubFilter,previous);
        const float feedback=previous+(filtered-previous)*modeDub;
        const float injection=(enabled&&!tail)?(.40f*send+regen*feedback):0.f;
        const float a=tap(oldTap,injection,oldAge);
        const float b=tap(newTap,injection,newAge);
        previous=tap(feedbackTap,injection,std::max(1.f,feedbackAge-1.f));
        const float delayed=a+(b-a)*clamp(blend,0,1);
        toneDb+=(tone-toneDb)*alpha;
        if((coeffFrames++ & 31)==0){
            toneLow.setLowShelfParams(1000.0/(rate*.5),-15.f*std::max(0.f,toneDb));
            toneHigh.setHighShelfParams(3500.0/(rate*.5),15.f*std::min(0.f,toneDb));
        }
        const float colored=tick(toneHigh,tick(toneLow,delayed));
        const float fade=tail?float(tail)/fadeLength:1.f;
        const float y=colored*wet*fade;
        if(tail && --tail==0)clear();
        return std::isfinite(y)?y:0.f;
    }
};
class Stereo {
    Channel left,right;
public:
    explicit Stereo(float sr):left(sr),right(sr){}
    void reset(){left.reset();right.reset();}
    void process(const int16_t* in,int16_t* out,int n,const float* oldAge,const float* newAge,const float* blend,const float* feedbackAge,bool enabled,int mode,int mix,int feedback,int tone,bool lo,bool mi,bool hi){
        const float m=clamp(mix/100.f,0,1),fb=clamp(feedback/90.f,0,1),t=clamp((tone-50)/50.f,-1,1);
        for(int i=0;i<n;++i){
            const float a=left.process(in[2*i]/32768.f,oldAge[i],newAge[i],blend[i],feedbackAge[i],enabled,mode,m,fb,t,lo,mi,hi);
            const float b=right.process(in[2*i+1]/32768.f,oldAge[i],newAge[i],blend[i],feedbackAge[i],enabled,mode,m,fb,t,lo,mi,hi);
            out[2*i]=int16_t(clamp(out[2*i]/32768.f+a,-.90f,.90f)*32767.f);
            out[2*i+1]=int16_t(clamp(out[2*i+1]/32768.f+b,-.90f,.90f)*32767.f);
        }
    }
};
}
#ifdef LABSOUND_HOST_TEST
#include <cassert>
#include <iostream>
int main(){
    using frequalizer::Channel;
    // At feedback zero the three modes must still have the same direct repeat.
    // Quantify the second repeat spectrum using a windowed sine burst.
    auto repeatRms=[](int mode,float hz,float fb,int repeat){
        Channel c(48000);
        constexpr int period=24000, burst=4096;
        auto run=[&](float x){return c.process(x,period,period,1,period,true,mode,1,fb,0,true,true,true);};
        for(int i=0;i<48000;++i)run(0);
        double e=0;
        for(int i=0;i<(repeat+1)*period;++i){
            const float x=i<burst?float(.20*std::sin(6.283185307179586*hz*i/48000)*std::pow(std::sin(3.141592653589793*i/burst),2)):0;
            const float y=run(x);
            if(i>=repeat*period&&i<repeat*period+burst+256)e+=y*y;
        }
        return std::sqrt(e/(burst+256));
    };
    for(int mode=0;mode<3;++mode){
        const double a=repeatRms(mode,1000,0,1);
        const double b=repeatRms(mode,1000,1,1);
        assert(a>0 && std::abs(b/a-1)<.001);
        assert(repeatRms(mode,1000,0,2)<1e-8);
        const double lo=repeatRms(mode,500,1,2)/repeatRms(mode,500,1,1);
        const double hi=repeatRms(mode,8000,1,2)/repeatRms(mode,8000,1,1);
        std::cout<<"VOICING mode="<<mode<<" repeat_low="<<lo<<" repeat_high="<<hi<<std::endl;
        if(mode==0)assert(std::abs(lo-.12)<.003 && std::abs(hi-.12)<.003);
        if(mode==1)assert(std::abs(lo-.55)<.003 && std::abs(hi-.55)<.003);
        if(mode==2)assert(lo>.45 && hi<lo*.35);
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
            assert(std::abs(firstAmp-.2f)<.002f);
            assert(maxTail>.001f);
            if(mode<2)assert(std::abs(second/firstAmp-(mode==0?.12f:.55f))<.003f);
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
extern "C" JNIEXPORT void JNICALL Java_com_example_rotaryisolator_LabSoundNative_render(JNIEnv* env,jobject,jlong handle,jshortArray input,jshortArray output,jint n,jfloatArray oldAge,jfloatArray newAge,jfloatArray blend,jfloatArray feedbackAge,jboolean enabled,jint mode,jint mix,jint fb,jint tone,jboolean low,jboolean mid,jboolean high,jboolean reset){
    auto* state=reinterpret_cast<Stereo*>(handle);
    if(!state||n<0||env->GetArrayLength(input)<2*n||env->GetArrayLength(output)<2*n||env->GetArrayLength(oldAge)<n||env->GetArrayLength(newAge)<n||env->GetArrayLength(blend)<n||env->GetArrayLength(feedbackAge)<n)return;
    jshort* in=env->GetShortArrayElements(input,nullptr);jshort* out=env->GetShortArrayElements(output,nullptr);
    jfloat* a=env->GetFloatArrayElements(oldAge,nullptr);jfloat* b=env->GetFloatArrayElements(newAge,nullptr);jfloat* c=env->GetFloatArrayElements(blend,nullptr);jfloat* d=env->GetFloatArrayElements(feedbackAge,nullptr);
    if(in&&out&&a&&b&&c&&d){
        if(reset)state->reset();
        state->process(in,out,n,a,b,c,d,enabled,mode,mix,fb,tone,low,mid,high);
    }
    if(in)env->ReleaseShortArrayElements(input,in,JNI_ABORT);if(out)env->ReleaseShortArrayElements(output,out,0);
    if(a)env->ReleaseFloatArrayElements(oldAge,a,JNI_ABORT);if(b)env->ReleaseFloatArrayElements(newAge,b,JNI_ABORT);if(c)env->ReleaseFloatArrayElements(blend,c,JNI_ABORT);if(d)env->ReleaseFloatArrayElements(feedbackAge,d,JNI_ABORT);
}
#endif
