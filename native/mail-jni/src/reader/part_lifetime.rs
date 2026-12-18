//! Thread-confined adapter for one live SQLite transaction per token. Nothing
//! interprets a JVM integer as an address or retains a JNI local reference.
use crate::buffers::{env_table, exception_pending, throw_new};
use jni_sys::{jboolean, jint, jlong, jlongArray, jobject, jweak, JNIEnv, JNI_TRUE};
use mail_backend::thread_store::lifetime::{Effects, OutOfPhase, WINDOW};
use std::{
    cell::RefCell,
    collections::BTreeMap,
    ptr::null_mut,
    sync::atomic::{AtomicI64, Ordering},
};

struct Entry<O> {
    owner: O,
    effects: Effects,
}

type Live<O> = BTreeMap<i64, Entry<O>>;
thread_local! { static LIVE: RefCell<Live<jweak>> = const { RefCell::new(BTreeMap::new()) }; }
static NEXT: AtomicI64 = AtomicI64::new(1);

fn issue(counter: &AtomicI64) -> Option<i64> {
    // Reserve the terminal value. Never wrap into an old or nonpositive token.
    counter.fetch_update(Ordering::Relaxed, Ordering::Relaxed, |n| {
        (n > 0).then(|| n.checked_add(1)).flatten()
    }).ok()
}

fn verified<O: Copy>(actual: Option<O>, same: impl FnOnce(O) -> bool) -> bool {
    actual.is_some_and(same)
}

fn deny(env: *mut JNIEnv) {
    unsafe { throw_new(env, c"java/lang/IllegalStateException", c"Attachment journal is not active for this database"); }
}

unsafe fn check_owner(env: *mut JNIEnv, receiver: jobject, token: i64) -> bool {
    let owner = LIVE.try_with(|live| {
        live.try_borrow().ok()?.get(&token).map(|entry| entry.owner)
    }).ok().flatten();
    // IsSameObject and error delivery happen after the TLS borrow ends.
    if receiver.is_null() || !verified(owner, |owner| env_table(env).IsSameObject.unwrap()(env, owner, receiver) == JNI_TRUE) {
        deny(env);
        return false;
    }
    true
}

unsafe fn edit<R>(
    env: *mut JNIEnv, receiver: jobject, token: i64, change: impl FnOnce(&mut Effects) -> R,
) -> Option<R> {
    if !check_owner(env, receiver, token) { return None; }
    let result = LIVE.try_with(|live| {
        let mut live = live.try_borrow_mut().ok()?;
        Some(change(&mut live.get_mut(&token)?.effects))
    }).ok().flatten();
    if result.is_none() { deny(env); }
    result
}

fn phase_result<R>(env: *mut JNIEnv, result: Option<Result<R, OutOfPhase>>) -> Option<R> {
    match result {
        Some(Ok(value)) => Some(value),
        Some(Err(OutOfPhase)) => {
            unsafe { throw_new(env, c"java/lang/IllegalStateException", c"Attachment journal phase changed"); }
            None
        }
        None => None,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_LockableDatabase_newPartEffectsV4(
    env: *mut JNIEnv, receiver: jobject,
) -> jlong {
    let Some(token) = issue(&NEXT) else { deny(env); return 0; };
    let jni = env_table(env);
    if receiver.is_null() { deny(env); return 0; }
    let owner = jni.NewWeakGlobalRef.unwrap()(env, receiver);
    if owner.is_null() { deny(env); return 0; }
    let inserted = LIVE.try_with(|live| {
        let Ok(mut live) = live.try_borrow_mut() else { return false; };
        use std::collections::btree_map::Entry::Vacant;
        let Vacant(slot) = live.entry(token) else { return false; };
        slot.insert(Entry { owner, effects: Effects::default() });
        true
    }).unwrap_or(false);
    if !inserted {
        jni.DeleteWeakGlobalRef.unwrap()(env, owner);
        deny(env);
        return 0;
    }
    token
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_LockableDatabase_recordPartEffectV4(
    env: *mut JNIEnv, receiver: jobject, token: jlong, id: jlong, retire: jboolean, callback: jint,
) -> jlong {
    let result = edit(env, receiver, token, |effects| {
        Ok(if effects.record(id, retire == JNI_TRUE, callback)? {
            effects.high_water().unwrap_or(-1)
        } else {
            i64::MIN
        })
    });
    phase_result(env, result).unwrap_or(i64::MIN)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_LockableDatabase_partPinV4(
    env: *mut JNIEnv, receiver: jobject, token: jlong, replacement: jlong,
) -> jlong {
    let result = edit(env, receiver, token, |effects| effects.pin(replacement));
    phase_result(env, result).unwrap_or(0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_LockableDatabase_cleanupPartEffectsV4(
    env: *mut JNIEnv, receiver: jobject, token: jlong, committed: jboolean, offset: jlong, mut page: jlongArray,
) -> jlongArray {
    let Ok(offset) = usize::try_from(offset) else { deny(env); return null_mut(); };
    let mut copy = [[0i64; 2]; WINDOW];
    let result = edit(env, receiver, token, |effects| effects.advance(committed == JNI_TRUE, offset, &mut copy));
    let Some((count, more)) = phase_result(env, result) else { return null_mut(); };
    if count == 0 { return null_mut(); }
    let count = count as jint;

    let jni = env_table(env);
    if page.is_null() || jni.GetArrayLength.unwrap()(env, page) < 1 + 2 * count {
        page = jni.NewLongArray.unwrap()(env, 1 + 2 * count);
    }
    if page.is_null() { return null_mut(); }
    let header = if more { -i64::from(count) } else { i64::from(count) };
    jni.SetLongArrayRegion.unwrap()(env, page, 0, 1, &header);
    if exception_pending(env) { return null_mut(); }
    jni.SetLongArrayRegion.unwrap()(env, page, 1, 2 * count, copy.as_ptr().cast());
    page
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_LockableDatabase_freePartEffectsV4(
    env: *mut JNIEnv, receiver: jobject, token: jlong,
) {
    if !check_owner(env, receiver, token) { return; }
    let owner = LIVE.try_with(|live| {
        Some(live.try_borrow_mut().ok()?.remove(&token)?.owner)
    }).ok().flatten();
    // Remove and drop all IDs before returning or releasing the weak owner.
    if let Some(owner) = owner { env_table(env).DeleteWeakGlobalRef.unwrap()(env, owner); }
    else { deny(env); }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn terminal_token_space_never_wraps_or_reuses_a_value() {
        let counter = AtomicI64::new(i64::MAX - 1);
        assert_eq!(issue(&counter), Some(i64::MAX - 1));
        assert_eq!(issue(&counter), None);
        assert_eq!(issue(&counter), None);
    }

    #[test]
    fn registry_authority_requires_live_owner_on_the_same_thread() {
        let counter = AtomicI64::new(1);
        let first = issue(&counter).unwrap();
        let second = issue(&counter).unwrap();
        let mut here = Live::<i32>::new();
        let mut another = Live::<i32>::new();
        here.insert(first, Entry { owner: 42, effects: Effects::default() });
        another.insert(second, Entry { owner: 42, effects: Effects::default() });
        let matches = |entries: &Live<i32>, id, owner| {
            verified(entries.get(&id).map(|entry| entry.owner), |actual| actual == owner)
        };
        assert!(matches(&here, first, 42));
        assert!(!matches(&here, first, 99));
        assert!(!matches(&another, first, 42));
        here.remove(&first).unwrap();
        assert!(!matches(&here, first, 42));
        assert!(here.remove(&first).is_none());
    }
}
