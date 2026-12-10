//! The existing IMAP planner JVM boundary, ported from imap_jni.c.
use core::{ffi::c_void, ptr::null_mut};

use jni_sys::{jlong, jlongArray, jobject, jstring, JNIEnv, JNI_ABORT};
use mail_backend::ffi::mail_imap_plan_v1;

use crate::buffers::{env_table, throw_new};

const MAIL_PLAN_OK: i32 = 0;
const MAIL_PLAN_EMPTY: i32 = 1;
const MAIL_PLAN_NO_GROUPS: i32 = 2;
const MAIL_PLAN_TOO_LONG: i32 = 3;
const MAIL_PLAN_OUT_OF_MEMORY: i32 = 4;

struct PlanResult {
    env: *mut JNIEnv,
    value: jstring,
}

unsafe extern "C" fn receive_plan(context: *mut c_void, ascii_z: *const u8) {
    // The planner lends the ASCII NUL-terminated string until this callback
    // returns. NewStringUTF copies it while the current JNI frame is active.
    unsafe {
        let result = &mut *context.cast::<PlanResult>();
        result.value = env_table(result.env).NewStringUTF.unwrap()(result.env, ascii_z.cast());
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapPlanV1(
    env: *mut JNIEnv,
    _owner: jobject,
    input: jlongArray,
    budget: jlong,
) -> jstring {
    unsafe {
        let jni = env_table(env);
        let count = jni.GetArrayLength.unwrap()(env, input);
        let ids = jni.GetLongArrayElements.unwrap()(env, input, null_mut());
        if ids.is_null() {
            return null_mut();
        }

        let mut result = PlanResult { env, value: null_mut() };
        let status = mail_imap_plan_v1(
            ids, count as usize, budget, (&mut result as *mut PlanResult).cast(), receive_plan,
        );
        jni.ReleaseLongArrayElements.unwrap()(env, input, ids, JNI_ABORT);

        match status {
            MAIL_PLAN_OK => return result.value,
            MAIL_PLAN_TOO_LONG => return null_mut(),
            MAIL_PLAN_EMPTY => throw_new(
                env,
                c"java/lang/IllegalArgumentException",
                c"groupIds() must be called with non-empty set of IDs",
            ),
            MAIL_PLAN_NO_GROUPS => throw_new(
                env, c"java/lang/IllegalArgumentException", c"Must have at least one ID",
            ),
            MAIL_PLAN_OUT_OF_MEMORY => throw_new(
                env, c"java/lang/OutOfMemoryError", c"Allocating IMAP command plan",
            ),
            _ => throw_new(
                env, c"java/lang/IllegalStateException", c"Unknown IMAP planner status",
            ),
        }
        null_mut()
    }
}
