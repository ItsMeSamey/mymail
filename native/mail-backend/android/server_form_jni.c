#include <jni.h>
#include <stdint.h>

extern uint32_t mail_server_form_v1(uint32_t, uint32_t, const uint16_t *, size_t, int64_t, uint32_t);
extern uint32_t mail_server_default_ports_v1(uint32_t);

#define JNI_METHOD(name) Java_app_smallthings_email_compat_feature_account_server_settings_domain_ServerFormNative_##name

JNIEXPORT jint JNICALL JNI_METHOD(submitV1)(JNIEnv *env, jclass owner, jint protocol, jint auth,
                                            jstring server, jlong port, jint facts) {
    (void)owner;
    jsize length = (*env)->GetStringLength(env, server);
    const jchar *chars = (*env)->GetStringChars(env, server, NULL);
    if (!chars) return 0;
    uint32_t errors = mail_server_form_v1(protocol, auth, chars, (size_t)length, port, facts);
    (*env)->ReleaseStringChars(env, server, chars);
    return (jint)errors;
}

JNIEXPORT jint JNICALL JNI_METHOD(defaultPortsV1)(JNIEnv *env, jclass owner, jint protocol) {
    (void)env;
    (void)owner;
    return (jint)mail_server_default_ports_v1(protocol);
}
