use jni_sys::{jbyteArray, jint, jclass, JNIEnv};
use mail_backend::pop3::listing::{self, Kind::*};
use mail_backend::pop3::{control_line, Response};
use crate::buffers::{env_table, exception_pending};

const WINDOW_LIMIT: jint = 4096;

/// Two 13-bit counts and the next state. Control compacts the window;
/// body output has its own storage. No VM buffer is pinned over I/O.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_store_pop3_Pop3Wire_decodeV1(
    env: *mut JNIEnv, _class: jclass, window: jbyteArray, offset: jint, count: jint,
    state: jint, body: jbyteArray,
) -> jint {
    use Response::*;
    if window.is_null() || offset < 0 || count <= 0 || count > WINDOW_LIMIT { return -1; }
    let jni = unsafe { env_table(env) };
    let size = unsafe { jni.GetArrayLength.unwrap()(env, window) };
    if size > WINDOW_LIMIT || offset > size - count { return -1; }
    if state == -1 && body.is_null() {
        let ptr = unsafe { jni.GetPrimitiveArrayCritical.unwrap()(env, window, core::ptr::null_mut()) };
        if ptr.is_null() { return -1; }
        let (read, written, done) = {
            let frame = unsafe { core::slice::from_raw_parts_mut(ptr.cast::<u8>().add(offset as usize), count as usize) };
            control_line(frame)
        };
        unsafe { jni.ReleasePrimitiveArrayCritical.unwrap()(env, window, ptr, 0); }
        return ((if done { 5 } else { 0 }) << 26) | ((read as jint) << 13) | written as jint;
    }

    let Some(mut response) = [Start, Text, Dot, DotCr].get(state as usize).copied() else { return -1 };
    if body.is_null() || unsafe { jni.GetArrayLength.unwrap()(env, body) } < count { return -1; }
    let mut frame = [0u8; WINDOW_LIMIT as usize];
    unsafe {
        jni.GetByteArrayRegion.unwrap()(env, window, offset, count, frame.as_mut_ptr().cast());
        if exception_pending(env) { return -1; }
    }
    let Some((read, written)) = response.decode(&mut frame[..count as usize]) else { return -1 };
    if written != 0 {
        unsafe {
            jni.SetByteArrayRegion.unwrap()(env, body, 0, written as jint, frame.as_ptr().cast());
            if exception_pending(env) { return -1; }
        }
    }
    ((response as jint) << 26) | ((read as jint) << 13) | written as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_store_pop3_Pop3Wire_listingFrameV1(
    env: *mut JNIEnv, _class: jclass, window: jbyteArray, offset: jint, count: jint,
    rows: jint, room: jint, line: jint,
) -> jni_sys::jlong {
    use listing::Line::*;
    let Some(line) = [Fresh, Erased, Dot, Text].get(line as usize).copied() else { return -1 };
    if window.is_null() || offset < 0 || count <= 0 || count > WINDOW_LIMIT
        || !(1..=listing::ROWS as jint).contains(&rows) || !(0..=listing::BYTES as jint).contains(&room)
    {
        return -1;
    }
    let jni = unsafe { env_table(env) };
    let size = unsafe { jni.GetArrayLength.unwrap()(env, window) };
    if size > WINDOW_LIMIT || offset > size - count { return -1; }
    let ptr = unsafe { jni.GetPrimitiveArrayCritical.unwrap()(env, window, core::ptr::null_mut()) };
    if ptr.is_null() { return -1; }
    let result = listing::frame(
        unsafe { core::slice::from_raw_parts_mut(ptr.cast::<u8>().add(offset as usize), count as usize) },
        line, rows as usize, room as usize,
    );
    unsafe { jni.ReleasePrimitiveArrayCritical.unwrap()(env, window, ptr, 0); }
    result.written as i64 | ((result.used as i64) << 13) | ((result.lines as i64) << 26)
        | ((result.line as i64) << 33) | ((result.done as i64) << 35) | ((result.retract as i64) << 36)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_store_pop3_Pop3Folder_rowsV1(
    env: *mut JNIEnv, _class: jclass, packet: jni_sys::jstring, mode: jint, rows: jni_sys::jintArray,
) -> jint {
    let Some(kind) = [Uids(1, i32::MAX), Sizes, Deletion, Stat, Uid, Size].get(mode as usize).copied()
        else { return -1 };
    if packet.is_null() || rows.is_null() { return -1; }
    let mut result = [0; listing::ROWS * 3];
    unsafe {
        let jni = env_table(env);
        let size = jni.GetStringLength.unwrap()(env, packet);
        let ptr = jni.GetStringChars.unwrap()(env, packet, core::ptr::null_mut());
        if ptr.is_null() { return -1; }
        let parsed = listing::parse(core::slice::from_raw_parts(ptr, size as usize), kind, &mut result);
        jni.ReleaseStringChars.unwrap()(env, packet, ptr);
        publish(env, rows, &result, parsed)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_store_pop3_Pop3Folder_byteRowsV2(
    env: *mut JNIEnv, _class: jclass, packet: jbyteArray, size: jint, mode: jint,
    first: jint, last: jint, rows: jni_sys::jintArray,
) -> jint {
    let Some(kind) = [Uids(first, last), Sizes, Deletion].get(mode as usize).copied() else { return -1 };
    if first < 1 || last < first { return -1; }
    if packet.is_null() || rows.is_null() || size <= 0 { return -1; }
    let mut result = [0; listing::ROWS * 3];
    unsafe {
        let jni = env_table(env);
        if size > jni.GetArrayLength.unwrap()(env, packet) { return -1; }
        // A server can send a very long row. Don't hold a critical VM pin
        // while interpreting the packet, and release before publishing rows.
        let ptr = jni.GetByteArrayElements.unwrap()(env, packet, core::ptr::null_mut());
        if ptr.is_null() { return -1; }
        let parsed = listing::parse(core::slice::from_raw_parts(ptr.cast::<u8>(), size as usize), kind, &mut result);
        jni.ReleaseByteArrayElements.unwrap()(env, packet, ptr, jni_sys::JNI_ABORT);
        publish(env, rows, &result, parsed)
    }
}

unsafe fn publish(
    env: *mut JNIEnv, rows: jni_sys::jintArray, result: &[jint], parsed: Result<usize, listing::Error>,
) -> jint {
    let n = match parsed {
        Ok(n) => n as jint,
        Err(error) => return error as jint,
    };
    unsafe {
        let jni = env_table(env);
        if n * 3 > jni.GetArrayLength.unwrap()(env, rows) { return -1; }
        if n != 0 {
            jni.SetIntArrayRegion.unwrap()(env, rows, 0, n * 3, result.as_ptr());
            if exception_pending(env) { return -1; }
        }
    }
    n
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_store_pop3_Pop3Folder_downloadPlanV1(
    env: *mut JNIEnv, _: jclass,
) -> jni_sys::jintArray {
    use mail_backend::pop3::download::PLAN;
    unsafe {
        let jni = env_table(env);
        let len = PLAN.len() as jint;
        let result = jni.NewIntArray.unwrap()(env, len);
        if !result.is_null() {
            jni.SetIntArrayRegion.unwrap()(env, result, 0, len, PLAN.as_ptr());
        }
        result
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_store_pop3_Pop3Folder_numberedCommandV1(
    env: *mut JNIEnv, _class: jclass, operation: jint, number: jint, lines: jint,
) -> jni_sys::jstring {
    let Some(mut command) = mail_backend::pop3::numbered_command(operation, number, lines) else {
        return core::ptr::null_mut();
    };
    // Only ASCII command verbs, decimal numbers and spaces.
    command.push(0);
    unsafe { env_table(env).NewStringUTF.unwrap()(env, command.as_ptr().cast()) }
}
