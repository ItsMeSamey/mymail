//! Synchronous Android adapter. The public BiFunction executes fixed backend
//! statements against the caller's managed database on this same thread.
use crate::buffers::{env_table, exception_pending, throw_new};
use core::ptr::null_mut;
use jni_sys::{jclass, jlong, jlongArray, jmethodID, jobject, jstring, jvalue, JNIEnv};
use mail_backend::thread_store::{self, Arg, Transaction};
use std::ffi::CString;
#[path = "part_lifetime.rs"]
mod part_lifetime;

struct Bridge {
    env: *mut JNIEnv,
    target: jobject,
    apply: jmethodID,
    string: jclass,
    longs: jclass,
}

impl Bridge {
    unsafe fn new(env: *mut JNIEnv, target: jobject) -> Option<Self> {
        if target.is_null() { return None; }
        let jni = env_table(env);
        let class = jni.FindClass.unwrap()(env, c"java/util/function/BiFunction".as_ptr());
        if class.is_null() || jni.IsInstanceOf.unwrap()(env, target, class) == 0 { return None; }
        let apply = jni.GetMethodID.unwrap()(env, class, c"apply".as_ptr(),
            c"(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;".as_ptr());
        if apply.is_null() { return None; }
        let string = jni.FindClass.unwrap()(env, c"java/lang/String".as_ptr());
        if string.is_null() { return None; }
        let longs = jni.FindClass.unwrap()(env, c"[J".as_ptr());
        if longs.is_null() { return None; }
        Some(Self { env, target, apply, string, longs })
    }

    unsafe fn invoke(&mut self, sql: &str, args: &[Arg<'_>]) -> Option<Vec<i64>> {
        let env = self.env;
        let jni = env_table(env);
        let command = CString::new(sql).ok()?;
        let text = jni.NewStringUTF.unwrap()(env, command.as_ptr());
        if text.is_null() { return None; }
        let bindings = jni.NewObjectArray.unwrap()(env, args.len().try_into().ok()?, self.string, null_mut());
        if bindings.is_null() { return None; }
        for (i, arg) in args.iter().enumerate() {
            let item = match arg {
                Arg::Header(units) => jni.NewString.unwrap()(env, units.as_ptr(), units.len().try_into().ok()?),
                Arg::Number(id) => {
                    let number = CString::new(id.to_string()).ok()?;
                    jni.NewStringUTF.unwrap()(env, number.as_ptr())
                }
            };
            if item.is_null() { return None; }
            jni.SetObjectArrayElement.unwrap()(env, bindings, i as i32, item);
            jni.DeleteLocalRef.unwrap()(env, item);
            if exception_pending(env) { return None; }
        }
        let args = [jvalue { l: text }, jvalue { l: bindings }];
        let result = jni.CallObjectMethodA.unwrap()(env, self.target, self.apply, args.as_ptr());
        if exception_pending(env) || result.is_null() { return None; }
        if jni.IsInstanceOf.unwrap()(env, result, self.longs) == 0 { return None; }
        let n = jni.GetArrayLength.unwrap()(env, result);
        if !(0..=384).contains(&n) { return None; }
        let mut data = vec![0; n as usize];
        if n != 0 {
            jni.GetLongArrayRegion.unwrap()(env, result, 0, n, data.as_mut_ptr());
            if exception_pending(env) { return None; }
        }
        Some(data)
    }
}

impl Transaction for Bridge {
    fn run(&mut self, sql: &str, args: &[Arg<'_>]) -> Option<Vec<i64>> {
        unsafe {
            let jni = env_table(self.env);
            if jni.PushLocalFrame.unwrap()(self.env, 8) < 0 { return None; }
            let result = self.invoke(sql, args);
            jni.PopLocalFrame.unwrap()(self.env, null_mut());
            result
        }
    }
}

unsafe fn units(env: *mut JNIEnv, text: jstring) -> Option<Vec<u16>> {
    if text.is_null() { return Some(Vec::new()); }
    let jni = env_table(env);
    let n = jni.GetStringLength.unwrap()(env, text);
    let mut data = Vec::new();
    data.try_reserve_exact(n as usize).ok()?;
    data.resize(n as usize, 0);
    if n != 0 {
        jni.GetStringRegion.unwrap()(env, text, 0, n, data.as_mut_ptr());
        if exception_pending(env) { return None; }
    }
    Some(data)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ThreadHeaderBackend_reconcileV1(
    env: *mut JNIEnv, _: jobject, db: jobject, folder: jlong, id: jstring, refs: jstring, reply: jstring,
) -> jlongArray {
    let plan = (|| {
        let mut bridge = Bridge::new(env, db)?;
        let header = units(env, id)?;
        thread_store::reconcile(&mut bridge, folder, (!id.is_null()).then_some(header.as_slice()),
            &units(env, refs)?, &units(env, reply)?)
    })();
    let Some(values) = plan else {
        throw_new(env, c"java/lang/IllegalStateException", c"Thread graph unavailable");
        return null_mut();
    };
    four(env, &values)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ThreadHeaderBackend_prepareV1(
    env: *mut JNIEnv, _: jobject, db: jobject, mode: jni_sys::jint,
) -> jlongArray {
    let plan = Bridge::new(env, db).and_then(|mut tx| thread_store::setup::prepare(&mut tx, mode));
    let Some(ids) = plan else {
        throw_new(env, c"java/lang/IllegalStateException", c"Cannot prepare local mail folders");
        return null_mut();
    };
    four(env, &ids)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ThreadHeaderBackend_notificationV1(
    env: *mut JNIEnv, _: jobject, db: jobject, account: jstring, mode: jni_sys::jint,
    folder: jlong, uid: jstring, slot: jlong, stamp: jlong, update: jni_sys::jboolean,
) -> jni_sys::jint {
    use thread_store::notifications::{apply, Change};
    let result = (|| {
        let mut tx = Bridge::new(env, db)?;
        let slot = if slot == i64::MIN { None } else { Some(i32::try_from(slot).ok()?) };
        let account = units(env, account)?;
        let uid_absent = uid.is_null();
        let uid = units(env, uid)?;
        if mode == 6 && slot.is_none() && update == 0 {
            return thread_store::notifications::stale(&mut tx, &account, folder, &uid, stamp)
                .map(|stale| if stale { 3 } else { 1 });
        }
        let change = match mode {
            7 if slot.is_none() => Change::Discard,
            0 => Change::Add(slot?),
            1 => Change::Remove(slot),
            2 => Change::Demote(slot?),
            3 => Change::Promote(slot?),
            4 if uid_absent && folder == 0 && slot.is_none() => Change::Clear,
            5 if uid_absent && folder == 0 && slot.is_none() => Change::ClearFlags,
            _ => return None,
        };
        apply(&mut tx, &account, change, folder, &uid, stamp, update != 0).map(|publish| if publish { 2 } else { 1 })
    })();
    result.unwrap_or(0)
}

unsafe fn four(env: *mut JNIEnv, values: &[i64; 4]) -> jlongArray {
    let jni = env_table(env);
    let output = jni.NewLongArray.unwrap()(env, 4);
    if !output.is_null() { jni.SetLongArrayRegion.unwrap()(env, output, 0, 4, values.as_ptr()); }
    output
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ThreadHeaderBackend_transferV1(
    env: *mut JNIEnv, _: jobject, db: jobject, folder: jlong, copy: jni_sys::jboolean,
    id: jstring, refs: jstring, reply: jstring, writer: jobject,
) -> jlong {
    use thread_store::transfer::{transfer, Failure, Headers};

    let invoke = || -> Result<i64, Failure> {
        let mut db = Bridge::new(env, db).ok_or(Failure::Graph)?;
        let mid = units(env, id).ok_or(Failure::Graph)?;
        let references = units(env, refs).ok_or(Failure::Graph)?;
        let in_reply_to = units(env, reply).ok_or(Failure::Graph)?;
        let headers = Headers {
            id: (!id.is_null()).then_some(mid.as_slice()),
            references: &references, reply: &in_reply_to,
        };
        let jni = env_table(env);
        let mut method = None;
        transfer(&mut db, folder, copy != jni_sys::JNI_FALSE, headers, |effect, row| {
            let call = match method {
                Some(method) => method,
                None => {
                    let class = jni.FindClass.unwrap()(env, c"java/util/function/LongBinaryOperator".as_ptr());
                    if class.is_null() || writer.is_null()
                        || jni.IsInstanceOf.unwrap()(env, writer, class) == 0 { return None; }
                    let call = jni.GetMethodID.unwrap()(env, class, c"applyAsLong".as_ptr(), c"(JJ)J".as_ptr());
                    if call.is_null() { return None; }
                    method = Some(call);
                    call
                }
            };
            let args = [jvalue { j: effect as i64 }, jvalue { j: row }];
            let result = jni.CallLongMethodA.unwrap()(env, writer, call, args.as_ptr());
            (!exception_pending(env)).then_some(result)
        })
    };

    match invoke() {
        Ok(row) => row,
        Err(failure) => {
            let message = match failure {
                Failure::Graph => c"Thread graph unavailable",
                Failure::Envelope => c"Envelope transfer failed",
                Failure::Thread => c"Thread insert failed",
                Failure::Finalize => c"Envelope transfer finalization failed",
            };
            throw_new(env, c"java/lang/IllegalStateException", message);
            0
        }
    }
}

unsafe fn file_retirement(env: *mut JNIEnv, files: jobject) -> impl FnMut(i64) -> Option<()> {
    let mut accept = None;
    move |id| {
        let jni = env_table(env);
        let method = match accept {
            Some(method) => method,
            None => {
                let class = jni.FindClass.unwrap()(env, c"java/util/function/LongConsumer".as_ptr());
                if class.is_null() || files.is_null() || jni.IsInstanceOf.unwrap()(env, files, class) == 0 {
                    return None;
                }
                let method = jni.GetMethodID.unwrap()(env, class, c"accept".as_ptr(), c"(J)V".as_ptr());
                if method.is_null() { return None; }
                accept = Some(method);
                method
            }
        };
        jni.CallVoidMethodA.unwrap()(env, files, method, &jvalue { j: id });
        (!exception_pending(env)).then_some(())
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ThreadHeaderBackend_pruneV1(
    env: *mut JNIEnv, _: jobject, db: jobject, folder: jlong, mode: jni_sys::jint, message: jlong,
    part: jlong, uid: jstring, files: jobject,
) -> jni_sys::jboolean {
    use thread_store::prune::{prune, Target};
    let result = (|| {
        let mut bridge = Bridge::new(env, db)?;
        let value = units(env, uid)?;
        let uid = (!uid.is_null()).then_some(value.as_slice());
        let target = match mode {
            0 => Target::Server(uid?),
            1 | 2 => Target::Local { id: message, part, uid, deleted_only: mode == 2 },
            3 | 4 => return thread_store::prune::detach(&mut bridge, folder, message, part, uid,
                mode == 3, file_retirement(env, files)),
            5 | 6 => return thread_store::prune::folder_contents(&mut bridge, (mode == 5).then_some(folder),
                uid, file_retirement(env, files)),
            _ => return None,
        };
        prune(&mut bridge, folder, target, file_retirement(env, files))
    })();
    match result {
        Some(changed) => u8::from(changed),
        None => {
            throw_new(env, c"java/lang/IllegalStateException", c"Thread removal failed");
            0
        }
    }
}

#[cfg(unix)]
#[path = "downloaded_part.rs"]
mod downloaded_part;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ThreadHeaderBackend_installPartV2(
    env: *mut JNIEnv, _: jobject, source: jstring, directory: jstring, part: jlong, previous: jlong,
) -> jlong {
    #[cfg(unix)]
    if let Some(ticket) = (|| {
        let file = String::from_utf16(&units(env, source)?).ok()?;
        let dir = String::from_utf16(&units(env, directory)?).ok()?;
        downloaded_part::install(file.as_ref(), dir.as_ref(), part, previous).ok()
    })() {
        return ticket;
    }
    throw_new(env, c"java/io/IOException", c"Unable to install downloaded part");
    0
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ThreadHeaderBackend_settlePartsV2(
    _: *mut JNIEnv, _: jobject, ticket: jlong, rollback: jni_sys::jboolean, chain: jni_sys::jboolean,
) -> jni_sys::jint {
    #[cfg(unix)]
    { downloaded_part::settle(ticket, rollback != 0, chain != 0) }
    #[cfg(not(unix))]
    { 1 }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ThreadHeaderBackend_storePartsV1(
    env: *mut JNIEnv, _: jobject, replace: jlong, sink: jobject,
) -> jlong {
    let jni = env_table(env);
    let result = (|| {
        let class = jni.FindClass.unwrap()(env, c"java/util/function/Consumer".as_ptr());
        if class.is_null() || sink.is_null() || jni.IsInstanceOf.unwrap()(env, sink, class) == 0 { return None; }
        let accept = jni.GetMethodID.unwrap()(env, class, c"accept".as_ptr(), c"(Ljava/lang/Object;)V".as_ptr());
        if accept.is_null() { return None; }
        // One private command buffer; release all borrows before platform I/O.
        let words = jni.NewLongArray.unwrap()(env, 6);
        if words.is_null() { return None; }
        thread_store::parts::write(replace, |command| {
            jni.SetLongArrayRegion.unwrap()(env, words, 0, 6, command.as_ptr());
            if exception_pending(env) { return None; }
            jni.CallVoidMethodA.unwrap()(env, sink, accept, &jvalue { l: words });
            if exception_pending(env) { return None; }
            let mut reply = [0; 2];
            jni.GetLongArrayRegion.unwrap()(env, words, 0, 2, reply.as_mut_ptr());
            (!exception_pending(env)).then_some(reply)
        })
    })();
    result.unwrap_or_else(|| {
        throw_new(env, c"java/lang/IllegalStateException", c"Unable to store message parts");
        0
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ThreadHeaderBackend_saveStatementV1(
    env: *mut JNIEnv, _: jobject, kind: jni_sys::jint,
) -> jstring {
    let Some(sql) = thread_store::save::statement(kind).and_then(|s| CString::new(s).ok()) else {
        return null_mut();
    };
    env_table(env).NewStringUTF.unwrap()(env, sql.as_ptr())
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ThreadHeaderBackend_saveV1(
    env: *mut JNIEnv, _: jobject, db: jobject, folder: jlong, mode: jni_sys::jint,
    uid: jstring, id: jlong, part: jlong, mid: jstring, refs: jstring, reply: jstring,
    indexed: jni_sys::jboolean, files: jobject, writer: jobject,
) -> jlong {
    use thread_store::save::{persist, Source};
    let result = (|| {
        let mut bridge = Bridge::new(env, db)?;
        let key;
        let source = match mode {
            0 if !uid.is_null() => { key = units(env, uid)?; Source::Server(&key) }
            1 if uid.is_null() => Source::Local(id),
            2 if !uid.is_null() => Source::Search,
            3 if !uid.is_null() => Source::Download { id, part },
            _ => return None,
        };
        let jni = env_table(env);
        let class = jni.FindClass.unwrap()(env, c"java/util/function/LongBinaryOperator".as_ptr());
        if class.is_null() || writer.is_null() || jni.IsInstanceOf.unwrap()(env, writer, class) == 0 {
            return None;
        }
        let apply = jni.GetMethodID.unwrap()(env, class, c"applyAsLong".as_ptr(), c"(JJ)J".as_ptr());
        if apply.is_null() { return None; }
        let header = units(env, mid)?;
        let header = (!mid.is_null()).then_some(header.as_slice());
        persist(&mut bridge, folder, source, (header, &units(env, refs)?, &units(env, reply)?),
            indexed != 0, file_retirement(env, files), |op, row| {
                let args = [jvalue { j: op as i64 }, jvalue { j: row }];
                let result = jni.CallLongMethodA.unwrap()(env, writer, apply, args.as_ptr());
                (!exception_pending(env)).then_some(result)
            })
    })();
    result.unwrap_or_else(|| {
        throw_new(env, c"java/lang/IllegalStateException", c"Unable to persist message");
        0
    })
}
