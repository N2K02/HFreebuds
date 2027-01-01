#include <jni.h>
#include <stdint.h>
#include <stddef.h>

extern int32_t scan_frames(const uint8_t*,size_t,int32_t*,size_t);
JNIEXPORT jint JNICALL Java_com_hfreebuds_app_NativeApp_scanFrames(JNIEnv *env,jclass cls,jbyteArray b,jint used,jintArray pairs){
 (void)cls; if(!b||!pairs||used<0||used>4101||used>(*env)->GetArrayLength(env,b)||(*env)->GetArrayLength(env,pairs)!=1026)return -1;
 jbyte *input=(*env)->GetByteArrayElements(env,b,NULL);if(!input)return -1;
 jint *out=(*env)->GetIntArrayElements(env,pairs,NULL);if(!out){(*env)->ReleaseByteArrayElements(env,b,input,JNI_ABORT);return -1;}
 jint result=scan_frames((const uint8_t*)input,(size_t)used,out,1026);
 (*env)->ReleaseIntArrayElements(env,pairs,out,result<0?JNI_ABORT:0);(*env)->ReleaseByteArrayElements(env,b,input,JNI_ABORT);return result;
}

extern int32_t learn_noise_habit(int32_t,int32_t,int32_t,float*,size_t);
JNIEXPORT jint JNICALL Java_com_hfreebuds_app_NativeApp_learnNoiseHabit(JNIEnv *env,jclass cls,jint day,jint today,jint mode,jfloatArray state){
 (void)cls; if(!state||(*env)->GetArrayLength(env,state)!=6)return -1;
 jfloat values[6];(*env)->GetFloatArrayRegion(env,state,0,6,values);
 if((*env)->ExceptionCheck(env))return -1;
 const jint result=learn_noise_habit(day,today,mode,values,6);
 if(result==0)(*env)->SetFloatArrayRegion(env,state,0,6,values);
 return result;
}

extern int32_t index_frame_tlvs(const uint8_t*,size_t,int32_t*,size_t);
JNIEXPORT jintArray JNICALL Java_com_hfreebuds_app_NativeApp_indexTlvs(JNIEnv *env,jclass cls,jbyteArray frame){
 (void)cls;
 if(!frame)return NULL;
 jsize n=(*env)->GetArrayLength(env,frame);
 if(n<8||n>4101)return NULL;
 jbyte input[4101];
 jint raw[768];
 (*env)->GetByteArrayRegion(env,frame,0,n,input);
 if((*env)->ExceptionCheck(env))return NULL;
 jint result=index_frame_tlvs((const uint8_t*)input,(size_t)n,raw,768);
 if(result<0||result>256)return NULL;
 jintArray output=(*env)->NewIntArray(env,result*3);
 if(output&&result)(*env)->SetIntArrayRegion(env,output,0,result*3,raw);
 return output;
}

extern int32_t scan_frame_packets(const uint8_t*,size_t,int32_t*,size_t);
JNIEXPORT jint JNICALL Java_com_hfreebuds_app_NativeApp_scanPackets(JNIEnv *env,jclass cls,jbyteArray b,jint used,jintArray words){
 (void)cls;
 if(!b||!words||used<0||used>4101||used>(*env)->GetArrayLength(env,b)||(*env)->GetArrayLength(env,words)!=2052)return -1;
 jbyte input[4101];
 jint out[2052];
 if(used>0)(*env)->GetByteArrayRegion(env,b,0,used,input);
 if((*env)->ExceptionCheck(env))return -1;
 jint packed=scan_frame_packets((const uint8_t*)input,(size_t)used,out,2052);
 if(packed<0||(packed>>16)>2052)return -1;
 jint n=packed>>16;
 if(n>0)(*env)->SetIntArrayRegion(env,words,0,n,out);
 return packed;
}

extern int32_t complete_outgoing_frame(uint8_t*,size_t,int32_t);
JNIEXPORT jint JNICALL Java_com_hfreebuds_app_NativeApp_completeFrame(JNIEnv *env,jclass cls,jbyteArray frame,jint command){
    (void)cls;
    if(!frame)return -1;
    jsize n=(*env)->GetArrayLength(env,frame);
    if(n<8||n>4101||command<0||command>65535)return -1;
    jbyte input[4101];
    (*env)->GetByteArrayRegion(env,frame,0,n,input);
    if((*env)->ExceptionCheck(env))return -1;
    if(complete_outgoing_frame((uint8_t*)input,(size_t)n,command)!=0)return -1;
    // Kotlin already owns the payload bytes. Copy back just the envelope.
    (*env)->SetByteArrayRegion(env,frame,0,6,input);
    if((*env)->ExceptionCheck(env))return -1;
    (*env)->SetByteArrayRegion(env,frame,n-2,2,input+n-2);
    return (*env)->ExceptionCheck(env)?-1:0;
}

extern int64_t merge_battery_report(int64_t,int32_t,int32_t,int32_t);
JNIEXPORT jlong JNICALL Java_com_hfreebuds_app_NativeApp_mergeBatteryNative(JNIEnv *env,jclass cls,jlong old,jint global,jint levels,jint charging){
    (void)env;(void)cls;return merge_battery_report(old,global,levels,charging);
}
extern int32_t decode_numeric_report(int32_t,int32_t,int32_t,int32_t);
JNIEXPORT jint JNICALL Java_com_hfreebuds_app_NativeApp_numericReportNative(JNIEnv *env,jclass cls,jint kind,jint a,jint b,jint c){
    (void)env;(void)cls;return decode_numeric_report(kind,a,b,c);
}
extern int32_t smart_turn_policy(int32_t,int32_t,int32_t,int32_t,int64_t,int64_t,int64_t);
JNIEXPORT jint JNICALL Java_com_hfreebuds_app_NativeApp_smartTurnNative(JNIEnv *env,jclass cls,jint op,jint flags,jint seen,jint mode,jlong now,jlong until,jlong chosenAt){
    (void)env;(void)cls;return smart_turn_policy(op,flags,seen,mode,now,until,chosenAt);
}
extern int32_t expected_noise_habit(int32_t,int32_t,float,float,float);
JNIEXPORT jint JNICALL Java_com_hfreebuds_app_NativeApp_expectedHabitNative(JNIEnv *env,jclass cls,jint day,jint today,jfloat a,jfloat b,jfloat c){
    (void)env;(void)cls;return expected_noise_habit(day,today,a,b,c);
}

extern int32_t link_end_status(uint8_t, uint8_t, uint8_t);
JNIEXPORT jint JNICALL Java_com_hfreebuds_app_NativeApp_linkEndNative(
    JNIEnv *env, jclass cls, jboolean bytes, jboolean packets, jboolean failed) {
    (void)env; (void)cls;
    return link_end_status(bytes, packets, failed);
}


extern int32_t generate_chirp(int16_t*,size_t,int64_t,int32_t,float);
JNIEXPORT jint JNICALL Java_com_hfreebuds_app_NativeApp_generateChirpNative(
    JNIEnv *env,jclass cls,jshortArray out,jlong start,jint side,jfloat gain) {
    (void)cls;
    if(!out||(*env)->GetArrayLength(env,out)!=882)return -1;
    int16_t block[882];
    if(generate_chirp(block,882,start,side,gain)!=0)return -1;
    jshort samples[882];
    for(size_t i=0;i<882;i++)samples[i]=(jshort)block[i];
    (*env)->SetShortArrayRegion(env,out,0,882,samples);
    return (*env)->ExceptionCheck(env)?-1:0;
}


extern int32_t match_profile_key(const uint16_t*,size_t,const uint16_t*,size_t);
JNIEXPORT jint JNICALL Java_com_hfreebuds_app_NativeApp_matchProfileNative(
    JNIEnv*env,jclass cls,jstring name,jstring keys){
    (void)cls;
    if(!name||!keys)return -2;
    jsize n=(*env)->GetStringLength(env,name),k=(*env)->GetStringLength(env,keys);
    if(n<0||n>256||k<1||k>4096)return -2;
    jchar text[256],catalog[4096];
    if(n)(*env)->GetStringRegion(env,name,0,n,text);
    if((*env)->ExceptionCheck(env))return -2;
    (*env)->GetStringRegion(env,keys,0,k,catalog);
    if((*env)->ExceptionCheck(env))return -2;
    return match_profile_key((const uint16_t*)text,(size_t)n,(const uint16_t*)catalog,(size_t)k);
}
