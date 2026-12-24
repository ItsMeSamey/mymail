use core::ffi::c_void;
use core::ptr::null_mut;

use jni_sys::{jclass, jmethodID, jobject, jsize, jstring, jvalue, JNIEnv, JNI_FALSE};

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
        let text = core::slice::from_raw_parts(chars, length);
        match mail_backend::message_domain::transfer::recover_q_word(text) {
            Ok(bytes) => {
                mail_mime_append_bytes(output, bytes.as_ptr(), bytes.len());
                true
            }
            Err(_) => {
                crate::buffers::throw_new(decoder.env, c"java/lang/OutOfMemoryError", c"Cannot decode MIME word");
                false
            }
        }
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
        // Preserve platform-specific Japanese carrier mappings and unmatched JVM
        // surrogates. Standard RFC 2047 display text uses the same codec as Qt.
        let raw = core::slice::from_raw_parts(chars, length as usize);
        if let Ok(header) = String::from_utf16(raw) {
            let carrier = header.split("=?").skip(1).any(|word| {
                let label = word.split('?').next().unwrap_or_default().to_ascii_lowercase();
                label.contains("jis") || label.contains("2022-jp") || label.starts_with("x-")
            });
            if !carrier {
                (jni.ReleaseStringChars.unwrap())(env, body, chars);
                let decoded = mail_backend::message_domain::header_words::decode(&header);
                let units: Vec<u16> = decoded.encode_utf16().collect();
                if !fits(env, units.len()) { return null_mut(); }
                return (jni.NewString.unwrap())(env, units.as_ptr(), units.len() as jsize);
            }
        }
        let mut decoder = Decoder {
            env,
            owner,
            message,
            result: null_mut(),
            fix: null_mut(),
            text: null_mut(),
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

// A decoded String can contain unmatched surrogate units. Keep JNI UTF-16
// intact rather than round-tripping through modified UTF-8 or Rust String.
pub(crate) unsafe fn with_text<T>(env: *mut JNIEnv, value: jstring, fallback: T,
                       f: impl FnOnce(&[u16]) -> T) -> T {
    if value.is_null() { return fallback; }
    unsafe {
        let jni = &**env;
        let len = (jni.GetStringLength.unwrap())(env, value);
        let units = (jni.GetStringChars.unwrap())(env, value, null_mut());
        if units.is_null() { return fallback; }
        let result = f(core::slice::from_raw_parts(units, len as usize));
        (jni.ReleaseStringChars.unwrap())(env, value, units);
        result
    }
}

mod charset_policy;

unsafe fn import_iphone(env: *mut JNIEnv, value: jstring) -> jstring {
    unsafe {
        with_text(env, value, null_mut(), |units| {
            match mail_backend::mail_jis::import_utf16(units) {
                Ok(None) => value,
                Ok(Some(out)) if fits(env, out.len()) =>
                    ((**env).NewString.unwrap())(env, out.as_ptr(), out.len() as jsize),
                Ok(Some(_)) => null_mut(),
                Err(_) => {
                    crate::buffers::throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot map carrier text");
                    null_mut()
                }
            }
        })
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_CharsetSupport_shiftBlock(
    env: *mut JNIEnv, _owner: jclass, bytes: jni_sys::jbyteArray, count: jsize,
    state: jni_sys::jintArray,
) -> jni_sys::jboolean {
    unsafe {
        let jni = &**env;
        let mut block = [0u8; 4096];
        if count < 0 || count as usize > block.len() || bytes.is_null() || state.is_null() {
            crate::buffers::throw_new(env, c"java/lang/IllegalArgumentException", c"Invalid JIS block");
            return JNI_FALSE;
        }
        let mut mode = 0i32;
        jni.GetIntArrayRegion.unwrap()(env, state, 0, 1, &mut mode);
        if crate::buffers::exception_pending(env) { return JNI_FALSE; }
        jni.GetByteArrayRegion.unwrap()(env, bytes, 0, count, block.as_mut_ptr().cast());
        if crate::buffers::exception_pending(env) { return JNI_FALSE; }
        let result = mail_backend::mail_iso2022::convert(&mut block[..count as usize], mode as u8);
        if result.written > 0 {
            jni.SetByteArrayRegion.unwrap()(env, bytes, 0, result.written as jsize, block.as_ptr().cast());
            if crate::buffers::exception_pending(env) { return JNI_FALSE; }
        }
        let progress = [i32::from(result.mode), result.read as i32, result.written as i32];
        jni.SetIntArrayRegion.unwrap()(env, state, 0, 3, progress.as_ptr());
        result.malformed as jni_sys::jboolean
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeMessage_dateMillis(
    env: *mut JNIEnv, _owner: jclass, value: jstring,
) -> jni_sys::jlong {
    use mail_backend::message_domain::date::parse_date_header;
    unsafe {
        with_text(env, value, i64::MIN, |units| {
            // Syntax is ASCII. High units are opaque in comments and must
            // not alias ASCII punctuation elsewhere. Avoid heap work for
            // the usual short Date field.
            let mut short = [0u8; 128];
            let mut long = Vec::new();
            let bytes = if units.len() <= short.len() {
                &mut short[..units.len()]
            } else {
                if long.try_reserve_exact(units.len()).is_err() {
                    crate::buffers::throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot read date");
                    return i64::MIN;
                }
                long.resize(units.len(), 0u8);
                long.as_mut_slice()
            };
            for (out, &unit) in bytes.iter_mut().zip(units) { *out = unit.min(128) as u8; }
            parse_date_header(bytes).unwrap_or(i64::MIN)
        })
    }
}
