package com.hfreebuds.app;

/** Optional native implementation; callers retain their checked Kotlin fallback. */
public final class NativeApp {
    private NativeApp() {}
    public static final boolean AVAILABLE;
    static { boolean ok; try { System.loadLibrary("n2k02_app_native"); ok = true; }
        catch (LinkageError | SecurityException e) { ok = false; } AVAILABLE = ok; }
    public static native int learnNoiseHabit(int day, int today, int mode, float[] state);
    public static native int completeFrame(byte[] frame, int command);
    public static native int[] indexTlvs(byte[] frame);
    public static native int scanPackets(byte[] input, int used, int[] packetWords);
    public static native int scanFrames(byte[] input, int used, int[] offsetsAndSizes);
}
