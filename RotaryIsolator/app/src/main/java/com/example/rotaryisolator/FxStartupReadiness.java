package com.example.rotaryisolator;

/** Only the audible AUTO return is gated. Never stop PCM history, reverb,
 * manual tempo, free TIME, or the user's phase controls. */
public final class FxStartupReadiness {
    private FxStartupReadiness() {}
    public static boolean ready(boolean auto, boolean manualTime,
                                boolean musicalPhase, boolean transportCalibration) {
        return !auto || manualTime || (musicalPhase && transportCalibration);
    }
    public static int audibleMix(int mix, boolean auto, boolean manualTime,
                                 boolean musicalPhase, boolean transportCalibration) {
        return ready(auto,manualTime,musicalPhase,transportCalibration)
                ? Math.max(0,Math.min(100,mix)) : 0;
    }
}
