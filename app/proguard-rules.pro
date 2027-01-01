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
