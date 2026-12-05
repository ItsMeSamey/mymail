#include <jni.h>
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>

extern bool mail_deflow_v1(const uint16_t *, size_t, bool, void *,
                            void (*)(void *, const uint16_t *, size_t));

struct result_context {
    JNIEnv *env;
    jstring result;
};

static void finish(void *pointer, const uint16_t *units, size_t length) {
    struct result_context *ctx = pointer;
    ctx->result = (*ctx->env)->NewString(ctx->env, units, (jsize)length);
}

JNIEXPORT jstring JNICALL
Java_app_smallthings_email_legacy_mail_internet_FlowedMessageUtils_reconstruct(
        JNIEnv *env, jclass owner, jstring input, jboolean del_sp) {
    (void)owner;
    jsize length = (*env)->GetStringLength(env, input);
    const jchar *chars = (*env)->GetStringChars(env, input, NULL);
    if (!chars) return NULL;
    struct result_context ctx = {env, NULL};
    bool ok = mail_deflow_v1(chars, (size_t)length, del_sp == JNI_TRUE, &ctx, finish);
    (*env)->ReleaseStringChars(env, input, chars);
    if (!ok) {
        jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (error) (*env)->ThrowNew(env, error, "Cannot allocate flowed message body");
    }
    return ctx.result;
}
