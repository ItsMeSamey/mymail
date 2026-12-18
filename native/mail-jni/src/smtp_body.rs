//! One private Java frame: carry line followed by input, overwritten with
//! carry line followed by output. Never retain a JNI buffer or pin it over I/O.
use jni_sys::{jbyteArray, jint, jlong, jobject, JNIEnv, JNI_FALSE};
use mail_backend::smtp::body::{Body, Boundary, LINE};

const BLOCK: usize = 2048;
// A text byte can cost two bytes with transparency; each wrap consumes
// at least two text bytes for its CRLF. Breaks cost <= 2; allow an extra
// pending CR completion and final CRLF.
const FRAME: usize = LINE + 3 * (LINE + BLOCK) + 4;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_SmtpStatusBackend_bodyV2(
    env: *mut JNIEnv,
    _owner: jobject,
    buffer: jbyteArray,
    count: jint,
    cursor: jint,
    mode: jint,
) -> jlong {
    let boundary = match mode {
        0 => Boundary::Chunk,
        1 => Boundary::Flush,
        2 => Boundary::Finish,
        _ => return -1,
    };
    let n = count as usize;
    if buffer.is_null() || n > BLOCK { return -1; }
    let jni = unsafe { crate::buffers::env_table(env) };
    if unsafe { jni.GetArrayLength.unwrap()(env, buffer) } != FRAME as jint { return -1; }
    let mut frame = [0u8; FRAME];
    let mut source = [0u8; BLOCK];
    unsafe {
        jni.GetByteArrayRegion.unwrap()(env, buffer, 0, (LINE + n) as jint, frame.as_mut_ptr().cast());
        if jni.ExceptionCheck.unwrap()(env) != JNI_FALSE { return -1; }
    }
    let (line, output) = frame.split_at_mut(LINE);
    source[..n].copy_from_slice(&output[..n]);
    let Ok(line) = <&mut [u8; LINE]>::try_from(line) else { return -1 };
    let Some(mut body) = Body::resume(line, cursor as u32) else { return -1 };
    let mut used = 0;
    let result = body.encode(&source[..n], boundary, |bytes| {
        let end = used + bytes.len();
        output.get_mut(used..end).ok_or(())?.copy_from_slice(bytes);
        used = end;
        Ok::<_, ()>(())
    });
    if result.is_err() { return -1; }
    let next = body.cursor();
    unsafe {
        jni.SetByteArrayRegion.unwrap()(env, buffer, 0, (LINE + used) as jint, frame.as_ptr().cast());
        if jni.ExceptionCheck.unwrap()(env) != JNI_FALSE { return -1; }
    }
    ((next as jlong) << 32) | used as jlong
}
