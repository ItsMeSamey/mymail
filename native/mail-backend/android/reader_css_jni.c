#include <jni.h>
#include <stdint.h>
#include <stddef.h>

extern size_t mail_reader_css_declarations_v1(const uint16_t *, size_t, int32_t *, size_t);

JNIEXPORT jintArray JNICALL Java_app_smallthings_email_legacy_view_AuthoredTextContrast_declarationRanges(
        JNIEnv *env, jobject owner, jstring css) {
    (void)owner;
    jsize length = (*env)->GetStringLength(env, css);
    const jchar *text = (*env)->GetStringChars(env, css, NULL);
    if (!text) {
        if (!(*env)->ExceptionCheck(env)) {
            jclass oom = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
            if (oom) (*env)->ThrowNew(env, oom, "Cannot read CSS declarations");
        }
        return NULL;
    }
    jint local[64];
    size_t count = mail_reader_css_declarations_v1(text, (size_t)length, local, 64);
    jintArray result = count ? (*env)->NewIntArray(env, (jsize)count) : NULL;
    if (result && count <= 64) {
        (*env)->SetIntArrayRegion(env, result, 0, (jsize)count, local);
    } else if (result) {
        jint *words = (*env)->GetIntArrayElements(env, result, NULL);
        if (words) {
            mail_reader_css_declarations_v1(text, (size_t)length, words, count);
            (*env)->ReleaseIntArrayElements(env, result, words, 0);
        } else if (!(*env)->ExceptionCheck(env)) {
            jclass oom = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
            if (oom) (*env)->ThrowNew(env, oom, "Cannot write CSS declarations");
        }
    }
    (*env)->ReleaseStringChars(env, css, text);
    return result;
}
