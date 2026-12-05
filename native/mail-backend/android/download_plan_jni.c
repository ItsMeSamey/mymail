#include <jni.h>
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>

extern void mail_download_actions_v1(bool, uint8_t *, size_t);
extern void mail_download_order_imap_v1(uint64_t *, size_t);

JNIEXPORT void JNICALL Java_app_smallthings_email_legacy_backend_api_FolderDownloadPlan_actions(
        JNIEnv *env, jobject owner, jboolean pop3, jbyteArray rows) {
    (void)owner;
    jsize n = (*env)->GetArrayLength(env, rows);
    jbyte chunk[512];
    for (jsize offset = 0; offset < n;) {
        jsize count = n - offset;
        if (count > (jsize)sizeof(chunk)) count = (jsize)sizeof(chunk);
        (*env)->GetByteArrayRegion(env, rows, offset, count, chunk);
        if ((*env)->ExceptionCheck(env)) return;
        mail_download_actions_v1(pop3 == JNI_TRUE, (uint8_t *)chunk, (size_t)count);
        (*env)->SetByteArrayRegion(env, rows, offset, count, chunk);
        if ((*env)->ExceptionCheck(env)) return;
        offset += count;
    }
}

JNIEXPORT void JNICALL Java_app_smallthings_email_legacy_backend_api_FolderDownloadPlan_imapOrder(
        JNIEnv *env, jobject owner, jlongArray rows) {
    (void)owner;
    jsize n = (*env)->GetArrayLength(env, rows);
    if (!n) return;
    jlong *data = (*env)->GetLongArrayElements(env, rows, NULL);
    if (!data) {
        if (!(*env)->ExceptionCheck(env)) {
            jclass failure = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
            if (failure) (*env)->ThrowNew(env, failure, "Cannot access IMAP download order");
        }
        return;
    }
    mail_download_order_imap_v1((uint64_t *)data, (size_t)n);
    (*env)->ReleaseLongArrayElements(env, rows, data, 0);
}
