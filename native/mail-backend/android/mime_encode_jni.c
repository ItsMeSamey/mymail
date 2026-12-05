#include <jni.h>
#include <stdbool.h>
#include <stdint.h>
#include <limits.h>

struct output { JNIEnv *env; jstring result; };

static void finish(void *context, const uint16_t *data, size_t length) {
    struct output *out = context;
    JNIEnv *env = out->env;
    if (length > INT_MAX) {
        jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (error) (*env)->ThrowNew(env, error, "MIME header exceeds maximum string size");
        return;
    }
    out->result = (*env)->NewString(env, data, (jsize)length);
}

extern bool mail_mime_encode_v1(const uint16_t *, size_t, void *,
                                void (*)(void *, const uint16_t *, size_t));

JNIEXPORT jstring JNICALL
Java_app_smallthings_email_legacy_mail_internet_MimeParameterEncoder_encodeFields(
        JNIEnv *env, jclass owner, jstring fields) {
    (void)owner;
    jsize length = (*env)->GetStringLength(env, fields);
    const jchar *data = (*env)->GetStringChars(env, fields, NULL);
    if (!data) return NULL;
    struct output out = {env, NULL};
    bool success = mail_mime_encode_v1(data, length, &out, finish);
    (*env)->ReleaseStringChars(env, fields, data);
    if (!success) {
        jclass error = (*env)->FindClass(env, "java/lang/UnsupportedOperationException");
        if (error) (*env)->ThrowNew(env, error, "Parameter name too long");
    }
    return out.result;
}

extern bool mail_mime_words_v1(const uint16_t *, size_t, int32_t, void *,
                               void (*)(void *, const uint16_t *, size_t));

JNIEXPORT jstring JNICALL
Java_app_smallthings_email_legacy_mail_internet_MimeHeaderEncoder_encodeHeader(
        JNIEnv *env, jclass owner, jint used, jstring value) {
    (void)owner;
    jsize length = (*env)->GetStringLength(env, value);
    const jchar *data = (*env)->GetStringChars(env, value, NULL);
    if (!data) return NULL;
    struct output out = {env, NULL};
    bool encoded = mail_mime_words_v1(data, length, used, &out, finish);
    (*env)->ReleaseStringChars(env, value, data);
    return encoded ? out.result : value;
}
