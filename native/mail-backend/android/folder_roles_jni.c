#include <jni.h>
#include <stdint.h>
#include <stddef.h>

extern int32_t mail_folder_roles_v1(const uint16_t *, size_t, int32_t *, size_t);

static int32_t fill_result(JNIEnv *env, const jchar *input, jsize input_count, jintArray result) {
    jsize count = (*env)->GetArrayLength(env, result);
    jint *output = count ? (*env)->GetIntArrayElements(env, result, NULL) : NULL;
    int32_t status = count && !output ? 2 : mail_folder_roles_v1(input, (size_t)input_count, output, (size_t)count);
    if (output) (*env)->ReleaseIntArrayElements(env, result, output, status == 0 ? 0 : JNI_ABORT);
    return status;
}

JNIEXPORT jint JNICALL Java_app_smallthings_email_backend_FolderRoleBackend_planV1(
        JNIEnv *env, jobject owner, jstring packet, jintArray result) {
    (void)owner;
    if (!packet || !result) return 1;
    jsize input_count = (*env)->GetStringLength(env, packet);
    const jchar *input = (*env)->GetStringChars(env, packet, NULL);
    if (!input) return 2;
    int32_t status = fill_result(env, input, input_count, result);
    (*env)->ReleaseStringChars(env, packet, input);
    return status;
}

JNIEXPORT jint JNICALL Java_app_smallthings_email_backend_FolderRoleBackend_discoverV2(
        JNIEnv *env, jobject owner, jcharArray packet, jintArray result) {
    (void)owner;
    if (!packet || !result) return 1;
    jsize input_count = (*env)->GetArrayLength(env, packet);
    jchar *input = (*env)->GetCharArrayElements(env, packet, NULL);
    if (!input) return 2;
    int32_t status = fill_result(env, input, input_count, result);
    (*env)->ReleaseCharArrayElements(env, packet, input, JNI_ABORT);
    return status;
}
