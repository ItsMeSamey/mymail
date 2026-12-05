#include <jni.h>
#include <limits.h>
#include <stdbool.h>
#include <stdint.h>

struct decoder {
    JNIEnv *env;
    jclass owner;
    jobject message;
    jstring result;
    jmethodID fix, text, quoted;
};

extern void mail_mime_append_chars(void *, const uint16_t *, size_t);
extern void mail_mime_append_bytes(void *, const uint8_t *, size_t);
extern void mail_mime_decode_words_v1(const uint16_t *, size_t, void *,
    int32_t (*)(void *, const uint16_t *, size_t, const uint8_t *, size_t, void *),
    bool (*)(void *, const uint16_t *, size_t, void *),
    void (*)(void *, const uint16_t *, size_t));

static bool fits(JNIEnv *env, size_t length) {
    if (length <= INT_MAX) return true;
    jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
    if (error) (*env)->ThrowNew(env, error, "Decoded header exceeds maximum size");
    return false;
}

static void finish(void *context, const uint16_t *chars, size_t length) {
    struct decoder *d = context;
    if (fits(d->env, length)) {
        d->result = (*d->env)->NewString(d->env, chars, (jsize)length);
    }
}

// A null byte pointer requests the fixed grouping key, including its message
// context. A non-null pointer requests decoding a complete run in that charset.
static int32_t platform_chars(void *context, const uint16_t *name, size_t length,
                              const uint8_t *bytes, size_t count, void *out) {
    struct decoder *d = context;
    JNIEnv *env = d->env;
    if (!fits(env, count) || (*env)->PushLocalFrame(env, 3) < 0) return -1;
    int32_t status = -1;
    jstring charset = (*env)->NewString(env, name, (jsize)length);
    if (!charset) goto done;
    jstring result;
    if (bytes) {
        if (!d->text) d->text = (*env)->GetStaticMethodID(env, d->owner, "platformText",
            "(Ljava/lang/String;[B)Ljava/lang/String;");
        if (!d->text) goto done;
        jbyteArray data = (*env)->NewByteArray(env, (jsize)count);
        if (!data) goto done;
        (*env)->SetByteArrayRegion(env, data, 0, (jsize)count, (const jbyte *)bytes);
        if ((*env)->ExceptionCheck(env)) goto done;
        result = (*env)->CallStaticObjectMethod(env, d->owner, d->text, charset, data);
    } else {
        if (!d->fix) d->fix = (*env)->GetStaticMethodID(env, d->owner, "fixCharset",
            "(Ljava/lang/String;Lapp/smallthings/email/legacy/mail/Message;)Ljava/lang/String;");
        if (!d->fix) goto done;
        result = (*env)->CallStaticObjectMethod(env, d->owner, d->fix, charset, d->message);
    }
    if ((*env)->ExceptionCheck(env)) goto done;
    if (!result) {
        status = 0;
        goto done;
    }
    jsize size = (*env)->GetStringLength(env, result);
    const jchar *chars = (*env)->GetStringChars(env, result, NULL);
    if (!chars) goto done;
    mail_mime_append_chars(out, chars, (size_t)size);
    (*env)->ReleaseStringChars(env, result, chars);
    status = 1;
done:
    (*env)->PopLocalFrame(env, NULL);
    return status;
}

static bool unusual_q(void *context, const uint16_t *chars, size_t length, void *out) {
    struct decoder *d = context;
    JNIEnv *env = d->env;
    if (!d->quoted) d->quoted = (*env)->GetStaticMethodID(env, d->owner, "unusualQuotedWord",
        "(Ljava/lang/String;)[B");
    if (!d->quoted || (*env)->PushLocalFrame(env, 2) < 0) return false;
    bool success = false;
    jstring text = (*env)->NewString(env, chars, (jsize)length);
    if (!text) goto done;
    jbyteArray data = (*env)->CallStaticObjectMethod(env, d->owner, d->quoted, text);
    if ((*env)->ExceptionCheck(env) || !data) goto done;
    jsize size = (*env)->GetArrayLength(env, data);
    const jbyte *bytes = (*env)->GetByteArrayElements(env, data, NULL);
    if (!bytes) goto done;
    mail_mime_append_bytes(out, (const uint8_t *)bytes, (size_t)size);
    (*env)->ReleaseByteArrayElements(env, data, (jbyte *)bytes, JNI_ABORT);
    success = true;
done:
    (*env)->PopLocalFrame(env, NULL);
    return success;
}

JNIEXPORT jstring JNICALL
Java_app_smallthings_email_legacy_mail_internet_DecoderUtil_decodeWords(
        JNIEnv *env, jclass owner, jstring body, jobject message) {
    jsize length = (*env)->GetStringLength(env, body);
    const jchar *chars = (*env)->GetStringChars(env, body, NULL);
    if (!chars) return NULL;
    struct decoder d = { .env = env, .owner = owner, .message = message };
    mail_mime_decode_words_v1(chars, (size_t)length, &d, platform_chars, unusual_q, finish);
    (*env)->ReleaseStringChars(env, body, chars);
    return d.result;
}
