#include <jni.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

extern bool mail_preview_v1(const uint16_t *, size_t, int32_t, bool, void *,
                            void (*)(void *, const uint16_t *, size_t));
extern bool mail_section_spans_v1(const uint16_t *, size_t, void *,
                                  void (*)(void *, const int32_t *, size_t));

struct result {
    JNIEnv *env;
    jobject value;
};

static void text_result(void *context, const uint16_t *text, size_t length) {
    struct result *out = context;
    out->value = (*out->env)->NewString(out->env, text, (jsize)length);
}

static void section_result(void *context, const int32_t *spans, size_t length) {
    struct result *out = context;
    jintArray array = (*out->env)->NewIntArray(out->env, (jsize)length);
    if (array) (*out->env)->SetIntArrayRegion(out->env, array, 0, (jsize)length, spans);
    out->value = array;
}

static void throw_allocation_error(JNIEnv *env) {
    jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
    if (error) (*env)->ThrowNew(env, error, "Cannot allocate message text");
}

JNIEXPORT jstring JNICALL
Java_app_smallthings_email_legacy_message_extractors_PreviewTextBackend_clean(
        JNIEnv *env, jclass owner, jstring text, jint phase, jboolean unicode_space) {
    (void)owner;
    jsize length = (*env)->GetStringLength(env, text);
    const jchar *input = (*env)->GetStringChars(env, text, NULL);
    if (!input) return NULL;
    struct result out = {env, text};
    bool ok = mail_preview_v1(input, (size_t)length, phase, unicode_space == JNI_TRUE, &out, text_result);
    (*env)->ReleaseStringChars(env, text, input);
    if (!ok) { throw_allocation_error(env); return NULL; }
    return (jstring)out.value;
}

JNIEXPORT jintArray JNICALL
Java_app_smallthings_email_legacy_message_html_EmailSectionExtractor_sectionSpans(
        JNIEnv *env, jclass owner, jstring text) {
    (void)owner;
    jsize length = (*env)->GetStringLength(env, text);
    const jchar *input = (*env)->GetStringChars(env, text, NULL);
    if (!input) return NULL;
    struct result out = {env, NULL};
    bool ok = mail_section_spans_v1(input, (size_t)length, &out, section_result);
    (*env)->ReleaseStringChars(env, text, input);
    if (!ok) { throw_allocation_error(env); return NULL; }
    return (jintArray)out.value;
}
