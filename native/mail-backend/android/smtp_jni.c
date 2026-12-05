#include <jni.h>
#include <stdint.h>

int32_t mail_smtp_status_v1(int32_t reply_class, const uint8_t *prefix, size_t count);

JNIEXPORT jint JNICALL
Java_app_smallthings_email_backend_SmtpStatusBackend_parse(
        JNIEnv *env, jobject owner, jint reply_class, jbyteArray input) {
    (void)owner;
    jbyte prefix[10];
    jsize count = (*env)->GetArrayLength(env, input);
    if ((size_t)count > sizeof(prefix)) return -1;
    (*env)->GetByteArrayRegion(env, input, 0, count, prefix);
    if ((*env)->ExceptionCheck(env)) return -1;
    return mail_smtp_status_v1(reply_class, (const uint8_t *)prefix, (size_t)count);
}
