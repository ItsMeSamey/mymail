#include <jni.h>
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>

extern size_t mail_inbox_selection_v1(int32_t, bool, bool, int64_t *, size_t, const int64_t *, size_t);
extern int32_t mail_inbox_toolbar_v1(uint32_t, size_t, const uint64_t *, size_t);

JNIEXPORT jlongArray JNICALL Java_app_smallthings_email_legacy_ui_messagelist_InboxSelection_reduce(
        JNIEnv *env, jobject owner, jint change, jboolean grouped, jboolean previous,
        jlongArray request, jlongArray proof) {
    (void)owner;
    if (!request || (*env)->GetArrayLength(env, request) == 0) return NULL;
    jsize words = (*env)->GetArrayLength(env, request);
    jsize proof_words = proof ? (*env)->GetArrayLength(env, proof) : 0;
    jlong *identity = proof_words ? (*env)->GetLongArrayElements(env, proof, NULL) : NULL;
    if (proof_words && !identity) return NULL;
    jlong *rows = (*env)->GetLongArrayElements(env, request, NULL);
    size_t end = rows ? mail_inbox_selection_v1(change, grouped == JNI_TRUE, previous == JNI_TRUE,
        (int64_t *)rows, words, (const int64_t *)identity, proof_words) : 0;
    if (identity) (*env)->ReleaseLongArrayElements(env, proof, identity, JNI_ABORT);
    jlongArray result = NULL;
    if (end > 0 && end <= (size_t)words) {
        result = (*env)->NewLongArray(env, (jsize)end);
        if (result) (*env)->SetLongArrayRegion(env, result, 0, (jsize)end, rows);
    }
    if (rows) (*env)->ReleaseLongArrayElements(env, request, rows, JNI_ABORT);
    return result;
}

JNIEXPORT jint JNICALL Java_app_smallthings_email_legacy_ui_messagelist_InboxSelection_toolbar(
        JNIEnv *env, jobject owner, jint scope, jint available, jlongArray request) {
    (void)owner;
    if (!request || available < 0) return 0;
    jsize n = (*env)->GetArrayLength(env, request);
    if (!n) return 0;
    jlong *rows = (*env)->GetLongArrayElements(env, request, NULL);
    if (!rows) return 0;
    jint result = mail_inbox_toolbar_v1((uint32_t)scope, available, (const uint64_t *)rows, n);
    (*env)->ReleaseLongArrayElements(env, request, rows, JNI_ABORT);
    return result;
}
