#include <jni.h>
#include <stdbool.h>
#include <stdint.h>

int32_t mail_imap_folder_name_v1(const uint16_t *name, size_t count, bool encode_name,
        void *context, void (*receive)(void *, const uint16_t *, int32_t));

struct name_result {
    JNIEnv *env;
    jstring value;
};

static void receive_name(void *context, const uint16_t *name, int32_t count) {
    struct name_result *result = context;
    result->value = (*result->env)->NewString(result->env, name, count);
}

JNIEXPORT jstring JNICALL
Java_app_smallthings_email_backend_ImapFolderNameBackend_convert(
        JNIEnv *env, jobject owner, jstring name, jboolean encode_name) {
    (void)owner;
    jsize count = (*env)->GetStringLength(env, name);
    if (count == 0) return name;
    const jchar *units = (*env)->GetStringChars(env, name, NULL);
    if (units == NULL) return NULL;
    struct name_result result = {env, NULL};
    int32_t status = mail_imap_folder_name_v1(units, (size_t)count, encode_name == JNI_TRUE,
            &result, receive_name);
    (*env)->ReleaseStringChars(env, name, units);
    switch (status) {
        case 0: return result.value;
        case 1: return name;
        case 2: return NULL;
        default: {
            jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
            if (error != NULL) (*env)->ThrowNew(env, error, "Converting IMAP mailbox name");
            return NULL;
        }
    }
}
