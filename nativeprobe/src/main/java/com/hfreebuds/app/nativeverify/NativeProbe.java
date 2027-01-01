package com.hfreebuds.app.nativeverify;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.util.Log;

/** Isolated test APK: no product classes, libraries or third-party runner. */
public final class NativeProbe extends Instrumentation {
    private Bundle args;
    private static final String TARGET="com.hfreebuds.app";
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments); args=arguments; start();
    }
    private static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    @Override public void onStart(){
        Bundle result=new Bundle();
        try {
            Context target=getTargetContext();
            check(TARGET.equals(target.getPackageName()),"target package");
            check(!target.getPackageName().equals(getContext().getPackageName()),"separate probe");
            check(!target.getApplicationInfo().sourceDir.equals(getContext().getApplicationInfo().sourceDir),"separate APKs");
            check((target.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE)==0,"minified nondebuggable target");
            PackageInfo info=target.getPackageManager().getPackageInfo(TARGET,0);
            check(info.versionName.equals(args.getString("expectedVersionName")),"target version name");
            check(Long.toString(info.getLongVersionCode()).equals(args.getString("expectedVersionCode")),"target version code");
            ClassLoader loader=target.getClassLoader();
            Class<?> bridge=Class.forName(TARGET+".NativeApp",true,loader);
            check(bridge.getClassLoader()==loader,"target classloader");
            check(bridge.getField("AVAILABLE").getBoolean(null),"actual native library unavailable");
            verify(bridge);
            verifyUpdater(loader);
            Log.i("N2K02-NativeSmoke","Native kernel loaded and validated");
            result.putString("stream","\nNATIVE_ASSERTIONS_PASSED\nNATIVE_UPDATER_ASSERTIONS_PASSED\n");
            finish(Activity.RESULT_OK,result);
        } catch(Throwable failure){
            Log.e("N2K02-NativeSmoke","Native smoke failed",failure);
            result.putString("stream",Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED,result);
        }
    }
    // Same actual kept production JNI entry used by the signed app. The
    // separate test APK includes no updater classes or native payload.
    private static void verifyUpdater(ClassLoader loader) throws Exception {
        Class<?> scanner=Class.forName("dev.n2k02.updater.NativeMetadataScanner",true,loader);
        check(scanner.getClassLoader()==loader,"packaged updater scanner");
        java.lang.reflect.Method scan=scanner.getDeclaredMethod("nativeScan",String.class,int.class,java.nio.ByteBuffer.class);
        scan.setAccessible(true);
        java.nio.ByteBuffer offsets=java.nio.ByteBuffer.allocateDirect(800).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        String feed="[{}, {\"prerelease\":true}]";
        check((Integer)scan.invoke(null,feed,1,offsets)==2,"updater native array");
        check(offsets.getInt(0)==1&&offsets.getInt(4)==3&&offsets.getInt(8)==5&&offsets.getInt(12)==feed.length()-1,"updater array offsets");
        check((Integer)scan.invoke(null,"{\"stable\":true}",0,offsets)==0,"updater native object");
        check((Integer)scan.invoke(null,"[{},]",1,offsets)<0,"updater malformed array rejected");
    }
    private static void verify(Class<?> bridge) throws Exception {
        byte[] body=new byte[]{0x5a,0,3,0,1,8};
        int crc=0;
        for(byte b:body){crc^=(b&255)<<8;for(int j=0;j<8;j++)crc=((crc&0x8000)!=0?((crc<<1)^0x1021):(crc<<1))&0xffff;}
        byte[] data=new byte[16];data[0]=0x5a;data[1]=0x0f;data[2]=(byte)0xff;
        System.arraycopy(body,0,data,4,6);data[10]=(byte)(crc>>8);data[11]=(byte)crc;
        System.arraycopy(body,0,data,12,4);
        int[] pairs=new int[1026];
        java.lang.reflect.Method m=bridge.getMethod("scanFrames",byte[].class,int.class,int[].class);
        check(((Integer)m.invoke(null,data,data.length,pairs))==((1<<16)|12),"frame resync and partial");
        check(pairs[0]==4&&pairs[1]==8,"frame offset/length");
        check(((Integer)m.invoke(null,data,data.length+1,pairs))==-1,"invalid input");
        java.lang.reflect.Method index = bridge.getMethod("indexTlvs", byte[].class);
        byte[] raw = new byte[]{0x5a,0,12,0,1,8,3,1,9,1,0,3,2,4,5,0,0};
        int[] values = (int[]) index.invoke(null, (Object)raw);
        check(java.util.Arrays.equals(values,new int[]{3,13,2,1,11,0}),"TLV order/last duplicate");
        raw[12]=100; // A structurally incomplete TLV must not return partial params.
        check(index.invoke(null, (Object)raw)==null,"TLV malformed rejection");
        // Exercise actual Kotlin receive path in the minified target (not a
        // duplicate test implementation); the native batch marker must be true.
        Class<?> readerClass=Class.forName(TARGET+".FrameReader",true,bridge.getClassLoader());
        Object reader=readerClass.getConstructor().newInstance();
        java.lang.reflect.Method feed=readerClass.getMethod("feedPackets",byte[].class,int.class);
        java.lang.reflect.Method used=readerClass.getMethod("getLastBatchUsedRust");
        java.util.List<?> packets=(java.util.List<?>)feed.invoke(reader,data,data.length);
        check(packets.size()==1&&Boolean.TRUE.equals(used.invoke(reader)),"production native receive batch");
        byte[] rest=new byte[]{body[4],body[5],(byte)(crc>>8),(byte)crc};
        check(((java.util.List<?>)feed.invoke(reader,rest,rest.length)).size()==1,"production partial frame completion");
        // Exercise the actual production write frame, never issue a Bluetooth command.
        Class<?> packetClass=Class.forName(TARGET+".HuaweiPacket",true,bridge.getClassLoader());
        java.util.LinkedHashMap<Integer,byte[]> params=new java.util.LinkedHashMap<>();
        params.put(1,new byte[]{1});
        Object packet=packetClass.getConstructor(int.class,java.util.LinkedHashMap.class).newInstance(0x2b10,params);
        byte[] encoded=(byte[]) packetClass.getMethod("toBytes").invoke(packet);
        check(java.util.Arrays.equals(encoded,new byte[]{0x5a,0,6,0,0x2b,0x10,1,1,1,(byte)0xa9,0x56}),"production exact outgoing wire frame");
        check(Boolean.TRUE.equals(packetClass.getMethod("getLastEncodingUsedRust").invoke(packet)),"production outgoing Rust path");
        java.lang.reflect.Method complete=bridge.getMethod("completeFrame",byte[].class,int.class);
        byte[] damaged={0,0,0,0,0,0,1,2,9,0,0}; byte[] saved=damaged.clone();
        check(((Integer)complete.invoke(null,damaged,1))==-1&&java.util.Arrays.equals(saved,damaged),"outgoing malformed rejected unchanged");

        Class<?> battery=Class.forName(TARGET+".Battery",true,bridge.getClassLoader());
        Object old=battery.getConstructor(Integer.class,Integer.class,Integer.class,Integer.class,boolean.class,boolean.class,boolean.class)
            .newInstance(44,55,66,77,true,false,false);
        Class<?> decoder=Class.forName(TARGET+".BatteryReportDecoder",true,bridge.getClassLoader());
        java.lang.reflect.Method merge=decoder.getMethod("mergeNative",battery,byte[].class,byte[].class,byte[].class,boolean.class);
        Object folded=merge.invoke(null,old,null,new byte[]{0,80,40},new byte[]{1,1},true);
        check(folded!=null&&battery.getMethod("getLeft").invoke(folded)==null,"production Rust unavailable part");
        check(battery.getMethod("getRight").invoke(folded).equals(80)&&battery.getMethod("getGlobal").invoke(folded).equals(77),"production Rust retained previous level");
        check(Boolean.TRUE.equals(battery.getMethod("getRightCharging").invoke(folded)),"production Rust charging flag");
        java.lang.reflect.Method numeric=bridge.getMethod("numericReportNative",int.class,int.class,int.class,int.class);
        check(((Integer)numeric.invoke(null,1,-129,-129,-1))==(128<<18),"signed gesture");
        check(((Integer)numeric.invoke(null,2,-129,-129,-1))==-2,"missing long gesture");
        java.lang.reflect.Method turn=bridge.getMethod("smartTurnNative",int.class,int.class,int.class,int.class,long.class,long.class,long.class);
        check(((Integer)turn.invoke(null,0,4,-1,-1,30000L,0L,0L))==1,"recent manual pick wins");
        check(((Integer)turn.invoke(null,2,1,-1,-1,10L,100L,0L))==1,"revoked consent clears");
        check(((Integer)turn.invoke(null,2,9,-1,-1,10L,100L,0L))==5,"one permitted claim");
        java.lang.reflect.Method expected=bridge.getMethod("expectedHabitNative",int.class,int.class,float.class,float.class,float.class);
        check(((Integer)expected.invoke(null,0,28,3f,0f,0f))==0,"habit selects learned mode");
        check(((Integer)expected.invoke(null,0,29,3f,0f,0f))==-1,"stale habit rejected");
        java.lang.reflect.Method learn=bridge.getMethod("learnNoiseHabit",int.class,int.class,int.class,float[].class);
        float[] state=new float[6];
        check(((Integer)learn.invoke(null,-1,100,1,state))==0&&state[4]==1f,"habit native first vote");
        check(((Integer)learn.invoke(null,100,100,2,state))==0&&state[4]==0f&&state[5]==1f,"habit native last manual vote");
        check(((Integer)learn.invoke(null,100,129,0,state))==0&&state[3]==1f&&state[5]==0f,"habit native expiry");
        check(((Integer)learn.invoke(null,100,101,1,new float[5]))==-1,"habit native bounds");
    }
}
