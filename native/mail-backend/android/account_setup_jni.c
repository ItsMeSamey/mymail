#include <jni.h>
#include <stddef.h>
#include <stdint.h>

extern const uint8_t *mail_account_setup_policy_v1(void);
extern size_t mail_account_setup_policy_size_v1(void);

JNIEXPORT jbyteArray JNICALL
Java_app_smallthings_email_compat_feature_account_setup_domain_AccountSetupPolicy_loadV1(
        JNIEnv *env, jclass owner) {
    (void)owner;
    jsize size = (jsize)mail_account_setup_policy_size_v1();
    jbyteArray bytes = (*env)->NewByteArray(env, size);
    if (bytes) {
        (*env)->SetByteArrayRegion(env, bytes, 0, size, (const jbyte *)mail_account_setup_policy_v1());
    }
    return bytes;
}
