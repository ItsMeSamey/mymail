//! Exception handling shared by the existing JNI adapters.

use core::ffi::CStr;
use jni_sys::{JNI_FALSE, JNIEnv, JNINativeInterface_};

/// # Safety
/// The current thread must own the live JNI environment for the returned borrow.
pub(crate) unsafe fn env_table<'a>(env: *mut JNIEnv) -> &'a JNINativeInterface_ {
    unsafe { &**env }
}

/// # Safety
/// The current thread must own the live JNI environment.
pub(crate) unsafe fn exception_pending(env: *mut JNIEnv) -> bool {
    unsafe { env_table(env).ExceptionCheck.unwrap()(env) != JNI_FALSE }
}

/// Leaves an existing exception untouched, including an exception from class lookup.
///
/// # Safety
/// The current thread must own the live JNI environment. Both strings must use
/// JNI modified UTF-8 (ASCII is sufficient for exception classes and messages here).
pub(crate) unsafe fn throw_new(env: *mut JNIEnv, class: &CStr, message: &CStr) {
    unsafe {
        if exception_pending(env) {
            return;
        }
        let jni = env_table(env);
        let class = jni.FindClass.unwrap()(env, class.as_ptr());
        if !class.is_null() {
            jni.ThrowNew.unwrap()(env, class, message.as_ptr());
            jni.DeleteLocalRef.unwrap()(env, class);
        }
    }
}
