use std::ptr::null_mut;

use jni_sys::{
    jboolean, jint, jintArray, jlong, jlongArray, jobject, jsize, JNIEnv, JNI_ABORT, JNI_TRUE,
};

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxSort_change(
    _env: *mut JNIEnv,
    _owner: jobject,
    current: jint,
    ascending: jboolean,
    requested: jint,
    saved: jint,
) -> jint {
    mail_backend::inbox_sort::android_sort_change(current, ascending == JNI_TRUE, requested, saved)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxSort_order(
    env: *mut JNIEnv,
    _owner: jobject,
    field: jint,
    ascending: jboolean,
    date_ascending: jboolean,
    keys: jintArray,
) -> jni_sys::jstring {
    let jni = unsafe { &**env };
    if keys.is_null() || unsafe { jni.GetArrayLength.unwrap()(env, keys) } != 3 {
        return null_mut();
    }
    let Some((sql, plan)) = mail_backend::inbox_sort::InboxSort::android_order(
        field, ascending == JNI_TRUE, date_ascending == JNI_TRUE,
    ) else { return null_mut() };
    // Only the backend's fixed ASCII column expressions, never message data.
    let Ok(sql) = std::ffi::CString::new(sql) else { return null_mut() };
    unsafe {
        jni.SetIntArrayRegion.unwrap()(env, keys, 0, 3, plan.as_ptr());
        if jni.ExceptionCheck.unwrap()(env) == JNI_TRUE { return null_mut() }
        jni.NewStringUTF.unwrap()(env, sql.as_ptr())
    }
}

extern "C" {
    fn mail_inbox_selection_v1(
        change: i32,
        grouped: bool,
        previous: bool,
        rows: *mut i64,
        words: usize,
        identity: *const i64,
        proof_words: usize,
    ) -> usize;
    fn mail_inbox_toolbar_v1(scope: u32, available: usize, rows: *const u64, n: usize) -> i32;
    fn mail_inbox_index_v1(
        before: *const i64,
        old_len: usize,
        index_before: *const i32,
        old_cap: usize,
        after: *const i64,
        len: usize,
        index_after: *mut i32,
        cap: usize,
        matches: *mut i32,
    ) -> i32;
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxSelection_reduce(
    env: *mut JNIEnv,
    _owner: jobject,
    change: jint,
    grouped: jboolean,
    previous: jboolean,
    request: jlongArray,
    proof: jlongArray,
) -> jlongArray {
    let jni = &**env;
    let length = jni.GetArrayLength.unwrap();
    if request.is_null() || length(env, request) == 0 {
        return null_mut();
    }
    let words = length(env, request);
    let proof_words = if proof.is_null() { 0 } else { length(env, proof) };
    let get = jni.GetLongArrayElements.unwrap();
    let release = jni.ReleaseLongArrayElements.unwrap();
    let identity = if proof_words != 0 {
        let p = get(env, proof, null_mut());
        if p.is_null() {
            return null_mut();
        }
        p
    } else {
        null_mut()
    };
    let rows = get(env, request, null_mut());
    let end = if rows.is_null() {
        0
    } else {
        mail_inbox_selection_v1(
            change,
            grouped == JNI_TRUE,
            previous == JNI_TRUE,
            rows,
            words as usize,
            identity,
            proof_words as usize,
        )
    };
    if !identity.is_null() {
        release(env, proof, identity, JNI_ABORT);
    }
    let mut result = null_mut();
    if end > 0 && end <= words as usize {
        result = jni.NewLongArray.unwrap()(env, end as jsize);
        if !result.is_null() {
            jni.SetLongArrayRegion.unwrap()(env, result, 0, end as jsize, rows);
        }
    }
    if !rows.is_null() {
        release(env, request, rows, JNI_ABORT);
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxSelection_toolbar(
    env: *mut JNIEnv,
    _owner: jobject,
    scope: jint,
    available: jint,
    request: jlongArray,
) -> jint {
    if request.is_null() || available < 0 {
        return 0;
    }
    let jni = &**env;
    let n = jni.GetArrayLength.unwrap()(env, request);
    if n == 0 {
        return 0;
    }
    let rows = jni.GetLongArrayElements.unwrap()(env, request, null_mut());
    if rows.is_null() {
        return 0;
    }
    let result = mail_inbox_toolbar_v1(scope as u32, available as usize, rows.cast(), n as usize);
    jni.ReleaseLongArrayElements.unwrap()(env, request, rows, JNI_ABORT);
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxRowIndex_build(
    env: *mut JNIEnv,
    _owner: jobject,
    old_ids: jlongArray,
    old_slots: jintArray,
    ids: jlongArray,
    slots: jintArray,
    previous: jintArray,
) -> jint {
    if old_ids.is_null()
        || old_slots.is_null()
        || ids.is_null()
        || slots.is_null()
        || previous.is_null()
    {
        return -1;
    }
    let jni = &**env;
    let length = jni.GetArrayLength.unwrap();
    let old_len = length(env, old_ids);
    let old_cap = length(env, old_slots);
    let len = length(env, ids);
    let cap = length(env, slots);
    if length(env, previous) != len {
        return -1;
    }
    let get_long = jni.GetLongArrayElements.unwrap();
    let get_int = jni.GetIntArrayElements.unwrap();
    let release_long = jni.ReleaseLongArrayElements.unwrap();
    let release_int = jni.ReleaseIntArrayElements.unwrap();
    let mut empty_id: jlong = 0;
    let before = if old_len != 0 {
        get_long(env, old_ids, null_mut())
    } else {
        &mut empty_id
    };
    let index_before = if before.is_null() {
        null_mut()
    } else {
        get_int(env, old_slots, null_mut())
    };
    let after = if index_before.is_null() {
        null_mut()
    } else {
        get_long(env, ids, null_mut())
    };
    let index_after = if after.is_null() {
        null_mut()
    } else {
        get_int(env, slots, null_mut())
    };
    let matches = if index_after.is_null() {
        null_mut()
    } else {
        get_int(env, previous, null_mut())
    };
    let result = if matches.is_null() {
        -1
    } else {
        mail_inbox_index_v1(
            before,
            old_len as usize,
            index_before,
            old_cap as usize,
            after,
            len as usize,
            index_after,
            cap as usize,
            matches,
        )
    };
    if !matches.is_null() {
        release_int(env, previous, matches, 0);
    }
    if !index_after.is_null() {
        release_int(env, slots, index_after, 0);
    }
    if !after.is_null() {
        release_long(env, ids, after, JNI_ABORT);
    }
    if !index_before.is_null() {
        release_int(env, old_slots, index_before, JNI_ABORT);
    }
    if old_len != 0 && !before.is_null() {
        release_long(env, old_ids, before, JNI_ABORT);
    }
    result
}
