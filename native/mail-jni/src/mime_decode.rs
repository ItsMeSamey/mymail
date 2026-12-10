use core::ffi::c_void;
use core::ptr::null_mut;

use jni_sys::{jclass, jmethodID, jobject, jsize, jstring, jvalue, JNIEnv, JNI_ABORT, JNI_FALSE};

extern "C" {
    fn mail_mime_append_chars(output: *mut c_void, chars: *const u16, length: usize);
    fn mail_mime_append_bytes(output: *mut c_void, bytes: *const u8, length: usize);
    fn mail_mime_decode_words_v1(
        chars: *const u16,
        length: usize,
        context: *mut c_void,
        platform_chars: extern "C" fn(
            *mut c_void, *const u16, usize, *const u8, usize, *mut c_void,
        ) -> i32,
        unusual_q: extern "C" fn(*mut c_void, *const u16, usize, *mut c_void) -> bool,
        finish: extern "C" fn(*mut c_void, *const u16, usize),
    );
}

struct Decoder {
    env: *mut JNIEnv,
    owner: jclass,
    message: jobject,
    result: jstring,
    fix: jmethodID,
    text: jmethodID,
    quoted: jmethodID,
}

unsafe fn fits(env: *mut JNIEnv, length: usize) -> bool {
    if length <= jsize::MAX as usize {
        return true;
    }
    unsafe {
        crate::buffers::throw_new(
            env,
            c"java/lang/OutOfMemoryError",
            c"Decoded header exceeds maximum size",
        );
    }
    false
}

extern "C" fn finish(context: *mut c_void, chars: *const u16, length: usize) {
    unsafe {
        let decoder = &mut *context.cast::<Decoder>();
        if fits(decoder.env, length) {
            decoder.result =
                ((**decoder.env).NewString.unwrap())(decoder.env, chars, length as jsize);
        }
    }
}

// A null byte pointer requests the fixed grouping key, including its message
// context. A non-null pointer requests decoding a complete run in that charset.
extern "C" fn platform_chars(
    context: *mut c_void,
    name: *const u16,
    length: usize,
    bytes: *const u8,
    count: usize,
    output: *mut c_void,
) -> i32 {
    unsafe {
        let decoder = &mut *context.cast::<Decoder>();
        let env = decoder.env;
        let jni = &**env;
        if !fits(env, count) || (jni.PushLocalFrame.unwrap())(env, 3) < 0 {
            return -1;
        }

        // Keep the frame cleanup outside the early returns.
        let status = (|| {
            let charset = (jni.NewString.unwrap())(env, name, length as jsize);
            if charset.is_null() {
                return -1;
            }
            let (method, argument) = if bytes.is_null() {
                if decoder.fix.is_null() {
                    decoder.fix = (jni.GetStaticMethodID.unwrap())(
                        env,
                        decoder.owner,
                        c"fixCharset".as_ptr(),
                        c"(Ljava/lang/String;Lapp/smallthings/email/legacy/mail/Message;)Ljava/lang/String;".as_ptr(),
                    );
                }
                if decoder.fix.is_null() {
                    return -1;
                }
                (decoder.fix, decoder.message)
            } else {
                if decoder.text.is_null() {
                    decoder.text = (jni.GetStaticMethodID.unwrap())(
                        env,
                        decoder.owner,
                        c"platformText".as_ptr(),
                        c"(Ljava/lang/String;[B)Ljava/lang/String;".as_ptr(),
                    );
                }
                if decoder.text.is_null() {
                    return -1;
                }
                let data = (jni.NewByteArray.unwrap())(env, count as jsize);
                if data.is_null() {
                    return -1;
                }
                (jni.SetByteArrayRegion.unwrap())(env, data, 0, count as jsize, bytes.cast());
                if (jni.ExceptionCheck.unwrap())(env) != JNI_FALSE {
                    return -1;
                }
                (decoder.text, data)
            };

            let args = [jvalue { l: charset }, jvalue { l: argument }];
            let result = (jni.CallStaticObjectMethodA.unwrap())(
                env, decoder.owner, method, args.as_ptr(),
            );
            if (jni.ExceptionCheck.unwrap())(env) != JNI_FALSE {
                return -1;
            }
            if result.is_null() {
                return 0;
            }
            let size = (jni.GetStringLength.unwrap())(env, result);
            let chars = (jni.GetStringChars.unwrap())(env, result, null_mut());
            if chars.is_null() {
                return -1;
            }
            mail_mime_append_chars(output, chars, size as usize);
            (jni.ReleaseStringChars.unwrap())(env, result, chars);
            1
        })();

        (jni.PopLocalFrame.unwrap())(env, null_mut());
        status
    }
}

extern "C" fn unusual_q(
    context: *mut c_void,
    chars: *const u16,
    length: usize,
    output: *mut c_void,
) -> bool {
    unsafe {
        let decoder = &mut *context.cast::<Decoder>();
        let env = decoder.env;
        let jni = &**env;
        if decoder.quoted.is_null() {
            decoder.quoted = (jni.GetStaticMethodID.unwrap())(
                env,
                decoder.owner,
                c"unusualQuotedWord".as_ptr(),
                c"(Ljava/lang/String;)[B".as_ptr(),
            );
        }
        if decoder.quoted.is_null() || (jni.PushLocalFrame.unwrap())(env, 2) < 0 {
            return false;
        }

        let success = (|| {
            let text = (jni.NewString.unwrap())(env, chars, length as jsize);
            if text.is_null() {
                return false;
            }
            let args = [jvalue { l: text }];
            let data = (jni.CallStaticObjectMethodA.unwrap())(
                env, decoder.owner, decoder.quoted, args.as_ptr(),
            );
            if (jni.ExceptionCheck.unwrap())(env) != JNI_FALSE || data.is_null() {
                return false;
            }
            let size = (jni.GetArrayLength.unwrap())(env, data);
            let bytes = (jni.GetByteArrayElements.unwrap())(env, data, null_mut());
            if bytes.is_null() {
                return false;
            }
            mail_mime_append_bytes(output, bytes.cast(), size as usize);
            (jni.ReleaseByteArrayElements.unwrap())(env, data, bytes, JNI_ABORT);
            true
        })();

        (jni.PopLocalFrame.unwrap())(env, null_mut());
        success
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_DecoderUtil_decodeWords(
    env: *mut JNIEnv,
    owner: jclass,
    body: jstring,
    message: jobject,
) -> jstring {
    unsafe {
        let jni = &**env;
        let length = (jni.GetStringLength.unwrap())(env, body);
        let chars = (jni.GetStringChars.unwrap())(env, body, null_mut());
        if chars.is_null() {
            return null_mut();
        }
        let mut decoder = Decoder {
            env,
            owner,
            message,
            result: null_mut(),
            fix: null_mut(),
            text: null_mut(),
            quoted: null_mut(),
        };
        mail_mime_decode_words_v1(
            chars,
            length as usize,
            (&mut decoder as *mut Decoder).cast(),
            platform_chars,
            unusual_q,
            finish,
        );
        (jni.ReleaseStringChars.unwrap())(env, body, chars);
        decoder.result
    }
}
