use core::{ffi::c_void, ptr::null_mut};
use jni_sys::{jclass, jint, jmethodID, jstring, jvalue, JNIEnv, JNI_TRUE};

use crate::buffers::{env_table, exception_pending, throw_new};

extern "C" {
    fn mail_mime_params_v1(
        input: *const u16,
        len: usize,
        mode: i32,
        context: *mut c_void,
        supports: unsafe extern "C" fn(*mut c_void, *const u16, usize) -> bool,
        finish: unsafe extern "C" fn(*mut c_void, *const u16, usize, i32),
    );
}

struct ParseContext {
    env: *mut JNIEnv,
    owner: jclass,
    supports: jmethodID,
    result: jstring,
}

unsafe extern "C" fn charset_supported(context: *mut c_void, chars: *const u16, len: usize) -> bool {
    // The backend only invokes callbacks during mail_mime_params_v1.
    unsafe {
        let ctx = &mut *context.cast::<ParseContext>();
        let env = ctx.env;
        if exception_pending(env) {
            return false;
        }

        let jni = env_table(env);
        if ctx.supports.is_null() {
            ctx.supports = jni.GetStaticMethodID.unwrap()(
                env,
                ctx.owner,
                c"supportsCharset".as_ptr(),
                c"(Ljava/lang/String;)Z".as_ptr(),
            );
            if ctx.supports.is_null() {
                return false;
            }
        }

        let name = jni.NewString.unwrap()(env, chars, len as jint);
        if name.is_null() {
            return false;
        }
        let args = [jvalue { l: name }];
        let result = jni.CallStaticBooleanMethodA.unwrap()(
            env, ctx.owner, ctx.supports, args.as_ptr(),
        );
        jni.DeleteLocalRef.unwrap()(env, name);
        result == JNI_TRUE
    }
}

unsafe extern "C" fn finish(
    context: *mut c_void,
    chars: *const u16,
    len: usize,
    error_index: i32,
) {
    unsafe {
        let ctx = &mut *context.cast::<ParseContext>();
        let env = ctx.env;
        if exception_pending(env) {
            return;
        }
        if len > jint::MAX as usize {
            throw_new(
                env,
                c"java/lang/OutOfMemoryError",
                c"MIME header result exceeds the maximum string size",
            );
            return;
        }

        let jni = env_table(env);
        let result = jni.NewString.unwrap()(env, chars, len as jint);
        if result.is_null() || error_index < 0 {
            ctx.result = result;
            return;
        }

        let fail = jni.GetStaticMethodID.unwrap()(
            env,
            ctx.owner,
            c"fail".as_ptr(),
            c"(Ljava/lang/String;I)V".as_ptr(),
        );
        if !fail.is_null() {
            let args = [jvalue { l: result }, jvalue { i: error_index }];
            jni.CallStaticVoidMethodA.unwrap()(env, ctx.owner, fail, args.as_ptr());
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeParameterDecoder_parse(
    env: *mut JNIEnv,
    owner: jclass,
    input: jstring,
    mode: jint,
) -> jstring {
    unsafe {
        let jni = env_table(env);
        let len = jni.GetStringLength.unwrap()(env, input);
        let chars = jni.GetStringChars.unwrap()(env, input, null_mut());
        if chars.is_null() {
            return null_mut();
        }

        let mut ctx = ParseContext {
            env,
            owner,
            supports: null_mut(),
            result: null_mut(),
        };
        mail_mime_params_v1(
            chars,
            len as usize,
            mode,
            (&mut ctx as *mut ParseContext).cast(),
            charset_supported,
            finish,
        );
        jni.ReleaseStringChars.unwrap()(env, input, chars);
        ctx.result
    }
}
