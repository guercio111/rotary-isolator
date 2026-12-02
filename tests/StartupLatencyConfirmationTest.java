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
        no(c.observe(83,3000,true,false,60),"gap restarts confirmation");
        for(int i=1;i<6;i++)no(c.observe(83,3000+i*200,true,false,60),"gap new window");
        check(c.observe(83,4200,true,false,60)==83,"fresh window after gap");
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
        System.out.println("PASS: "+checks+" one-shot startup transport confirmation checks");
    }
}
