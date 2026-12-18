use core::convert::TryFrom;
use core::ptr::null_mut;
use jni_sys::{jbyte, jbyteArray, jclass, jsize, JNIEnv};
use mail_backend::account_setup::{mail_account_setup_policy_size_v1, mail_account_setup_policy_v1};

use crate::buffers::env_table;

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_compat_feature_onboarding_Onboarding_transitionV1(
    _: *mut JNIEnv, _: jni_sys::jobject, input: jni_sys::jint,
    a: jni_sys::jint, b: jni_sys::jint, flag: jni_sys::jboolean,
) -> jni_sys::jint {
    mail_backend::account_setup::onboarding::transition(input, a, b, flag != 0)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_compat_feature_account_setup_ui_specialfolders_SpecialFoldersPolicy_planV1(
    _: *mut JNIEnv, _: jni_sys::jobject, event: jni_sys::jint, flags: jni_sys::jint,
) -> jni_sys::jint {
    mail_backend::account_setup::special_folders::transition(event, flags)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_feature_account_setup_domain_AccountSetupPolicy_loadV1(
    env: *mut JNIEnv,
    _owner: jclass,
) -> jbyteArray {
    let Ok(size) = jsize::try_from(mail_account_setup_policy_size_v1()) else {
        return null_mut();
    };
    // The backend provides an immutable static table of exactly this size.
    unsafe {
        let jni = env_table(env);
        let bytes = jni.NewByteArray.unwrap()(env, size);
        if !bytes.is_null() {
            jni.SetByteArrayRegion.unwrap()(
                env,
                bytes,
                0,
                size,
                mail_account_setup_policy_v1().cast::<jbyte>(),
            );
        }
        bytes
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_autodiscovery_autoconfig_RealAutoconfigParser_parseV1(
    env: *mut JNIEnv, _: jni_sys::jobject, callback: jni_sys::jobject,
) -> jni_sys::jint {
    unsafe {
        let jni = env_table(env);
        let class = jni.FindClass.unwrap()(env, c"java/util/function/LongUnaryOperator".as_ptr());
        if class.is_null() || callback.is_null() || jni.IsInstanceOf.unwrap()(env, callback, class) == 0 { return -1; }
        let apply = jni.GetMethodID.unwrap()(env, class, c"applyAsLong".as_ptr(), c"(J)J".as_ptr());
        if apply.is_null() { return -1; }
        mail_backend::account_setup::autoconfig::parse(|action| {
            let value = jni.CallLongMethodA.unwrap()(env, callback, apply, &jni_sys::jvalue { j: action });
            (jni.ExceptionCheck.unwrap()(env) == 0).then_some(value)
        })
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_feature_account_setup_ui_autodiscovery_AutoDiscoveryPolicy_loadV1(
    env: *mut JNIEnv, _: jni_sys::jobject,
) -> jni_sys::jintArray {
    use mail_backend::account_setup::discovery::POLICY;
    unsafe {
        let jni = env_table(env);
        let len = POLICY.len() as jsize;
        let array = jni.NewIntArray.unwrap()(env, len);
        if !array.is_null() {
            jni.SetIntArrayRegion.unwrap()(env, array, 0, len, POLICY.as_ptr());
        }
        array
    }
}
