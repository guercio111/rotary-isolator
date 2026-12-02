package com.example.rotaryisolator;
import java.lang.reflect.Field;

public final class LegacyAcquisitionTest {
    private static int checks;
    private static void check(boolean ok,String label) {
        checks++;
        if(!ok)throw new AssertionError(label);
    }
    private static Field f(String name) throws Exception {
        Field f=BeatEngine.class.getDeclaredField(name);
        f.setAccessible(true);return f;
    }
    // Exercise the recovered production acquisition algorithm with controlled
    // novelty histories, including half-beat accents. No audio-route claims.
    private static BeatEngine fixture(double bpm,int age,boolean accents) throws Exception {
        BeatEngine e=new BeatEngine();
        float[] novelty=(float[])f("novelty").get(e);
        int count=1200;
        double p=60000/bpm/(256000.0/48000);
        f("ringWrite").setInt(e,count);
        f("ringCount").setInt(e,count);
        f("periodMs").setDouble(e,60000/bpm);
        f("candidateStreak").setInt(e,4);
        f("confidence").setFloat(e,0.31f);
        for(int a=0;a<count;a++) {
            double kick=Math.IEEEremainder(a-age,p);
            double off=Math.IEEEremainder(a-age-p/2,p);
            novelty[count-1-a]=(float)(1.4*Math.exp(-kick*kick/3)
                    +(accents?0.65*Math.exp(-off*off/2):0.0));
        }
        return e;
    }
    private static void near(double got,double want,String label) {
        check(Math.abs(got-want)<1e-6,label+" got="+got+" expected="+want);
    }
    public static void main(String[] args) throws Exception {
        long now=20000;
        double hop=256000.0/48000;
        FxPhaseTrim trim=new FxPhaseTrim();
        for(double bpm:new double[]{60,90,120,126.9,127,128,140,160,180}) {
            double p=60000/bpm;
            int frames=(int)Math.round(p/hop);
            for(int age:new int[]{4,frames/4,frames/2,frames-4}) {
                for(boolean accents:new boolean[]{false,true}) {
                    BeatEngine e=fixture(bpm,age,accents);
                    check(e.isTempoStable(),"early confirmed tempo");
                    check(e.sync(now),"legacy phase acquisition");
                    double error=Math.abs(Math.IEEEremainder(now-e.getPhaseMs()-age*hop,p));
                    check(error<20,"not half beat: "+bpm+" age="+age+" error="+error);
                    near(e.getPeriodMs(),p,"fractional period unchanged");
                    f("confidence").setFloat(e,0.29f);
                    check(!e.isTempoStable(),"reject low confidence");
                    e.reset();
                    check(!e.sync(now),"RST clears acquisition history");
                }
            }
            for(double latency:new double[]{0,52.3,173.5,290,600}) {
                trim.reset();
                for(int i=0;i<10;i++) near(trim.masterReferenceErrorMs(i,false,-latency,latency,0,p),0,"same master reference all divisions");
                trim.nudgeAbsolute(0,false,-latency,7.5);
                for(int i=0;i<10;i++) near(trim.masterReferenceErrorMs(i,false,-latency,latency,0,p),7.5,"same manual correction");
                trim.toggleHold(0);
                trim.nudgeAbsolute(1,false,-latency,2);
                near(trim.masterReferenceErrorMs(0,false,-latency,latency,0,p),7.5,"held reference");
                near(trim.masterReferenceErrorMs(1,false,-latency,latency,0,p),9.5,"shared reference");
            }
        }
        System.out.println("PASS: "+checks+" legacy phase acquisition and one-beat reference checks");
    }
}
