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
        // Production UI uses an absolute rail, not the old cyclic jog API.
        for(double auto:new double[]{0,-78.25,-320,-1250}) {
            for(int bpm:new int[]{60,90,120,125,127,128,140,160,180}) {
                double[] p=periods(bpm);
                for(int source=0;source<10;source++) {
                    FxPhaseTrim rail=new FxPhaseTrim();
                    int initialMarker=FxPhaseTrim.railProgress(auto,auto);
                    rail.nudgeAbsolute(source,false,auto,2);
                    rail.nudgeAbsolute(source,false,auto,2);
                    close(rail.commonMs(),4,"fixed nudge");
                    int hand=FxPhaseTrim.railProgress(auto+4,auto);
                    check(hand!=initialMarker,"thumb advances independently");
                    for(int target=0;target<10;target++) {
                        close(rail.absoluteMs(target,false,auto),auto+4,"same rail coordinate");
                        check(FxPhaseTrim.railProgress(rail.absoluteMs(target,false,auto),auto)==hand,"same thumb pixel");
                        close(rail.offsetMs(target,false,auto,p[target]),FxPhaseTrim.wrap(auto+4,p[target]),"DSP projection");
                    }
                    close(rail.absoluteMs(source,true,auto),auto+4,"TIME shares rail");
                    check(FxPhaseTrim.railProgress(auto,auto)==initialMarker,"unchanged marker");
                    rail.toggleHold(3);
                    rail.nudgeAbsolute(5,false,auto,2);
                    close(rail.absoluteMs(3,false,auto),auto+4,"held absolute");
                    rail.setAbsolute(3,false,auto,auto+12);
                    close(rail.absoluteMs(3,false,auto),auto+12,"held drag");
                    close(rail.commonMs(),6,"hold independent");
                    rail.toggleHold(3);
                    close(rail.absoluteMs(3,false,auto),auto+6,"release rejoins");
                    rail.setAbsolute(source,false,auto,auto);
                    close(rail.commonMs(),0,"ALIGN absolute");
                    rail.setAbsolute(source,false,auto,1e9);
                    close(rail.absoluteMs(source,false,auto),FxPhaseTrim.railHalfRange(auto),"end stop");
                    rail.nudgeAbsolute(source,false,auto,2);
                    close(rail.absoluteMs(source,false,auto),FxPhaseTrim.railHalfRange(auto),"no edge jump");
                    rail.reset();
                    close(rail.commonMs(),0,"reset rail");
                }
            }
            for(int pos=0;pos<=FxPhaseTrim.RAIL_MAX;pos+=100)
                check(FxPhaseTrim.railProgress(FxPhaseTrim.railPositionMs(pos,auto),auto)==pos,"rail roundtrip");
        }
        // Default must remain aligned to measured latency modulo the selected cycle.
        // Flip is a reversible independent half-cycle playback offset, not a BPM trim.
        for(int bpm:bpms) for(double auto:new double[]{0,-15.625,-78.25,-320,-1250}) {
            double[] p=periods(bpm);
            for(int source=0;source<10;source++) {
                FxPhaseTrim f=new FxPhaseTrim();
                double[] before=new double[10];
                for(int target=0;target<10;target++) {
                    before[target]=f.playbackOffsetMs(target,false,auto,p[target]);
                    close(FxPhaseTrim.wrap(-auto+before[target],p[target]),0,"default latency aligned modulo cycle");
                    check(!f.isFlipped(target),"default no flip");
                }
                f.toggleFlip(source);
                check(f.isFlipped(source),"flip active");
                for(int target=0;target<10;target++) {
                    double now=f.playbackOffsetMs(target,false,auto,p[target]);
                    if(target==source)
                        close(Math.abs(FxPhaseTrim.wrap(now-before[target],p[target])),p[target]*.5,"half-cycle correction");
                    else close(now,before[target],"other divisions exact");
                }
                close(f.playbackOffsetMs(source,true,auto,231),FxPhaseTrim.wrap(auto,231),"manual untouched");
                close(f.commonMs(),0,"common trim untouched");
                f.toggleHold(source);
                check(f.isFlipped(source),"HOLD independent");
                f.toggleFlip(source);
                close(f.playbackOffsetMs(source,false,auto,p[source]),before[source],"second click restores exactly");
                f.toggleFlip(source);
                f.clearFlip(source);
                close(f.playbackOffsetMs(source,false,auto,p[source]),before[source],"ALIGN clears selected flip");
                f.toggleFlip(source);
                f.reset();
                for(int target=0;target<10;target++)check(!f.isFlipped(target),"RST clears all flips");
            }
        }
        System.out.println("PASS: independent phase flip, reversible, default latency alignment and unchanged other divisions");
        System.out.println("PASS: "+checks+" checks (absolute rail, all division pairs, TIME, HOLD, RST, rail edges, fixed marker)");
    }
}
