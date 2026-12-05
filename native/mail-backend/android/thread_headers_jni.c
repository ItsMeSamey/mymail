#include <stddef.h>
#include <jni.h>
#include <stdint.h>

void mail_thread_headers_v1(const uint16_t *, int32_t, const uint16_t *, int32_t,
                            void *, void (*)(void *, const int32_t *, int32_t));

typedef struct { JNIEnv *env; jintArray result; } Output;

static void receive(void *context, const int32_t *spans, int32_t count) {
    Output *out = context;
    JNIEnv *env = out->env;
    out->result = (*env)->NewIntArray(env, count);
    if (count && out->result)
        (*env)->SetIntArrayRegion(env, out->result, 0, count, spans);
}

JNIEXPORT jintArray JNICALL
Java_app_smallthings_email_backend_ThreadHeaderBackend_spans(
        JNIEnv *env, jobject owner, jstring refs, jstring reply) {
    (void)owner;
    jsize nr = refs ? (*env)->GetStringLength(env, refs) : 0;
    jsize ni = reply ? (*env)->GetStringLength(env, reply) : 0;
    const jchar *r = nr ? (*env)->GetStringChars(env, refs, NULL) : NULL;
    if (nr && !r) return NULL;
    const jchar *i = ni ? (*env)->GetStringChars(env, reply, NULL) : NULL;
    Output out = {env, NULL};
    if (!ni || i) mail_thread_headers_v1(r, nr, i, ni, &out, receive);
    if (i) (*env)->ReleaseStringChars(env, reply, i);
    if (r) (*env)->ReleaseStringChars(env, refs, r);
    return out.result;
}
