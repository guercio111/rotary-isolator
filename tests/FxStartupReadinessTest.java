package com.example.rotaryisolator;

public final class FxStartupReadinessTest {
    public static void main(String[] args) {
        int checks=0;
        for(int mask=0;mask<16;mask++) {
            boolean auto=(mask&1)!=0, manual=(mask&2)!=0;
            boolean phase=(mask&4)!=0, latency=(mask&8)!=0;
            boolean expected= !auto || manual || (phase && latency);
            for(int mix:new int[]{0,1,25,60,100}) {
                int got=FxStartupReadiness.audibleMix(mix,auto,manual,phase,latency);
                if(got!=(expected?mix:0)) throw new AssertionError("startup state "+mask);
                checks++;
            }
        }
        // Two independent acquisition orders must produce no premature wet output.
        for(boolean phaseFirst:new boolean[]{true,false}) {
            if(FxStartupReadiness.audibleMix(80,true,false,false,false)!=0) throw new AssertionError("initial");
            if(FxStartupReadiness.audibleMix(80,true,false,phaseFirst,!phaseFirst)!=0) throw new AssertionError("partial");
            if(FxStartupReadiness.audibleMix(80,true,false,true,true)!=80) throw new AssertionError("ready");
            if(FxStartupReadiness.audibleMix(80,true,false,false,false)!=0) throw new AssertionError("reset");
            checks+=4;
        }
        System.out.println("PASS: "+checks+" AUTO startup readiness checks");
    }
}
