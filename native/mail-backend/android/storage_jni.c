#include <jni.h>
#include <stddef.h>
#include <stdint.h>

extern int32_t mail_storage_reconcile_v1(int32_t mode, const int64_t input[15], int64_t output[18]);
extern int32_t mail_storage_sum_volumes_v1(const int64_t *input, size_t words, int64_t output[3]);

static jlongArray make_result(JNIEnv *env, const int64_t *fields, jsize length) {
    jlongArray result = (*env)->NewLongArray(env, length);
    if (result) (*env)->SetLongArrayRegion(env, result, 0, length, (const jlong *)fields);
    return result;
}

JNIEXPORT jlongArray JNICALL Java_app_smallthings_email_backend_StorageBackend_reconcile(
        JNIEnv *env, jobject owner, jint mode, jlongArray request) {
    (void)owner;
    if (!request || (*env)->GetArrayLength(env, request) != 15) return NULL;
    jlong fields[15];
    int64_t result[18];
    (*env)->GetLongArrayRegion(env, request, 0, 15, fields);
    if ((*env)->ExceptionCheck(env) || !mail_storage_reconcile_v1(mode, (const int64_t *)fields, result)) return NULL;
    return make_result(env, result, 18);
}

JNIEXPORT jlongArray JNICALL Java_app_smallthings_email_backend_StorageBackend_sumVolumes(
        JNIEnv *env, jobject owner, jlongArray request) {
    (void)owner;
    if (!request) return NULL;
    jsize count = (*env)->GetArrayLength(env, request);
    if (count % 3 != 0) return NULL;
    int64_t result[3];
    if (count == 0) {
        if (!mail_storage_sum_volumes_v1(NULL, 0, result)) return NULL;
    } else {
        jlong *fields = (*env)->GetLongArrayElements(env, request, NULL);
        if (!fields) return NULL;
        int32_t ok = mail_storage_sum_volumes_v1((const int64_t *)fields, (size_t)count, result);
        (*env)->ReleaseLongArrayElements(env, request, fields, JNI_ABORT);
        if (!ok) return NULL;
    }
    return make_result(env, result, 3);
}

extern int64_t mail_storage_add_file_sizes_v1(int64_t previous, int32_t allocated_blocks, const int64_t *input, size_t count);

JNIEXPORT jlong JNICALL Java_app_smallthings_email_backend_StorageBackend_addFileSizes(
        JNIEnv *env, jobject owner, jlong previous, jboolean blocks, jlongArray request, jint count) {
    (void)owner;
    if (!request || count < 0 || count > 128 || count > (*env)->GetArrayLength(env, request)) return -1;
    jlong fields[128];
    (*env)->GetLongArrayRegion(env, request, 0, count, fields);
    if ((*env)->ExceptionCheck(env)) return -1;
    return mail_storage_add_file_sizes_v1(previous, blocks == JNI_TRUE, (const int64_t *)fields, (size_t)count);
}

extern int32_t mail_storage_accumulate_parts_v1(int64_t state[6], const int64_t rows[][2], size_t count);

JNIEXPORT jboolean JNICALL Java_app_smallthings_email_backend_StorageBackend_accumulateParts(
        JNIEnv *env, jobject owner, jlongArray state, jlongArray request, jint count) {
    (void)owner;
    if (!state || !request || count < 0 || count > 128 || (*env)->GetArrayLength(env, state) != 6 ||
        (*env)->GetArrayLength(env, request) < 2 * count) return JNI_FALSE;
    jlong totals[6], rows[128][2];
    (*env)->GetLongArrayRegion(env, state, 0, 6, totals);
    if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
    (*env)->GetLongArrayRegion(env, request, 0, 2 * count, (jlong *)rows);
    if ((*env)->ExceptionCheck(env) ||
        !mail_storage_accumulate_parts_v1((int64_t *)totals, (const int64_t (*)[2])rows, count)) return JNI_FALSE;
    (*env)->SetLongArrayRegion(env, state, 0, 6, totals);
    return JNI_TRUE;
}
