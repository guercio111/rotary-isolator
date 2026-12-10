package com.example.rotaryisolator;
public final class StartupLatencyConfirmationTest {
    private static int checks;
    private static void check(boolean ok,String msg){checks++;if(!ok)throw new AssertionError(msg);}
    private static void no(double n,String msg){check(Double.isNaN(n),msg);}
    private static double stable(StartupLatencyConfirmation c,long start,double ms,double old) {
        double got=Double.NaN;
        for(int i=0;i<7;i++){
            got=c.observe(ms+(i%3)*0.1,start+i*200,true,false,old);
            if(i<6)no(got,"no premature correction");
        }
        return got;
    }
    public static void main(String[] args) {
        StartupLatencyConfirmation c=new StartupLatencyConfirmation();
        for(int i=0;i<20;i++)no(c.observe(60,i*200,false,false,60),"ignore before beat acquisition");
        double r=stable(c,5000,83,60);
        check(Math.abs(r-83.1)<0.001,"correct settled transport");
        for(int i=0;i<30;i++)no(c.observe(100,6500+i*200,true,false,83),"one-shot only");
        c.reset();
        no(stable(c,0,60.5,60),"ignore tiny changes");
        no(stable(c,1500,100,60),"no second adjustment");
        c.reset();
        for(int i=0;i<3;i++)no(c.observe(83,i*200,true,false,60),"partial acquisition");
        no(c.observe(83,600,true,true,60),"manual/LOCK ownership");
        no(stable(c,800,83,60),"ownership remains frozen");
        c.reset();
        for(int i=0;i<21;i++)no(c.observe(i%2==0?60:100,i*200,true,false,60),"reject unstable startup");
        no(stable(c,4400,83,60),"timeout leaves early estimate unchanged");
        c.reset();
        for(int i=0;i<6;i++)no(c.observe(60,i*200,true,false,60),"old window");
        no(c.observe(83,2600,true,false,60),"gap restarts confirmation");
        for(int i=1;i<6;i++)no(c.observe(83,2600+i*200,true,false,60),"gap new window");
        check(c.observe(83,3800,true,false,60)==83,"fresh window after gap");
        c.reset();
        no(c.observe(80,0,true,false,60),"begin");
        for(int i=0;i<8;i++)no(c.observe(80,20*i,true,false,60),"repeated rapid polls");
        c.reset();
        for(double bpm:new double[]{90,120,127,150,180}) {
            double p=60000/bpm;
            FxPhaseTrim trim=new FxPhaseTrim();
            for(int i=0;i<10;i++) {
                double period=p*new double[]{1.0/16,1.0/8,1.0/4,1.0/2,3.0/4,1,2,4,8,16}[i];
                double correction=trim.playbackOffsetMs(i,false,-83.1,period);
                check(Math.abs(Math.IEEEremainder(83.1+correction,period))<1e-8,"shared correction "+i);
            }
        }
        StartupLatencyConfirmation.Tracking tracking=new StartupLatencyConfirmation.Tracking();
        double applied=78.25;
        long time=0;
        for(int window=0;window<5;window++) {
            for(int i=0;i<7;i++,time+=200) {
                double next=tracking.observe(85.25+(i%3)*.1,time,applied);
                if(i<6)no(next,"no premature runtime correction");
                else if(Double.isFinite(next)) {
                    check(Math.abs(next-applied)<=2.00001,"bounded drift step");
                    applied=next;
                }
            }
        }
        check(Math.abs(applied-85.35)<.75,"converges on sustained transport shift");
        for(int i=0;i<35;i++,time+=200)
            no(tracking.observe(i%2==0?80:92,time,applied),"reject unstable runtime timestamps");
        tracking.reset();
        for(int i=0;i<6;i++,time+=200)no(tracking.observe(70,time,applied),"partial plateau");
        no(tracking.observe(Double.NaN,time,applied),"invalid timestamp clears window");
        time+=200;
        for(int i=0;i<6;i++,time+=200)no(tracking.observe(70,time,applied),"fresh plateau");
        double next=tracking.observe(70,time,applied);
        check(Math.abs(next-(applied-2))<.00001,"negative drift correction");
        // Production wiring applies only the measured transport delta, preserving
        // the independent flip and DJ's absolute manual trim relative to transport.
        FxPhaseTrim preserved=new FxPhaseTrim();
        preserved.nudgeAbsolute(0,false,-78.25,3.0);
        preserved.toggleFlip(0);
        for(int div=0;div<10;div++) {
            double period=500*new double[]{1.0/16,1.0/8,1.0/4,1.0/2,3.0/4,1,2,4,8,16}[div];
            double before=preserved.playbackOffsetMs(div,false,-78.25,period);
            double after=preserved.playbackOffsetMs(div,false,-85.25,period);
            check(Math.abs(FxPhaseTrim.wrap(after+7-before,period))<.00001,"relative phase preserved "+div);
        }
        check(preserved.isFlipped(0) && preserved.commonMs()==3.0,"DJ ownership preserved");
        System.out.println("PASS: bounded runtime phase tracking, jitter rejection, convergence, flip and manual trim preservation");
        System.out.println("PASS: "+checks+" one-shot startup transport confirmation checks");
    }
}
