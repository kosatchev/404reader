#include <jni.h>
#include <android/bitmap.h>
#include <stdlib.h>
#include <string.h>
#include "reader_tiff.h"
JNIEXPORT jintArray JNICALL Java_app_reader404_TiffNative_info(JNIEnv *env,jclass c,jint fd) {
  (void)c;uint32_t v[3];if(!reader_tiff_info(fd,v))return NULL;
  jintArray a=(*env)->NewIntArray(env,3);if(a)(*env)->SetIntArrayRegion(env,a,0,3,(jint*)v);return a;
}
JNIEXPORT jobject JNICALL Java_app_reader404_TiffNative_decode(JNIEnv *env,jclass c,jint fd,jint w,jint h) {
  (void)c;if(w<=0||h<=0||w>3072||h>3072||(int64_t)w*h>2000000)return NULL;
  uint8_t *rgba=malloc((size_t)w*h*4);if(!rgba)return NULL;
  if(!reader_tiff_decode(fd,w,h,rgba)){free(rgba);return NULL;}
  jclass bitmap=(*env)->FindClass(env,"android/graphics/Bitmap"),config=(*env)->FindClass(env,"android/graphics/Bitmap$Config");
  if(!bitmap||!config){free(rgba);return NULL;}
  jfieldID f=(*env)->GetStaticFieldID(env,config,"ARGB_8888","Landroid/graphics/Bitmap$Config;");
  jmethodID create=(*env)->GetStaticMethodID(env,bitmap,"createBitmap","(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;");
  if(!f||!create){free(rgba);return NULL;}
  jobject b=(*env)->CallStaticObjectMethod(env,bitmap,create,w,h,(*env)->GetStaticObjectField(env,config,f));
  AndroidBitmapInfo info;void *pixels=NULL;
  if(b&&AndroidBitmap_getInfo(env,b,&info)==0&&AndroidBitmap_lockPixels(env,b,&pixels)==0) {
    for(int y=0;y<h;y++)memcpy((uint8_t*)pixels+(size_t)y*info.stride,rgba+(size_t)y*w*4,(size_t)w*4);
    AndroidBitmap_unlockPixels(env,b);
  }else b=NULL;
  free(rgba);return b;
}
