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

extern int32_t mail_inbox_index_v1(const int64_t *, size_t, const int32_t *, size_t,
        const int64_t *, size_t, int32_t *, size_t, int32_t *);

JNIEXPORT jint JNICALL Java_app_smallthings_email_legacy_ui_messagelist_InboxRowIndex_build(
        JNIEnv *env, jobject owner, jlongArray old_ids, jintArray old_slots,
        jlongArray ids, jintArray slots, jintArray previous) {
    (void)owner;
    if (!old_ids || !old_slots || !ids || !slots || !previous) return -1;
    jsize old_len = (*env)->GetArrayLength(env, old_ids);
    jsize old_cap = (*env)->GetArrayLength(env, old_slots);
    jsize len = (*env)->GetArrayLength(env, ids);
    jsize cap = (*env)->GetArrayLength(env, slots);
    if ((*env)->GetArrayLength(env, previous) != len) return -1;
    jlong empty_id = 0;
    jlong *before = old_len ? (*env)->GetLongArrayElements(env, old_ids, NULL) : &empty_id;
    jint *index_before = before ? (*env)->GetIntArrayElements(env, old_slots, NULL) : NULL;
    jlong *after = index_before ? (*env)->GetLongArrayElements(env, ids, NULL) : NULL;
    jint *index_after = after ? (*env)->GetIntArrayElements(env, slots, NULL) : NULL;
    jint *matches = index_after ? (*env)->GetIntArrayElements(env, previous, NULL) : NULL;
    jint result = matches ? mail_inbox_index_v1((int64_t *)before, old_len, (int32_t *)index_before,
            old_cap, (int64_t *)after, len, (int32_t *)index_after, cap, (int32_t *)matches) : -1;
    if (matches) (*env)->ReleaseIntArrayElements(env, previous, matches, 0);
    if (index_after) (*env)->ReleaseIntArrayElements(env, slots, index_after, 0);
    if (after) (*env)->ReleaseLongArrayElements(env, ids, after, JNI_ABORT);
    if (index_before) (*env)->ReleaseIntArrayElements(env, old_slots, index_before, JNI_ABORT);
    if (old_len && before) (*env)->ReleaseLongArrayElements(env, old_ids, before, JNI_ABORT);
    return result;
}
