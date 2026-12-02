package com.example.rotaryisolator;

public final class CausalBeatTest {
    private static int checks;
    private static void close(double got,double want,String label) {
        checks++;
        if(Math.abs(got-want)>0.00001)throw new AssertionError(label+" got="+got+" expected="+want);
    }
    private static void check(boolean ok,String label) {
        checks++;
        if(!ok)throw new AssertionError(label);
    }
    public static void main(String[] args) {
        FxPhaseTrim t=new FxPhaseTrim();
        double[] f={1.0/16,1.0/8,1.0/4,1.0/2,3.0/4,1,2,4,8,16};
        for(double bpm:new double[]{60,90,120,125,126.9,127,128,140,160,180}) {
            for(double latency:new double[]{0,5,50,150,290,400,800,1250,2000}) {
                for(int i=0;i<10;i++) {
                    double p=60000/bpm*f[i];
                    double off=t.playbackOffsetMs(i,false,-latency,p);
                    if(i<5)close(off,FxPhaseTrim.wrap(-latency,p),"unchanged short");
                    else {
                        check(p+off>=1-1e-8,"causality");
                        close(Math.IEEEremainder(latency+p+off,p),0,"grid");
                        if(p-latency>=1)close(off,-latency,"no unnecessary extra cycle");
                        else check(p+off<p+1+1e-8,"earliest feasible later cycle");
                    }
                    close(t.playbackOffsetMs(i,true,-latency,222),FxPhaseTrim.wrap(-latency,222),"TIME unchanged");
                }
            }
        }
        double p=60000/127.0;
        close(p+t.playbackOffsetMs(5,false,-290,p),p-290,"one beat");
        close(2*p+t.playbackOffsetMs(6,false,-290,2*p),2*p-290,"two beats");
        t.nudgeAbsolute(5,false,-290,4);
        close(t.playbackOffsetMs(5,false,-290,p),-286,"shared trim");
        t.toggleHold(5);
        t.nudgeAbsolute(6,false,-290,2);
        close(t.playbackOffsetMs(5,false,-290,p),-286,"hold");
        close(t.playbackOffsetMs(6,false,-290,2*p),-284,"common");
        t.reset();
        close(t.playbackOffsetMs(5,false,-290,p),-290,"reset");
        System.out.println("PASS: "+checks+" causal beat timing assertions");
    }
}
