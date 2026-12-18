//! Account handles are opaque integers, never pointers or JNI references.
//! Parse JVM arrays before taking the lock; no app callbacks under the lock.
use crate::buffers::{env_table, exception_pending, throw_new};
use jni_sys::{jint, jlong, jlongArray, jobject, jobjectArray, jstring, JNIEnv};
use mail_backend::inbox_session::overlay::Overlay;
use std::{collections::BTreeMap, ptr::null_mut, sync::{Arc, Mutex, RwLock}};

type Account = Arc<RwLock<Overlay>>;
static REGISTRY: Mutex<(i64, BTreeMap<i64, Account>)> = Mutex::new((0, BTreeMap::new()));

fn account(handle: i64) -> Option<Account> {
    REGISTRY.lock().ok()?.1.get(&handle).cloned()
}

unsafe fn snapshot(env: *mut JNIEnv, rows: jlongArray, labels: jobjectArray)
    -> Option<(Vec<i64>, Vec<Vec<u16>>)>
{
    let jni = env_table(env);
    let mut words = Vec::new();
    if !rows.is_null() {
        let n = jni.GetArrayLength.unwrap()(env, rows);
        words.try_reserve_exact(n as usize).ok()?;
        words.resize(n as usize, 0);
        if n > 0 {
            jni.GetLongArrayRegion.unwrap()(env, rows, 0, n, words.as_mut_ptr());
            if exception_pending(env) { return None; }
        }
    }
    let mut uids = Vec::new();
    if !labels.is_null() {
        let n = jni.GetArrayLength.unwrap()(env, labels);
        if (n as usize).checked_mul(3)? != words.len() { return None; }
        uids.try_reserve_exact(n as usize).ok()?;
        for i in 0..n {
            let label = jni.GetObjectArrayElement.unwrap()(env, labels, i);
            if label.is_null() { return None; }
            let len = jni.GetStringLength.unwrap()(env, label);
            let mut units = Vec::new();
            units.try_reserve_exact(len as usize).ok()?;
            units.resize(len as usize, 0);
            if len > 0 { jni.GetStringRegion.unwrap()(env, label, 0, len, units.as_mut_ptr()); }
            jni.DeleteLocalRef.unwrap()(env, label);
            if exception_pending(env) { return None; }
            uids.push(units);
        }
    }
    Some((words, uids))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_MessageListCache_changeV1(
    env: *mut JNIEnv, _: jobject, handle: jlong, ticket: jlong, op: jint,
    rows: jlongArray, labels: jobjectArray,
) -> jlong {
    let changed = (|| {
        let (words, uids) = snapshot(env, rows, labels)?;
        // The host serializes writes per account. Never hold the registry
        // across a large selection or while waiting on a particular account.
        if handle == 0 {
            let mut state = Overlay::default();
            state.change(ticket, op, &words, uids)?;
            if state.is_empty() { return Some(0); }
            let mut registry = REGISTRY.lock().ok()?;
            let id = registry.0.checked_add(1)?;
            registry.0 = id;
            registry.1.insert(id, Arc::new(RwLock::new(state)));
            return Some(id);
        }
        let scope = account(handle)?;
        let mut state = scope.write().ok()?;
        state.change(ticket, op, &words, uids)?;
        if !state.is_empty() { return Some(handle); }
        drop(state);
        REGISTRY.lock().ok()?.1.remove(&handle);
        Some(0)
    })();
    changed.unwrap_or_else(|| {
        throw_new(env, c"java/lang/IllegalStateException", c"Invalid list projection change");
        0
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_MessageListCache_queryV1(
    env: *mut JNIEnv, _: jobject, handle: jlong, mode: jint, id: jlong,
    thread: jlong, folder: jlong, generation: jlong, uid: jstring,
) -> jint {
    let Some(scope) = account(handle) else { return 0; };
    // Most optimistic changes are flags or moves. Do not copy UID text at
    // all unless this account has staged an exact-identity deletion.
    if let Ok(state) = scope.read() {
        if uid.is_null() || !state.has_deletions() {
            return state.query(mode, id, thread, folder, generation, &[]);
        }
    }
    let jni = env_table(env);
    let len = if uid.is_null() { 0 } else { jni.GetStringLength.unwrap()(env, uid) } as usize;
    let mut chars = std::ptr::null::<u16>();
    let units = if len == 0 { &[][..] } else {
        if len > isize::MAX as usize / 2 { return -1; }
        chars = jni.GetStringChars.unwrap()(env, uid, null_mut());
        if chars.is_null() { return -1; }
        std::slice::from_raw_parts(chars, len)
    };
    let result = scope.read().ok().map(|state| state.query(mode, id, thread, folder, generation, units));
    if !chars.is_null() { jni.ReleaseStringChars.unwrap()(env, uid, chars); }
    result.unwrap_or_else(|| {
        throw_new(env, c"java/lang/IllegalStateException", c"List projection unavailable");
        -1
    })
}
