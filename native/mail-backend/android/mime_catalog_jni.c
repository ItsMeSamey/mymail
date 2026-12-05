#include <jni.h>
#include <stdbool.h>

const char *mail_mime_catalog_v1(const char *key, bool reverse);

JNIEXPORT jstring JNICALL
Java_app_smallthings_email_backend_MimeCatalogBackend_lookup(
        JNIEnv *env, jobject owner, jstring key, jboolean reverse) {
    (void)owner;
    const char *bytes = (*env)->GetStringUTFChars(env, key, NULL);
    if (bytes == NULL) return NULL;
    const char *result = mail_mime_catalog_v1(bytes, reverse == JNI_TRUE);
    (*env)->ReleaseStringUTFChars(env, key, bytes);
    return result == NULL ? NULL : (*env)->NewStringUTF(env, result);
}
