//! JVM projections for the portable UTF-16 mailbox parser.
use core::{ffi::c_void, ptr::null_mut};

use jni_sys::{jboolean, jclass, jint, jlong, jobject, jstring, jvalue, JNIEnv};

use crate::buffers::env_table;

type Finish = extern "C" fn(*mut c_void, *const u16, usize, *const u16, usize, *const u16, usize, u32);

extern "C" {
    fn mail_mailbox_scan_v1(input: *const u16, len: usize, flags: u32) -> u64;
    fn mail_mailbox_parse_v1(input: *const u16, len: usize, flags: u32, ctx: *mut c_void, finish: Finish) -> u64;
    fn mail_mailbox_encode_v1(input: *const u16, len: usize, domain_len: usize, ctx: *mut c_void, finish: Finish) -> u64;
    fn mail_mailbox_domain_v1(input: *const u16, len: usize) -> u64;
    fn mail_mailbox_identity_v1(input: *const u16, len: usize) -> bool;
    fn mail_mailbox_account_v1(input: *const u16, len: usize) -> u32;
    fn mail_mailbox_recipient_v1(input: *const u16, len: usize) -> u32;
}

struct Projection {
    env: *mut JNIEnv,
    owner: jclass,
    original_local: jstring,
    value: jobject,
}

extern "C" fn finish(
    context: *mut c_void,
    local: *const u16,
    local_len: usize,
    domain: *const u16,
    domain_len: usize,
    encoded: *const u16,
    encoded_len: usize,
    warnings: u32,
) {
    // This callback runs synchronously; borrowed source spans are used only
    // during NewString and all references belong to the current JNI frame.
    unsafe {
        let result = &mut *context.cast::<Projection>();
        let env = result.env;
        let jni = env_table(env);
        let local_str = if result.original_local.is_null() {
            jni.NewString.unwrap()(env, local, local_len as jint)
        } else {
            result.original_local
        };
        if local_str.is_null() {
            return;
        }
        let encoded_str = if encoded == local {
            local_str
        } else {
            jni.NewString.unwrap()(env, encoded, encoded_len as jint)
        };
        if encoded_str.is_null() {
            return;
        }

        if result.original_local.is_null() {
            let domain_str = jni.NewString.unwrap()(env, domain, domain_len as jint);
            if domain_str.is_null() {
                return;
            }
            let method = jni.GetStaticMethodID.unwrap()(
                env,
                result.owner,
                c"parsed".as_ptr(),
                c"(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Lapp/smallthings/email/core/common/mail/EmailAddress;".as_ptr(),
            );
            if !method.is_null() {
                let args = [
                    jvalue { l: local_str },
                    jvalue { l: domain_str },
                    jvalue { l: encoded_str },
                    jvalue { i: warnings as jint },
                ];
                result.value = jni.CallStaticObjectMethodA.unwrap()(env, result.owner, method, args.as_ptr());
            }
        } else {
            let method = jni.GetStaticMethodID.unwrap()(
                env,
                result.owner,
                c"encoding".as_ptr(),
                c"(Ljava/lang/String;I)Lapp/smallthings/email/core/common/mail/LocalEncoding;".as_ptr(),
            );
            if !method.is_null() {
                let args = [jvalue { l: encoded_str }, jvalue { i: warnings as jint }];
                result.value = jni.CallStaticObjectMethodA.unwrap()(env, result.owner, method, args.as_ptr());
            }
        }
    }
}

unsafe fn fail(env: *mut JNIEnv, owner: jclass, input: jstring, status: u64) {
    unsafe {
        let jni = env_table(env);
        let method = jni.GetStaticMethodID.unwrap()(
            env, owner, c"fail".as_ptr(), c"(Ljava/lang/String;II)V".as_ptr(),
        );
        if !method.is_null() {
            let args = [
                jvalue { l: input },
                jvalue { i: (status >> 32) as jint },
                jvalue { i: status as jint },
            ];
            jni.CallStaticVoidMethodA.unwrap()(env, owner, method, args.as_ptr());
        }
    }
}

unsafe fn with_utf16<T>(
    env: *mut JNIEnv,
    input: jstring,
    use_chars: impl FnOnce(*const u16, usize) -> T,
) -> Option<T> {
    unsafe {
        let jni = env_table(env);
        let len = jni.GetStringLength.unwrap()(env, input) as usize;
        let chars = jni.GetStringChars.unwrap()(env, input, null_mut());
        if chars.is_null() {
            return None;
        }
        let result = use_chars(chars, len);
        jni.ReleaseStringChars.unwrap()(env, input, chars);
        Some(result)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_core_common_mail_MailboxNative_scan(
    env: *mut JNIEnv, _owner: jclass, input: jstring, flags: jint,
) -> jlong {
    unsafe {
        with_utf16(env, input, |chars, len| mail_mailbox_scan_v1(chars, len, flags as u32))
            .unwrap_or(0) as jlong
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_core_common_mail_MailboxNative_parseEscaped(
    env: *mut JNIEnv, owner: jclass, input: jstring, flags: jint,
) -> jobject {
    let mut result = Projection { env, owner, original_local: null_mut(), value: null_mut() };
    unsafe {
        if let Some(status) = with_utf16(env, input, |chars, len| {
            mail_mailbox_parse_v1(chars, len, flags as u32, (&mut result as *mut Projection).cast(), finish)
        }) {
            if status != 0 {
                fail(env, owner, input, status);
            }
        }
    }
    result.value
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_core_common_mail_MailboxNative_format(
    env: *mut JNIEnv, owner: jclass, local: jstring, domain_len: jint,
) -> jobject {
    let mut result = Projection { env, owner, original_local: local, value: null_mut() };
    unsafe {
        if let Some(status) = with_utf16(env, local, |chars, len| {
            mail_mailbox_encode_v1(chars, len, domain_len as usize, (&mut result as *mut Projection).cast(), finish)
        }) {
            if status != 0 {
                fail(env, owner, local, status);
            }
        }
    }
    result.value
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_core_common_mail_MailboxNative_checkDomain(
    env: *mut JNIEnv, owner: jclass, input: jstring,
) {
    unsafe {
        if let Some(status) = with_utf16(env, input, |chars, len| mail_mailbox_domain_v1(chars, len)) {
            if status != 0 {
                fail(env, owner, input, status);
            }
        }
    }
}

macro_rules! validate {
    ($method:ident, $output:ty, $operation:ident) => {
        #[no_mangle]
        pub unsafe extern "system" fn $method(env: *mut JNIEnv, _owner: jclass, input: jstring) -> $output {
            unsafe {
                with_utf16(env, input, |chars, len| $operation(chars, len) as $output).unwrap_or(0)
            }
        }
    };
}

validate!(Java_app_smallthings_email_core_common_mail_MailboxNative_validIdentity, jboolean, mail_mailbox_identity_v1);
validate!(Java_app_smallthings_email_core_common_mail_MailboxNative_account, jint, mail_mailbox_account_v1);
validate!(Java_app_smallthings_email_core_common_mail_MailboxNative_recipient, jint, mail_mailbox_recipient_v1);
