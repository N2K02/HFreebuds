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
