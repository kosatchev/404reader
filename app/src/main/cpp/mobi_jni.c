#include <jni.h>
#include "mobi_convert.h"
JNIEXPORT jint JNICALL Java_app_reader404_MobiNative_convert(JNIEnv *env, jclass type, jint input, jint output) {
    (void)env; (void)type;
    return reader_mobi_convert(input, output);
}
