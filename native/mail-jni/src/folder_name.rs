//! JVM bridge for the modified UTF-7 mailbox-name codec.

use core::{ffi::c_void, ptr::null_mut};

use jni_sys::{jboolean, jobject, jstring, JNIEnv, JNI_TRUE};

use crate::buffers::{env_table, throw_new};

extern "C" {
    fn mail_imap_folder_name_v1(
        name: *const u16,
        count: usize,
        encode_name: bool,
        context: *mut c_void,
        receive: unsafe extern "C" fn(*mut c_void, *const u16, i32),
    ) -> i32;
}

struct NameResult {
    env: *mut JNIEnv,
    value: jstring,
}

unsafe extern "C" fn receive_name(context: *mut c_void, name: *const u16, count: i32) {
    // The codec calls back synchronously with its live UTF-16 output.
    unsafe {
        let result = &mut *context.cast::<NameResult>();
        result.value = env_table(result.env).NewString.unwrap()(result.env, name, count);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ImapFolderNameBackend_convert(
    env: *mut JNIEnv,
    _owner: jobject,
    name: jstring,
    encode_name: jboolean,
) -> jstring {
    unsafe {
        let jni = env_table(env);
        let count = jni.GetStringLength.unwrap()(env, name);
        if count == 0 {
            return name;
        }

        let input = jni.GetStringChars.unwrap()(env, name, null_mut());
        if input.is_null() {
            return null_mut();
        }

        let mut result = NameResult { env, value: null_mut() };
        let status = mail_imap_folder_name_v1(
            input,
            count as usize,
            encode_name == JNI_TRUE,
            (&mut result as *mut NameResult).cast(),
            receive_name,
        );
        jni.ReleaseStringChars.unwrap()(env, name, input);

        match status {
            0 => result.value,
            1 => name,
            2 => null_mut(),
            _ => {
                throw_new(
                    env,
                    c"java/lang/OutOfMemoryError",
                    c"Converting IMAP mailbox name",
                );
                null_mut()
            }
        }
    }
}
