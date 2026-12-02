package com.example.rotaryisolator;

import java.lang.reflect.Field;

public final class BeatEnginePhaseTest {
    private static int checks;
    private static void check(boolean ok,String label) {
        checks++;
        if (!ok) throw new AssertionError(label);
    }
    private static Field field(String name) throws Exception {
        Field f=BeatEngine.class.getDeclaredField(name); f.setAccessible(true); return f;
    }
    private static double distance(double value,double target,double period) {
        return Math.abs(Math.IEEEremainder(value-target,period));
    }
    // Inject deterministic onset histories to isolate production sync() from
    // tempo-estimation errors. Fixture has stronger offbeat broadband attacks.
    private static BeatEngine fixture(double bpm, int kickAge, boolean kick,
                                      boolean singleKick) throws Exception {
        BeatEngine e=new BeatEngine();
        float[] novelty=(float[])field("novelty").get(e);
        float[] bass=(float[])field("kickNovelty").get(e);
        int size=novelty.length, count=1200;
        double period=60000.0/bpm/(256000.0/48000.0);
        field("ringWrite").setInt(e,count);
        field("ringCount").setInt(e,count);
        field("periodMs").setDouble(e,60000.0/bpm);
        for(int age=0;age<count;age++) {
            double kickDistance=distance(age,kickAge,period);
            double offDistance=distance(age,kickAge+period/2,period);
            int i=Math.floorMod(count-1-age,size);
            novelty[i]=(float)(0.65*Math.exp(-kickDistance*kickDistance/2)
                         +1.4*Math.exp(-offDistance*offDistance/2));
            bass[i]=kick && (!singleKick || age<period)
                    ? (float)(3.0*Math.exp(-kickDistance*kickDistance/4)) : 0f;
        }
        return e;
    }
    public static void main(String[] args) throws Exception {
        final long now=20000L;
        double hop=256000.0/48000.0;
        for(int bpm:new int[]{60,90,120,125,127,128,140,160,180}) {
            double period=60000.0/bpm;
            int framePeriod=(int)Math.round(period/hop);
            for(int age:new int[]{3,framePeriod/4,framePeriod/2,framePeriod-3}) {
                BeatEngine e=fixture(bpm,age,true,false);
                check(e.sync(now),"kick sync");
                double observed=now-e.getPhaseMs()-11;
                check(distance(observed,age*hop,period)<16.0,"reject half-beat "+bpm+" age="+age+" actual="+observed);
                check(Math.abs(e.getPeriodMs()-period)<1e-8,"tempo untouched");
                BeatEngine noKick=fixture(bpm,age,false,false);
                check(noKick.sync(now),"fallback without bass");
                check(distance(now-noKick.getPhaseMs()-11,age*hop+period/2,period)<16.0,"broadband fallback");
                BeatEngine lone=fixture(bpm,age,true,true);
                check(lone.sync(now),"isolated bass transient");
                check(distance(now-lone.getPhaseMs()-11,age*hop+period/2,period)<16.0,"single transient cannot override");
                e.reset();
                check(!e.sync(now),"reset phase history");
            }
        }
        System.out.println("PASS: "+checks+" checks (kick vs offbeat, fallback, isolated transient, tempo unchanged, reset)");
    }
}
