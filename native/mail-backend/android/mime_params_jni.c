#include <jni.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <limits.h>

typedef bool (*charset_query)(void *, const uint16_t *, size_t);
typedef void (*result_callback)(void *, const uint16_t *, size_t, int32_t);
extern void mail_mime_params_v1(const uint16_t *, size_t, int32_t, void *, charset_query, result_callback);

struct parse_context {
    JNIEnv *env;
    jclass owner;
    jmethodID supports;
    jstring result;
};

static bool supported(void *pointer, const uint16_t *chars, size_t length) {
    struct parse_context *ctx = pointer;
    JNIEnv *env = ctx->env;
    if ((*env)->ExceptionCheck(env)) return false;
    if (!ctx->supports) {
        ctx->supports = (*env)->GetStaticMethodID(env, ctx->owner, "supportsCharset", "(Ljava/lang/String;)Z");
        if (!ctx->supports) return false;
    }
    jstring name = (*env)->NewString(env, chars, (jsize)length);
    if (!name) return false;
    jboolean result = (*env)->CallStaticBooleanMethod(env, ctx->owner, ctx->supports, name);
    (*env)->DeleteLocalRef(env, name);
    return result == JNI_TRUE;
}

static void finish(void *pointer, const uint16_t *chars, size_t length, int32_t error_index) {
    struct parse_context *ctx = pointer;
    JNIEnv *env = ctx->env;
    if ((*env)->ExceptionCheck(env)) return;
    if (length > INT_MAX) {
        jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (error) (*env)->ThrowNew(env, error, "MIME header result exceeds the maximum string size");
        return;
    }
    jstring result = (*env)->NewString(env, chars, (jsize)length);
    if (!result || error_index < 0) {
        ctx->result = result;
        return;
    }
    jmethodID fail = (*env)->GetStaticMethodID(env, ctx->owner, "fail", "(Ljava/lang/String;I)V");
    if (fail) (*env)->CallStaticVoidMethod(env, ctx->owner, fail, result, (jint)error_index);
}

JNIEXPORT jstring JNICALL
Java_app_smallthings_email_legacy_mail_internet_MimeParameterDecoder_parse(
        JNIEnv *env, jclass owner, jstring input, jint mode) {
    jsize length = (*env)->GetStringLength(env, input);
    const jchar *chars = (*env)->GetStringChars(env, input, NULL);
    if (!chars) return NULL;
    struct parse_context ctx = {env, owner, NULL, NULL};
    mail_mime_params_v1(chars, (size_t)length, mode, &ctx, supported, finish);
    (*env)->ReleaseStringChars(env, input, chars);
    return ctx.result;
}
