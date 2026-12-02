package com.example.rotaryisolator;

public final class FxPhaseTrimTest {
    private static int checks;
    private static void check(boolean ok,String label) {
        checks++;
        if(!ok) throw new AssertionError(label);
    }
    private static void close(double a,double b,String label) {
        check(Math.abs(a-b)<0.00001,label+" got "+a+" expected "+b);
    }
    private static double[] periods(int bpm) {
        double[] p={1.0/16,1.0/8,1.0/4,1.0/2,3.0/4,1,2,4,8,16};
        for(int i=0;i<10;i++) p[i]*=60000.0/bpm;
        return p;
    }
    public static void main(String[] args) {
        int[] bpms={60,90,120,125,128,140,160,180};
        for(int bpm:bpms) {
            double[] p=periods(bpm);
            for(int source=0;source<10;source++) {
                FxPhaseTrim t=new FxPhaseTrim();
                double auto=-78.25;
                double before=t.offsetMs(source,false,auto,p[source]);
                // A correction of 1 ms must propagate as 1 ms, not as the same
                // fraction of each division. Choose direction away from an edge.
                double step=before>=0?-1:1;
                t.adjust(source,false,auto,p[source],step);
                close(t.commonMs(),step,"absolute correction");
                for(int target=0;target<10;target++)
                    close(t.offsetMs(target,false,auto,p[target]),
                        FxPhaseTrim.wrap(auto+step,p[target]),"cross division");
                close(t.offsetMs(source,true,auto,222),FxPhaseTrim.wrap(auto+step,222),"TIME");
                t.toggleHold(3);
                double hold=t.offsetMs(3,false,auto,p[3]);
                t.adjust(5,false,auto,p[5],3);
                close(t.offsetMs(3,false,auto,p[3]),hold,"HOLD preserved");
                double common=t.commonMs();
                t.adjust(3,false,auto,p[3],hold>=0?-1:1);
                close(t.commonMs(),common,"held correction independent");
                t.toggleHold(3);
                close(t.offsetMs(3,false,auto,p[3]),FxPhaseTrim.wrap(auto+common,p[3]),"HOLD release");
                t.reset();
                close(t.commonMs(),0,"RST");
                check(!t.isHeld(3),"RST clears hold");
            }
        }
        FxPhaseTrim t=new FxPhaseTrim();
        t.adjust(0,false,0,31.25,100);
        check(t.offsetMs(0,false,0,31.25)>15.62,"positive edge");
        t.adjust(0,false,0,31.25,1);
        check(t.offsetMs(0,false,0,31.25)>15.62,"no edge jump");
        t.reset();
        t.adjust(0,false,0,31.25,-100);
        check(t.offsetMs(0,false,0,31.25)<-15.62,"negative edge");
        t.adjust(0,false,0,31.25,-1);
        check(t.offsetMs(0,false,0,31.25)<-15.62,"no negative edge jump");
        t.reset();
        double marker=FxPhaseTrim.wrap(-78.25,500);
        t.adjust(5,false,-78.25,500,10);
        close(FxPhaseTrim.wrap(-78.25,500),marker,"marker independent");
        t.align(5,false,-78.25,500,marker);
        close(t.offsetMs(5,false,-78.25,500),marker,"ALIGN");
        System.out.println("PASS: "+checks+" checks (shared milliseconds, all division pairs, TIME, HOLD, RST, rail edges, fixed marker)");
    }
}
