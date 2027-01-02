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

    public static native long mergeBatteryNative(long old,int global,int levels,int charging);
    public static native int numericReportNative(int kind,int a,int b,int c);
    public static native int smartTurnNative(int op,int flags,int seen,int mode,long now,long until,long chosenAt);
    public static native int expectedHabitNative(int day,int today,float a,float b,float c);
    public static native int linkEndNative(boolean bytes, boolean packets, boolean failed);
    public static native int matchProfileNative(String name,String keys);
    public static native int generateChirpNative(short[] out,long start,int side,float gain);
}
