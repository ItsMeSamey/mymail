//! Use array regions, not a pinned or copied whole attachment. A single JNI
//! call covers a whole write; the Java sink is invoked only after committing.
use jni_sys::{jboolean, jbyteArray, jclass, jint, jintArray, JNIEnv, JNI_ABORT, JNI_FALSE};
use crate::buffers::{env_table, exception_pending, throw_new};

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_filter_Base64_transferV2(
    env: *mut JNIEnv, _owner: jclass, input: jbyteArray, mut offset: jint, mut length: jint,
    reuse: jbyteArray, state: jintArray, encode: jboolean, width: jint, separator: jbyteArray,
) -> jbyteArray {
    use core::ptr::null_mut;
    unsafe {
        let jni = env_table(env);
        if state.is_null() || (length > 0 && input.is_null()) {
            throw_new(env, c"java/lang/IllegalArgumentException", c"Missing MIME transfer array");
            return null_mut();
        }
        let mut snapshot = [0i32; 3];
        jni.GetIntArrayRegion.unwrap()(env, state, 0, 3, snapshot.as_mut_ptr());
        if exception_pending(env) { return null_mut(); }
        // A Java write may feed a prior sink buffer back as input. The
        // adapter never offers that array for reuse on the same call.
        let available = if reuse.is_null() { -1 } else { jni.GetArrayLength.unwrap()(env, reuse) };
        let size = if separator.is_null() { 2 } else { jni.GetArrayLength.unwrap()(env, separator) };
        let Some(capacity) = mail_backend::mime_transfer::transfer_capacity(
            &snapshot, encode != JNI_FALSE, width, size, length, available,
        ) else {
            throw_new(env, c"java/lang/OutOfMemoryError", c"MIME transfer too large");
            return null_mut();
        };
        let output = if capacity == available { reuse } else {
            let array = jni.NewByteArray.unwrap()(env, capacity);
            if array.is_null() {
                throw_new(env, c"java/lang/OutOfMemoryError", c"MIME output allocation");
                return null_mut();
            }
            array
        };
        let custom = !separator.is_null() && size != 0;
        let mut elements = null_mut();
        let sep = if custom {
            if jni.IsSameObject.unwrap()(env, separator, output) != JNI_FALSE {
                throw_new(env, c"java/lang/IllegalArgumentException", c"Aliased MIME separator");
                return null_mut();
            }
            elements = jni.GetByteArrayElements.unwrap()(env, separator, null_mut());
            if elements.is_null() {
                throw_new(env, c"java/lang/OutOfMemoryError", c"MIME separator unavailable");
                return null_mut();
            }
            core::slice::from_raw_parts(elements.cast::<u8>(), size as usize)
        } else if separator.is_null() { b"\r\n".as_slice() } else { &[] };
        let result = (|| {
            let mut source = [0u8; 8192];
            let mut staged = [0u8; 11232];
            let mut pending = 0usize;
            let mut written = 0i32;
            let mut flush = |bytes: &[u8]| -> Option<()> {
                let count = i32::try_from(bytes.len()).ok()?;
                let next = written.checked_add(count)?;
                jni.SetByteArrayRegion.unwrap()(env, output, written, count, bytes.as_ptr().cast());
                if exception_pending(env) { return None; }
                written = next;
                Some(())
            };
            loop {
                let n = length.clamp(0, source.len() as i32);
                if n > 0 {
                    jni.GetByteArrayRegion.unwrap()(env, input, offset, n, source.as_mut_ptr().cast());
                    if exception_pending(env) { return None; }
                }
                mail_backend::mime_transfer::transfer(&mut snapshot, encode != JNI_FALSE, width, sep,
                    &source[..n as usize], length < 0, |bytes| {
                        if bytes.len() > staged.len() - pending {
                            if pending != 0 { flush(&staged[..pending])?; pending = 0; }
                            if bytes.len() > staged.len() { return flush(bytes); }
                        }
                        staged[pending..pending + bytes.len()].copy_from_slice(bytes);
                        pending += bytes.len();
                        Some(())
                    })?;
                if length <= n || snapshot[1] < 0 { break; }
                offset = offset.checked_add(n)?;
                length -= n;
            }
            if pending != 0 { flush(&staged[..pending])?; }
            let receipt = [snapshot[0], snapshot[1], snapshot[2], written];
            jni.SetIntArrayRegion.unwrap()(env, state, 0, 4, receipt.as_ptr());
            if exception_pending(env) { return None; }
            Some(output)
        })();
        if custom { jni.ReleaseByteArrayElements.unwrap()(env, separator, elements, JNI_ABORT); }
        result.unwrap_or_else(|| {
            throw_new(env, c"java/lang/IllegalStateException", c"Invalid MIME transfer state");
            null_mut()
        })
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_TextBody_sizeV1(
    env: *mut JNIEnv, _: jclass, text: jni_sys::jstring, quote: jboolean, replacement: jbyteArray,
) -> jni_sys::jlong {
    let jni = env_table(env);
    if text.is_null() {
        throw_new(env, c"java/lang/NullPointerException", c"Missing text body");
        return 0;
    }
    let units = jni.GetStringLength.unwrap()(env, text);
    let mut profile = [0u8; 4];
    let n = if replacement.is_null() { -1 } else { jni.GetArrayLength.unwrap()(env, replacement) };
    if !(0..=profile.len() as jint).contains(&n) {
        throw_new(env, c"java/lang/IllegalArgumentException", c"Invalid Java UTF-8 replacement");
        return 0;
    }
    jni.GetByteArrayRegion.unwrap()(env, replacement, 0, n, profile.as_mut_ptr().cast());
    if exception_pending(env) { return 0; }
    let size = mail_backend::mime_transfer::text_size::measure(units as usize, quote != JNI_FALSE, &profile[..n as usize], |at, chunk| {
        jni.GetStringRegion.unwrap()(env, text, at as jint, chunk.len() as jint, chunk.as_mut_ptr());
        (!exception_pending(env)).then_some(())
    });
    match size.and_then(|n| i64::try_from(n).ok()) {
        Some(n) => n,
        None => {
            throw_new(env, c"java/lang/IllegalStateException", c"Cannot get size for encoding!");
            0
        }
    }
}

// The size-only path accepts the whole source but never pins its array or
// allocates encoded output on the Java heap. Writes are bounded one block
// at a time; only the Java caller can publish to its OutputStream.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_filter_SignSafeOutputStream_convert(
    env: *mut JNIEnv, _owner: jclass, input: jbyteArray, mut offset: jint, mut length: jint,
    output: jbyteArray, state: jintArray, quote: jboolean, safe: jboolean, finish: jboolean,
) -> jni_sys::jlong {
    use mail_backend::mime_transfer::quoted::{block, INPUT, OUTPUT};
    unsafe {
        let jni = env_table(env);
        let mut snapshot = [0i32; 3];
        let result = (|| {
            if length < 0 || offset < 0 || (length > 0 && input.is_null()) { return None; }
            if !output.is_null() {
                if length as usize > INPUT || state.is_null() { return None; }
                jni.GetIntArrayRegion.unwrap()(env, state, 0, 3, snapshot.as_mut_ptr());
                if exception_pending(env) { return None; }
            }
            let mut bytes = [0u8; INPUT];
            let mut encoded = [0u8; OUTPUT];
            let mut total = 0i64;
            loop {
                let count = length.min(INPUT as i32);
                if count != 0 {
                    jni.GetByteArrayRegion.unwrap()(env, input, offset, count, bytes.as_mut_ptr().cast());
                    if exception_pending(env) { return None; }
                }
                let n = block(&mut snapshot, &bytes[..count as usize], &mut encoded,
                    quote != JNI_FALSE, safe != JNI_FALSE, count == length && finish != JNI_FALSE)?;
                total += n as i64;
                if !output.is_null() {
                    if n > 0 {
                        jni.SetByteArrayRegion.unwrap()(env, output, 0, n as i32, encoded.as_ptr().cast());
                        if exception_pending(env) { return None; }
                    }
                    jni.SetIntArrayRegion.unwrap()(env, state, 0, 3, snapshot.as_ptr());
                }
                if count == length { return Some(total); }
                offset = offset.checked_add(count)?;
                length -= count;
            }
        })();
        result.unwrap_or_else(|| {
            throw_new(env, c"java/io/IOException", c"Invalid quoted body transfer");
            0
        })
    }
}
