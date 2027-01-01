# HFreebuds uses no reflection; R8's defaults plus the rules bundled with
# AndroidX/Compose are enough. Keep line numbers so crash stack traces stay readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve checked JNI names for the optional Rust implementation.
-keep class com.hfreebuds.app.NativeApp { *; }

# Test-only signed instrumentation exercises the same production batch entry
# point as the Bluetooth reader, without requiring physical hardware.
-keep class com.hfreebuds.app.FrameReader {
    public <init>();
    public java.util.List feedPackets(byte[], int);
    public boolean getLastBatchUsedRust();
}

# Separate signed instrumentation exercises the production outgoing encoder.
-keep class com.hfreebuds.app.HuaweiPacket {
    public <init>(int, java.util.LinkedHashMap);
    public byte[] toBytes();
    public boolean getLastEncodingUsedRust();
}

# Signed isolated instrumentation uses the actual application battery report
# decoder, with wholly synthetic numeric levels (no Bluetooth writes).
-keep class com.hfreebuds.app.BatteryReportDecoder { public static com.hfreebuds.app.Battery mergeNative(...); }
-keep class com.hfreebuds.app.Battery {
    public <init>(java.lang.Integer,java.lang.Integer,java.lang.Integer,java.lang.Integer,boolean,boolean,boolean);
    public java.lang.Integer getLeft();
    public java.lang.Integer getRight();
    public java.lang.Integer getCase();
    public java.lang.Integer getGlobal();
    public boolean getLeftCharging();
    public boolean getRightCharging();
    public boolean getCaseCharging();
}
