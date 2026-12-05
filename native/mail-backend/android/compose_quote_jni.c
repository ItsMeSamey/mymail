#include <jni.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

typedef struct { const uint16_t *data; size_t len; } span;
typedef void (*finish)(void *, const uint16_t *, size_t);
extern bool mail_prefix_quote_v1(span, span, span, int32_t, void *, finish);
extern void mail_quote_html_points_v1(span, bool, int32_t *);

struct result { JNIEnv *env; jstring text; };

static void save_text(void *ctx, const uint16_t *data, size_t len) {
    struct result *result = ctx;
    result->text = (*result->env)->NewString(result->env, data, (jsize)len);
}

static void too_large(JNIEnv *env) {
    jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
    if (error) (*env)->ThrowNew(env, error, "Cannot allocate compose quote");
}

static bool read_span(JNIEnv *env, jstring text, span *out) {
    out->len = (size_t)(*env)->GetStringLength(env, text);
    out->data = (*env)->GetStringChars(env, text, NULL);
    return out->data != NULL;
}

JNIEXPORT jstring JNICALL
Java_app_smallthings_email_legacy_message_quote_ComposeQuote_prefixText(
        JNIEnv *env, jclass type, jstring attribution, jstring body, jstring prefix, jint flags) {
    (void)type;
    jstring inputs[] = {attribution, body, prefix};
    span spans[3];
    size_t count = 0;
    struct result result = {env, NULL};
    while (count < 3 && read_span(env, inputs[count], &spans[count])) ++count;
    if (count == 3 && !mail_prefix_quote_v1(spans[0], spans[1], spans[2], flags, &result, save_text)) {
        too_large(env);
    }
    while (count > 0) {
        --count;
        (*env)->ReleaseStringChars(env, inputs[count], spans[count].data);
    }
    return result.text;
}

JNIEXPORT jintArray JNICALL
Java_app_smallthings_email_legacy_message_quote_ComposeQuote_htmlPoints(
        JNIEnv *env, jclass type, jstring content, jboolean unicode_space) {
    (void)type;
    span text;
    if (!read_span(env, content, &text)) return NULL;
    jint plan[3];
    mail_quote_html_points_v1(text, unicode_space == JNI_TRUE, plan);
    (*env)->ReleaseStringChars(env, content, text.data);
    jintArray array = (*env)->NewIntArray(env, 3);
    if (array) (*env)->SetIntArrayRegion(env, array, 0, 3, plan);
    return array;
}
