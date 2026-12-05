#include <jni.h>
#include <stdbool.h>
#include <stdint.h>

extern uint8_t mail_reader_refile_capabilities_v1(bool, bool, int64_t, int64_t, int64_t);

JNIEXPORT jint JNICALL
Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_refile(
        JNIEnv *env, jobject owner, jboolean move, jboolean copy,
        jlong current, jlong archive, jlong spam) {
    (void)env;
    (void)owner;
    return mail_reader_refile_capabilities_v1(move == JNI_TRUE, copy == JNI_TRUE,
                                             current, archive, spam);
}
