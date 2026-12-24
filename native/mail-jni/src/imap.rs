//! The existing IMAP planner JVM boundary, ported from imap_jni.c.
use core::{ffi::c_void, ptr::null_mut};

use jni_sys::{jlong, jlongArray, jobject, jstring, JNIEnv, JNI_ABORT};
use mail_backend::ffi::mail_imap_plan_v1;

use crate::buffers::{env_table, throw_new};

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapFieldsV1(
    env: *mut JNIEnv, _owner: jobject, mode: i32, bits: i32, option: i32,
) -> jstring {
    use mail_backend::imap::fields::{fields, CAPACITY};
    let mut out = [0u8; CAPACITY];
    let Some(text) = fields(mode, bits as u32, option, &mut out) else { return null_mut() };
    // Fields contain only fixed ASCII tokens and decimal digits.
    unsafe { env_table(env).NewStringUTF.unwrap()(env, text.as_ptr()) }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapPageV1(
    _env: *mut JNIEnv, _owner: jobject, remaining: i32, expected: jlong,
    selected: jlong, local: jlong, headers: i32, structures: i32,
) -> i32 {
    mail_backend::imap::search_page::ready(
        remaining, expected, selected, local, headers as u32, structures as u32,
    ).unwrap_or(-1)
}

/// Only a grammar dispatch marker crosses back from Java. A long token
/// cannot name a routing keyword. Never copy arbitrary server messages.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapReadV2(
    env: *mut JNIEnv, _owner: jobject, input: jni_sys::jbyteArray,
    offset: i32, length: i32, word: jstring, tape: jlongArray,
) -> i32 {
    use mail_backend::imap::wire::{reply, WINDOW};
    unsafe {
        let jni = env_table(env);
        if input.is_null() || tape.is_null() || offset < 0 || length <= 0 { return -1; }
        let size = jni.GetArrayLength.unwrap()(env, input);
        let words = jni.GetArrayLength.unwrap()(env, tape) as usize;
        if size as usize > WINDOW || offset > size - length ||
            words < reply::MIN_WORDS || words > isize::MAX as usize / 8 { return -1; }
        let mut name = [0; 16];
        let symbol = if word.is_null() { None } else {
            let Some(token) = control_word(env, word, &mut name) else { return -1 };
            Some(token)
        };
        // Only the bounded transport borrow is critical. The decoder cannot
        // allocate, call back, block or keep a pointer after this invocation.
        let out = jni.GetLongArrayElements.unwrap()(env, tape, null_mut());
        if out.is_null() { return -1; }
        let ptr = jni.GetPrimitiveArrayCritical.unwrap()(env, input, null_mut());
        let n = if ptr.is_null() { -1 } else {
            let buf = core::slice::from_raw_parts_mut(ptr.cast::<u8>().add(offset as usize), length as usize);
            let output = core::slice::from_raw_parts_mut(out, words);
            let n = reply::decode(buf, symbol, output);
            jni.ReleasePrimitiveArrayCritical.unwrap()(env, input, ptr, 0);
            n
        };
        jni.ReleaseLongArrayElements.unwrap()(env, tape, out, 0);
        n
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapPushV1(
    env: *mut JNIEnv, _owner: jobject, rows: jni_sys::jbyteArray, app: jni_sys::jboolean,
    sync: jni_sys::jboolean, online: jni_sys::jboolean, alarm: jni_sys::jboolean, changed: jni_sys::jboolean,
) -> i32 {
    use jni_sys::JNI_TRUE;
    use mail_backend::imap::push::Gates;
    let gates = Gates {
        enabled: app == JNI_TRUE, system_sync: sync == JNI_TRUE, network: online == JNI_TRUE,
        exact_alarms: alarm == JNI_TRUE, network_changed: changed == JNI_TRUE,
    };
    unsafe { push_rows(env, rows, |slots| gates.reconcile(slots) as i32) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapFolderPushV1(
    env: *mut JNIEnv, _owner: jobject, rows: jni_sys::jbyteArray, limit: i32,
) -> i32 {
    unsafe { push_rows(env, rows, |slots| mail_backend::imap::push::folders(limit, slots) as i32) }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapRetryV1(
    _env: *mut JNIEnv, _owner: jobject, reason: i32,
) -> jlong {
    mail_backend::imap::push::retry_ms(reason)
}

unsafe fn push_rows(
    env: *mut JNIEnv, rows: jni_sys::jbyteArray, plan: impl FnOnce(&mut [u8]) -> i32,
) -> i32 {
    unsafe {
        let jni = env_table(env);
        if rows.is_null() { return -1; }
        let size = jni.GetArrayLength.unwrap()(env, rows);
        if size == 0 { return plan(&mut []); }
        let data = jni.GetPrimitiveArrayCritical.unwrap()(env, rows, null_mut());
        if data.is_null() { return -1; }
        let slots = core::slice::from_raw_parts_mut(data.cast::<u8>(), size as usize);
        let service = plan(slots);
        jni.ReleasePrimitiveArrayCritical.unwrap()(env, rows, data, 0);
        service
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapIdleV2(
    env: *mut JNIEnv, _owner: jobject, state: jlongArray, count: i32, armed: jlong, now: jlong, op: jlong,
) -> jlong {
    unsafe {
        let jni = env_table(env);
        if state.is_null() || count < 0 { return -1; }
        let len = jni.GetArrayLength.unwrap()(env, state) as usize;
        if len < 2 || len > isize::MAX as usize / 8 { return -1; }
        let data = jni.GetPrimitiveArrayCritical.unwrap()(env, state, null_mut());
        if data.is_null() { return -1; }
        let frame = core::slice::from_raw_parts_mut(data.cast::<i64>(), len);
        let next = mail_backend::imap::idle::schedule(frame, count as usize, armed, now, op);
        jni.ReleasePrimitiveArrayCritical.unwrap()(env, state, data, 0);
        next.unwrap_or(-1)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapIdleTransitionsV1(
    env: *mut JNIEnv, _owner: jobject,
) -> jni_sys::jbyteArray {
    let table = mail_backend::imap::idle::transitions();
    unsafe {
        let jni = env_table(env);
        let size = table.len() as i32;
        let rows = jni.NewByteArray.unwrap()(env, size);
        if !rows.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, rows, 0, size, table.as_ptr().cast());
        }
        rows
    }
}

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

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapSearchV1(
    env: *mut JNIEnv, _owner: jobject, query: jstring, mode: i32, required: i32, forbidden: i32,
) -> jstring {
    use mail_backend::imap::uid_search;
    unsafe {
        let jni = env_table(env);
        let command = if query.is_null() {
            uid_search::<u16>(None, mode, required as u32, forbidden as u32)
        } else {
            let n = jni.GetStringLength.unwrap()(env, query);
            let chars = jni.GetStringChars.unwrap()(env, query, null_mut());
            if chars.is_null() { return null_mut(); }
            let input = core::slice::from_raw_parts(chars, n as usize);
            let result = uid_search(Some(input), mode, required as u32, forbidden as u32);
            jni.ReleaseStringChars.unwrap()(env, query, chars);
            result
        };
        let Some(command) = command else { return null_mut() };
        let Ok(n) = i32::try_from(command.len()) else { return null_mut() };
        jni.NewString.unwrap()(env, command.as_ptr(), n)
    }
}

/// Keep at most two local refs/borrows live while consuming a response.
/// Do not flatten arbitrarily large UID sets or hold a primitive array pin
/// while acquiring strings. Null leaves an existing JNI exception intact.
unsafe fn receipt_atom<T>(
    env: *mut JNIEnv, atoms: jni_sys::jobjectArray, index: i32,
    visit: impl FnOnce(&[u16]) -> Option<T>,
) -> Option<T> {
    unsafe {
        let jni = env_table(env);
        let text = jni.GetObjectArrayElement.unwrap()(env, atoms, index);
        if text.is_null() { return None; }
        let n = jni.GetStringLength.unwrap()(env, text) as usize;
        let value = if n == 0 || n > isize::MAX as usize / 2 { None } else {
            let raw = jni.GetStringChars.unwrap()(env, text, null_mut());
            if raw.is_null() { None } else {
                let result = visit(core::slice::from_raw_parts(raw, n));
                jni.ReleaseStringChars.unwrap()(env, text, raw);
                result
            }
        };
        jni.DeleteLocalRef.unwrap()(env, text);
        value
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapReceiptV2(
    env: *mut JNIEnv, _owner: jobject, atoms: jni_sys::jobjectArray, facts: jlongArray, bound: jni_sys::jboolean,
) -> jlongArray {
    use mail_backend::imap::copy_uid::Receipt;
    if atoms.is_null() || facts.is_null() { return null_mut(); }
    unsafe {
        let jni = env_table(env);
        let count = jni.GetArrayLength.unwrap()(env, atoms);
        let n = jni.GetArrayLength.unwrap()(env, facts) as usize;
        if count < 2 || count % 2 != 0 || n < (count / 2) as usize || n > isize::MAX as usize / 8 {
            return null_mut();
        }
        let data = jni.GetLongArrayElements.unwrap()(env, facts, null_mut());
        if data.is_null() { return null_mut(); }
        let (epochs, keys) = core::slice::from_raw_parts(data, n).split_at((count / 2) as usize);
        let init = match bound {
            jni_sys::JNI_TRUE => Receipt::new(epochs, Some(keys)),
            jni_sys::JNI_FALSE if keys.is_empty() => Receipt::new(epochs, None),
            _ => None,
        };
        jni.ReleaseLongArrayElements.unwrap()(env, facts, data, JNI_ABORT);
        let Some(mut receipt) = init else { return null_mut() };
        for i in (0..count).step_by(2) {
            let step = receipt_atom(env, atoms, i, |source| {
                receipt_atom(env, atoms, i + 1, |target| receipt.accept(source, target))
            });
            let Some(next) = step else { return null_mut() };
            receipt = next;
        }
        let Some(words) = receipt.finish() else { return null_mut() };
        let Ok(n) = i32::try_from(words.len()) else { return null_mut() };
        let output = jni.NewLongArray.unwrap()(env, n);
        if !output.is_null() {
            jni.SetLongArrayRegion.unwrap()(env, output, 0, n, words.as_ptr().cast());
        }
        output
    }
}

/// This fixed vocabulary needs at most fourteen UTF-16 units. Discard
/// oversize values instead of acquiring or copying a full server field.
unsafe fn control_word<'a>(
    env: *mut JNIEnv, field: jstring, buf: &'a mut [u16; 16],
) -> Option<&'a [u16]> {
    if field.is_null() { return Some(&[]); }
    unsafe {
        let jni = env_table(env);
        let n = jni.GetStringLength.unwrap()(env, field) as usize;
        if n == 0 || n > buf.len() { return Some(&[]); }
        jni.GetStringRegion.unwrap()(env, field, 0, n as i32, buf.as_mut_ptr());
        if crate::buffers::exception_pending(env) { return None; }
        Some(&buf[..n])
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapReplyV1(
    env: *mut JNIEnv, _owner: jobject, head: jstring, key: jstring, tagged: jni_sys::jboolean,
    length: i32, children: i32, third: i32, value: jlong,
) -> i32 {
    use mail_backend::imap::replies::Shape;
    let mut a = [0; 16];
    let mut b = [0; 16];
    unsafe {
        let Some(head) = control_word(env, head, &mut a) else { return 0 };
        let Some(key) = control_word(env, key, &mut b) else { return 0 };
        Shape { head, key, tagged: tagged == jni_sys::JNI_TRUE, length, children, third, value }.inspect()
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapCommandV1(
    env: *mut JNIEnv, _owner: jobject, kind: i32, a: i32, b: i32, text: jstring,
) -> jstring {
    use mail_backend::imap::commands::{command, Error};
    unsafe {
        let jni = env_table(env);
        let result = if text.is_null() {
            command(kind, a, b, &[])
        } else {
            let n = jni.GetStringLength.unwrap()(env, text) as usize;
            if n > isize::MAX as usize / 2 {
                Err(Error::Capacity)
            } else {
                let raw = jni.GetStringChars.unwrap()(env, text, null_mut());
                if raw.is_null() { return null_mut(); }
                let result = command(kind, a, b, core::slice::from_raw_parts(raw, n));
                jni.ReleaseStringChars.unwrap()(env, text, raw);
                result
            }
        };
        match result {
            Ok(Some(command)) if command.len() <= i32::MAX as usize => {
                jni.NewString.unwrap()(env, command.as_ptr(), command.len() as i32)
            }
            Ok(None) => null_mut(),
            Err(Error::Invalid) => {
                throw_new(env, c"java/lang/IllegalArgumentException", c"Invalid IMAP request");
                null_mut()
            }
            _ => {
                throw_new(env, c"java/lang/OutOfMemoryError", c"Allocating IMAP request");
                null_mut()
            }
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapEffectV1(
    _env: *mut JNIEnv, _owner: jobject, phase: i32, first: jni_sys::jboolean, second: jni_sys::jboolean,
) -> i32 {
    mail_backend::imap::commands::effect(phase, first == jni_sys::JNI_TRUE, second == jni_sys::JNI_TRUE)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapFetchV1(
    env: *mut JNIEnv, _owner: jobject, op: i32, a: i32, b: i32, head: jstring, detail: jstring,
) -> i32 {
    let mut first = [0; 16];
    let mut second = [0; 16];
    unsafe {
        // Only bare origin syntax can exceed the keyword buffer. Borrow its
        // UTF-16 units without a second substring or a long-lived JNI ref.
        if op == 5 && !head.is_null() {
            let jni = env_table(env);
            let n = jni.GetStringLength.unwrap()(env, head) as usize;
            if n > isize::MAX as usize / 2 { return -1; }
            if n > first.len() {
                let raw = jni.GetStringChars.unwrap()(env, head, null_mut());
                if raw.is_null() { return -1; }
                let result = mail_backend::imap::fetch::atom(core::slice::from_raw_parts(raw, n));
                jni.ReleaseStringChars.unwrap()(env, head, raw);
                return result;
            }
        }
        let Some(head) = control_word(env, head, &mut first) else { return -1 };
        let Some(detail) = control_word(env, detail, &mut second) else { return -1 };
        mail_backend::imap::fetch::step(op, a, b, head, detail)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapFetchExchangePlansV1(
    env: *mut JNIEnv, _owner: jobject,
) -> jni_sys::jbyteArray {
    use mail_backend::imap::fetch::EXCHANGE_PLAN;
    unsafe {
        let jni = env_table(env);
        let len = EXCHANGE_PLAN.len() as i32;
        let result = jni.NewByteArray.unwrap()(env, len);
        if !result.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, result, 0, len, EXCHANGE_PLAN.as_ptr().cast());
        }
        result
    }
}

/// One crossing per page, no input pin and at most one live UID-array
/// reference. A pending JVM exception always wins over an adapter failure.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_imapResultsV1(
    env: *mut JNIEnv, _owner: jobject, mode: i32, base: i32, count: i32, last: jni_sys::jboolean,
    data: jlongArray, rows: jni_sys::jobjectArray,
) -> i32 {
    use crate::buffers::exception_pending;
    use mail_backend::imap::search_result::{project, HEADER, PAGE, WORDS};
    if data.is_null() || !(0..=PAGE as i32).contains(&count) { return -1; }
    let n = HEADER + count as usize * 2;
    let mut packet = [0i64; WORDS];
    unsafe {
        let jni = env_table(env);
        if jni.GetArrayLength.unwrap()(env, data) < n as i32 ||
            (!rows.is_null() && jni.GetArrayLength.unwrap()(env, rows) < count) {
            return -1;
        }
        jni.GetLongArrayRegion.unwrap()(env, data, 0, n as i32, packet.as_mut_ptr());
        if exception_pending(env) { return -1; }
        let mut active: jlongArray = null_mut();
        let mut available = 0;
        let result = project(mode, base, last == jni_sys::JNI_TRUE, &mut packet[..n], |i, offset, out| {
            if rows.is_null() { return false; }
            if offset == 0 {
                if !active.is_null() { jni.DeleteLocalRef.unwrap()(env, active); }
                active = jni.GetObjectArrayElement.unwrap()(env, rows, i as i32);
                if active.is_null() { return false; }
                available = jni.GetArrayLength.unwrap()(env, active);
            }
            if offset > available - out.len() as i32 { return false; }
            jni.GetLongArrayRegion.unwrap()(env, active, offset, out.len() as i32, out.as_mut_ptr());
            !exception_pending(env)
        });
        if !active.is_null() { jni.DeleteLocalRef.unwrap()(env, active); }
        if let Err(error) = result { return error as i32; }
        jni.SetLongArrayRegion.unwrap()(env, data, 0, HEADER as i32, packet.as_ptr());
        0
    }
}

// The streams stay local to this synchronous invocation on the account worker.
// Propagate pending Java IOExceptions without calling further JNI operations.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MailBackend_discoverImapV1(
    env: *mut JNIEnv, _owner: jobject, input: jobject, output: jobject, detailed: jni_sys::jboolean,
) -> jni_sys::jobjectArray {
    use jni_sys::jvalue;
    use crate::buffers::exception_pending;
    unsafe {
        let j = env_table(env);
        let input_type = j.GetObjectClass.unwrap()(env, input);
        if input_type.is_null() { return null_mut(); }
        let output_type = j.GetObjectClass.unwrap()(env, output);
        if output_type.is_null() { return null_mut(); }
        let read = j.GetMethodID.unwrap()(env, input_type, c"read".as_ptr(), c"([B)I".as_ptr());
        if read.is_null() { return null_mut(); }
        let write = j.GetMethodID.unwrap()(env, output_type, c"write".as_ptr(), c"([B)V".as_ptr());
        if write.is_null() { return null_mut(); }
        let flush = j.GetMethodID.unwrap()(env, output_type, c"flush".as_ptr(), c"()V".as_ptr());
        if flush.is_null() { return null_mut(); }
        let buffer = j.NewByteArray.unwrap()(env, 8192);
        if buffer.is_null() { return null_mut(); }
        let rows = mail_backend::pimalaya::discover(detailed != 0, |dest| {
            let n = j.CallIntMethodA.unwrap()(env, input, read, [jvalue { l: buffer }].as_ptr());
            if exception_pending(env) || n <= 0 || n as usize > dest.len() { return None; }
            j.GetByteArrayRegion.unwrap()(env, buffer, 0, n, dest.as_mut_ptr().cast());
            (!exception_pending(env)).then_some(n as usize)
        }, |command| {
            let n = i32::try_from(command.len()).ok()?;
            let bytes = j.NewByteArray.unwrap()(env, n);
            if bytes.is_null() { return None; }
            j.SetByteArrayRegion.unwrap()(env, bytes, 0, n, command.as_ptr().cast());
            if exception_pending(env) { return None; }
            j.CallVoidMethodA.unwrap()(env, output, write, [jvalue { l: bytes }].as_ptr());
            if exception_pending(env) { return None; }
            j.CallVoidMethodA.unwrap()(env, output, flush, core::ptr::null());
            (!exception_pending(env)).then_some(())
        });
        let Some(rows) = rows else { return null_mut() };
        let class = j.FindClass.unwrap()(env,c"java/lang/String".as_ptr());
        if class.is_null() { return null_mut(); }
        let result = j.NewObjectArray.unwrap()(env,rows.len() as i32,class,null_mut());
        if result.is_null() { return null_mut(); }
        for (index,text) in rows.iter().enumerate() {
            let units:Vec<_> = text.encode_utf16().collect();
            let value = j.NewString.unwrap()(env,units.as_ptr(),units.len() as i32);
            if value.is_null() { return null_mut(); }
            j.SetObjectArrayElement.unwrap()(env,result,index as i32,value);
            j.DeleteLocalRef.unwrap()(env,value);
            if exception_pending(env) { return null_mut(); }
        }
        result
    }
}
