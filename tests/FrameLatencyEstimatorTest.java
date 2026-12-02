package com.example.rotaryisolator;

public final class FrameLatencyEstimatorTest {
    private static int checks;
    private static void check(boolean ok, String label) {
        checks++;
        if (!ok) throw new AssertionError(label);
    }
    private static long ns(long frames) { return Math.round(frames * (1e9 / 48000.0)); }
    private static double sample(FrameLatencyEstimator e, long frame, long gap, double delay) {
        long input = 10_000_000_000L + ns(frame);
        long output = 10_000_000_000L + ns(frame-gap) + Math.round(delay*1e6);
        long written = frame + 1024;
        return e.observe(frame, input, (frame-gap)&0xffffffffL, output,
                written, written, Math.max(input,output)+10_000_000L);
    }
    public static void main(String[] args) {
        FrameLatencyEstimator e = new FrameLatencyEstimator(48000);
        for (int i=0;i<5;i++) {
            double raw = sample(e, 24000L+i*8192L, 1024+i*512L, 78.25);
            check(Math.abs(raw-78.25)<0.00001,"matching ordinal "+i);
            if(i<4) check(Double.isNaN(e.estimateMs()),"no early lock "+i);
        }
        check(Math.abs(e.estimateMs()-78.25)<0.00001,"initial lock");
        check(Math.abs(sample(e, 72000L, 3000, 98.0)-98.0)<0.00001,"later diagnostic");
        check(Math.abs(e.estimateMs()-78.25)<0.00001,"hold accepted value");
        check(Double.isNaN(sample(e,72000L,3000,98.0)),"duplicate");
        e.reset();
        check(Double.isNaN(e.estimateMs()),"reset");
        for(int i=0;i<7;i++) sample(e,24000L+i*8192L,1024,i==0||i==2?160:81+i*0.1);
        check(Math.abs(e.estimateMs()-81.4)<0.6,"reject outliers");
        e.reset();
        for(int i=0;i<7;i++) sample(e,24000L+i*8192L,1024,30+i*10);
        check(Double.isNaN(e.estimateMs()),"unstable readings do not lock");
        e.reset();
        check(Double.isNaN(e.observe(24000,500_000_000L,23000,550_000_000L,25000,24999,600_000_000L)),"unmatched frame counts");
        check(Double.isNaN(e.observe(24000,500_000_000L,23000,550_000_000L,25000,25000,3_000_000_000L)),"stale timestamps");
        for(int i=0;i<5;i++) {
            double raw=sample(e,(1L<<32)+24000L+i*8192L,1024,42);
            check(Math.abs(raw-42)<0.00001,"counter wrap "+i);
        }
        check(Math.abs(e.estimateMs()-42)<0.00001,"lock after wrap");
        // Verify the exact ten beat fractions against the accepted transport
        // offset. This is arithmetic only, not a DSP or device test.
        double[] fractions={1.0/16,1.0/8,1.0/4,1.0/2,3.0/4,1,2,4,8,16};
        int[] bpms={60,90,120,125,128,140,160,180};
        for(int bpm:bpms) for(double fraction:fractions) {
            double period=60000.0/bpm*fraction;
            double offset=-e.estimateMs()%period;
            if(offset>period/2)offset-=period;
            if(offset<-period/2)offset+=period;
            double remainder=(e.estimateMs()+offset)%period;
            check(Math.min(Math.abs(remainder),Math.abs(period-remainder))<1e-8,"phase arithmetic "+bpm+" "+fraction);
        }
        System.out.println("PASS: "+checks+" checks (frame mapping, acquisition, rejection, reset, wrap, 80 beat calculations)");
    }
}
