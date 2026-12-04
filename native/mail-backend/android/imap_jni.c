#include <jni.h>
#include "imap_plan.h"

struct plan_result {
    JNIEnv *env;
    jstring value;
};

static void receive_plan(void *context, const uint8_t *ascii_z) {
    struct plan_result *result = context;
    result->value = (*result->env)->NewStringUTF(result->env, (const char *)ascii_z);
}

static void throw_error(JNIEnv *env, const char *kind, const char *message) {
    jclass type = (*env)->FindClass(env, kind);
    if (type != NULL) (*env)->ThrowNew(env, type, message);
}

JNIEXPORT jstring JNICALL
Java_app_smallthings_email_backend_MailBackend_imapPlanV1(
        JNIEnv *env, jobject owner, jlongArray input, jlong budget) {
    (void)owner;
    jsize count = (*env)->GetArrayLength(env, input);
    jlong *ids = (*env)->GetLongArrayElements(env, input, NULL);
    if (ids == NULL) return NULL;

    struct plan_result result = {env, NULL};
    int32_t status = mail_imap_plan_v1((int64_t *)ids, (size_t)count, budget, &result, receive_plan);
    (*env)->ReleaseLongArrayElements(env, input, ids, JNI_ABORT);
    switch (status) {
        case MAIL_PLAN_OK: return result.value;
        case MAIL_PLAN_TOO_LONG: return NULL;
        case MAIL_PLAN_EMPTY:
            throw_error(env, "java/lang/IllegalArgumentException", "groupIds() must be called with non-empty set of IDs");
            break;
        case MAIL_PLAN_NO_GROUPS:
            throw_error(env, "java/lang/IllegalArgumentException", "Must have at least one ID");
            break;
        case MAIL_PLAN_OUT_OF_MEMORY:
            throw_error(env, "java/lang/OutOfMemoryError", "Allocating IMAP command plan");
            break;
        default:
            throw_error(env, "java/lang/IllegalStateException", "Unknown IMAP planner status");
    }
    return NULL;
}
