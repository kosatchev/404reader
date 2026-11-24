#include <jni.h>
#include "djvu_reader.h"
JNIEXPORT jlong JNICALL Java_app_reader404_DjvuNative_run(JNIEnv *env,jclass type,jint op,jlong handle,jint input,jint output,jintArray params){
  (void)type;int args[7]={0};if(params&&(*env)->GetArrayLength(env,params)==7)(*env)->GetIntArrayRegion(env,params,0,7,args);
  return reader_djvu_run(op,handle,input,output,args);
}
