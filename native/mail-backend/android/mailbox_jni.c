#include <jni.h>
#include <stdbool.h>
#include <stdint.h>

typedef void (*finish_fn)(void *, const uint16_t *, size_t, const uint16_t *, size_t,
                          const uint16_t *, size_t, uint32_t);
extern uint64_t mail_mailbox_scan_v1(const uint16_t *, size_t, uint32_t);
extern uint64_t mail_mailbox_parse_v1(const uint16_t *, size_t, uint32_t, void *, finish_fn);
extern uint64_t mail_mailbox_encode_v1(const uint16_t *, size_t, size_t, void *, finish_fn);
extern uint64_t mail_mailbox_domain_v1(const uint16_t *, size_t);
extern bool mail_mailbox_identity_v1(const uint16_t *, size_t);
extern uint32_t mail_mailbox_account_v1(const uint16_t *, size_t);
extern uint32_t mail_mailbox_recipient_v1(const uint16_t *, size_t);

#define JNI_METHOD(name) Java_app_smallthings_email_core_common_mail_MailboxNative_##name
#define MAIL_TYPE(name) "Lapp/smallthings/email/core/common/mail/" name ";"
#define STRING "Ljava/lang/String;"

struct result {
    JNIEnv *env;
    jclass owner;
    jstring original_local;
    jobject value;
};

static void finish(void *pointer, const uint16_t *local, size_t local_len,
                   const uint16_t *domain, size_t domain_len,
                   const uint16_t *encoded, size_t encoded_len, uint32_t warnings) {
    struct result *r = pointer;
    JNIEnv *env = r->env;
    jstring local_str = r->original_local;
    if (!local_str) local_str = (*env)->NewString(env, local, (jsize)local_len);
    if (!local_str) return;
    jstring encoded_str = encoded == local ? local_str : (*env)->NewString(env, encoded, (jsize)encoded_len);
    if (!encoded_str) return;
    if (r->original_local) {
        jmethodID method = (*env)->GetStaticMethodID(env, r->owner, "encoding", "(" STRING "I)" MAIL_TYPE("LocalEncoding"));
        if (method) r->value = (*env)->CallStaticObjectMethod(env, r->owner, method, encoded_str, (jint)warnings);
    } else {
        jstring domain_str = (*env)->NewString(env, domain, (jsize)domain_len);
        if (!domain_str) return;
        jmethodID method = (*env)->GetStaticMethodID(env, r->owner, "parsed", "(" STRING STRING STRING "I)" MAIL_TYPE("EmailAddress"));
        if (method) r->value = (*env)->CallStaticObjectMethod(env, r->owner, method, local_str, domain_str, encoded_str, (jint)warnings);
    }
}

static void fail(JNIEnv *env, jclass owner, jstring input, uint64_t status) {
    jmethodID method = (*env)->GetStaticMethodID(env, owner, "fail", "(" STRING "II)V");
    if (method) (*env)->CallStaticVoidMethod(env, owner, method, input, (jint)(status >> 32), (jint)status);
}

JNIEXPORT jlong JNICALL JNI_METHOD(scan)(JNIEnv *env, jclass owner, jstring input, jint flags) {
    (void)owner;
    jsize len = (*env)->GetStringLength(env, input);
    const jchar *chars = (*env)->GetStringChars(env, input, NULL);
    if (!chars) return 0;
    uint64_t status = mail_mailbox_scan_v1(chars, (size_t)len, (uint32_t)flags);
    (*env)->ReleaseStringChars(env, input, chars);
    return (jlong)status;
}

JNIEXPORT jobject JNICALL JNI_METHOD(parseEscaped)(JNIEnv *env, jclass owner, jstring input, jint flags) {
    jsize len = (*env)->GetStringLength(env, input);
    const jchar *chars = (*env)->GetStringChars(env, input, NULL);
    if (!chars) return NULL;
    struct result r = {env, owner, NULL, NULL};
    uint64_t status = mail_mailbox_parse_v1(chars, (size_t)len, (uint32_t)flags, &r, finish);
    (*env)->ReleaseStringChars(env, input, chars);
    if (status) fail(env, owner, input, status);
    return r.value;
}

JNIEXPORT jobject JNICALL JNI_METHOD(format)(JNIEnv *env, jclass owner, jstring local, jint domain_len) {
    jsize len = (*env)->GetStringLength(env, local);
    const jchar *chars = (*env)->GetStringChars(env, local, NULL);
    if (!chars) return NULL;
    struct result r = {env, owner, local, NULL};
    uint64_t status = mail_mailbox_encode_v1(chars, (size_t)len, (size_t)domain_len, &r, finish);
    (*env)->ReleaseStringChars(env, local, chars);
    if (status) fail(env, owner, local, status);
    return r.value;
}

JNIEXPORT void JNICALL JNI_METHOD(checkDomain)(JNIEnv *env, jclass owner, jstring input) {
    jsize len = (*env)->GetStringLength(env, input);
    const jchar *chars = (*env)->GetStringChars(env, input, NULL);
    if (!chars) return;
    uint64_t status = mail_mailbox_domain_v1(chars, (size_t)len);
    (*env)->ReleaseStringChars(env, input, chars);
    if (status) fail(env, owner, input, status);
}

#define VALIDATE(method, return_type, operation) \
    JNIEXPORT return_type JNICALL JNI_METHOD(method)(JNIEnv *env, jclass owner, jstring input) { \
        (void)owner; \
        jsize len = (*env)->GetStringLength(env, input); \
        const jchar *chars = (*env)->GetStringChars(env, input, NULL); \
        if (!chars) return 0; \
        return_type status = (return_type)operation(chars, (size_t)len); \
        (*env)->ReleaseStringChars(env, input, chars); \
        return status; \
    }

VALIDATE(validIdentity, jboolean, mail_mailbox_identity_v1)
VALIDATE(account, jint, mail_mailbox_account_v1)
VALIDATE(recipient, jint, mail_mailbox_recipient_v1)
