use core::convert::TryFrom;
use core::ptr::null_mut;
use jni_sys::{jbyte, jbyteArray, jclass, jsize, JNIEnv};
use mail_backend::account_setup::{mail_account_setup_policy_size_v1, mail_account_setup_policy_v1};

use crate::buffers::env_table;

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
