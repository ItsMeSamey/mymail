mod subject;
mod swipe;
mod loading;
mod refiling;
mod pager;
mod local_query;
mod overlay;
mod notification;

use std::ptr::null_mut;

use jni_sys::{
    jboolean, jint, jintArray, jlong, jlongArray, jobject, jsize, JNIEnv, JNI_ABORT, JNI_TRUE,
};

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_MessageListLayoutManager_pinStart(
    _: *mut JNIEnv, _: jobject, top: jboolean, prelayout: jboolean, restoring: jboolean,
    count: jint, children: jint, target: jint, focused: jint, removed: jboolean,
) -> jboolean {
    mail_backend::inbox_session::scroll::pin_start(
        top != 0, prelayout != 0, restoring != 0, count, children, target, focused, removed != 0,
    ) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxSort_pinChange(
    _: *mut JNIEnv, _: jobject, field: jint, size: jint, known: jboolean,
) -> jint {
    use mail_backend::{inbox_session::reader::pin_change, inbox_sort::SortField};
    let Some(&field) = SortField::ANDROID_FIELDS.get(field as usize) else { return 0 };
    pin_change(field, size.max(0) as usize, known == JNI_TRUE) as jint
}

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
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxSort_arrange(
    env: *mut JNIEnv, _: jobject, primary: jint, secondary: jint, facts: jlongArray,
) -> jint {
    if facts.is_null() { return -1; }
    let j = unsafe { &**env };
    let words = unsafe { j.GetArrayLength.unwrap()(env, facts) } as usize;
    if words == 0 || words % 3 != 0 || words > isize::MAX as usize / 8 { return -1; }
    let ptr = unsafe { j.GetLongArrayElements.unwrap()(env, facts, null_mut()) };
    if ptr.is_null() { return -1; }
    // Private, call-scoped Java long[]; arrays of three longs have identical
    // alignment and no padding. Do not retain a row or publish partial data.
    let rows = unsafe { std::slice::from_raw_parts_mut(ptr.cast::<[i64; 3]>(), words / 3) };
    let changed = mail_backend::inbox_sort::arrange_numeric(primary, secondary, rows);
    let mode = if changed == Some(true) { 0 } else { JNI_ABORT };
    unsafe { j.ReleaseLongArrayElements.unwrap()(env, facts, ptr, mode) };
    changed.map_or(-1, i32::from)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_compat_feature_widget_unread_UnreadWidgetConfigurationFragment_transitionV1(
    _: *mut JNIEnv, _: jobject, state: jint, event: jint, a: jboolean, b: jboolean, c: jboolean,
) -> jint {
    mail_backend::unread_widget::transition(state, event, a != 0, b != 0, c != 0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_feature_widget_message_list_MessageListLoader_orderV1(
    env: *mut JNIEnv, _: jobject, keys: jlongArray, count: jint, split: jint, keep: jint,
) -> jintArray {
    use crate::buffers::{env_table, exception_pending, throw_new};
    use mail_backend::inbox_sort::widget;
    let jni = env_table(env);
    let invalid = || {
        throw_new(env, c"java/lang/IllegalStateException", c"Invalid mailbox widget ordering input");
        null_mut()
    };
    let Some(words) = count.checked_mul(2) else { return invalid(); };
    // The uncapped primary widget intentionally retains its in-place platform sort.
    if keys.is_null() || !(2..=200).contains(&count) || split < 0 || split > count
        || !(1..=100).contains(&keep) || keep > count || jni.GetArrayLength.unwrap()(env, keys) != words
    {
        return invalid();
    }
    let ptr = jni.GetLongArrayElements.unwrap()(env, keys, null_mut());
    if ptr.is_null() {
        if !exception_pending(env) {
            throw_new(env, c"java/lang/OutOfMemoryError", c"Reading mailbox widget ranking columns");
        }
        return null_mut();
    }
    let rows = core::slice::from_raw_parts(ptr.cast::<[i64; 2]>(), count as usize);
    let order = widget::order(rows, split as usize, keep as usize);
    jni.ReleaseLongArrayElements.unwrap()(env, keys, ptr, JNI_ABORT);
    let order = match order {
        Ok(Some(order)) => order,
        Ok(None) => return null_mut(),
        Err(widget::OrderError::Allocation) => {
            throw_new(env, c"java/lang/OutOfMemoryError", c"Allocating mailbox widget order");
            return null_mut();
        }
        Err(widget::OrderError::Input) => return invalid(),
    };
    let result = jni.NewIntArray.unwrap()(env, order.len() as jint);
    if result.is_null() {
        if !exception_pending(env) {
            throw_new(env, c"java/lang/OutOfMemoryError", c"Returning mailbox widget order");
        }
        return null_mut();
    }
    jni.SetIntArrayRegion.unwrap()(env, result, 0, order.len() as jint, order.as_ptr());
    if exception_pending(env) { return null_mut(); }
    result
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
    fn mail_inbox_toolbar_v1(scope: u32, available: usize, rows: *const u64, n: usize) -> i32;
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxSelection_publishV1(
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
    if request.is_null() || (!proof.is_null() && jni.IsSameObject.unwrap()(env, request, proof) == JNI_TRUE) {
        return null_mut();
    }
    let words = length(env, request) as usize;
    let proof_words = if proof.is_null() { 0 } else { length(env, proof) as usize };
    if words == 0 || words.max(proof_words) > isize::MAX as usize / 8 { return null_mut(); }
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
        // Distinct private arrays. Borrow them only through this synchronous reduction.
        let proof = if identity.is_null() { &[] } else { std::slice::from_raw_parts(identity, proof_words) };
        mail_backend::inbox_session::publish_selection(
            change, grouped == JNI_TRUE, previous == JNI_TRUE,
            std::slice::from_raw_parts_mut(rows, words), proof,
        ).unwrap_or(0)
    };
    if !identity.is_null() {
        release(env, proof, identity, JNI_ABORT);
    }
    if end == words {
        // New target or complete restore: hand the exact array back to the adapter.
        release(env, request, rows, 0);
        return request;
    }
    let mut result = null_mut();
    if end > 0 && end < words {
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
    flag_order: jboolean,
) -> jint {
    if request.is_null() || available < 0 {
        return 0;
    }
    let jni = &**env;
    let n = jni.GetArrayLength.unwrap()(env, request);
    if n <= 0 || n as usize > isize::MAX as usize / 8 {
        return 0;
    }
    let rows = jni.GetLongArrayElements.unwrap()(env, request, null_mut());
    if rows.is_null() {
        return 0;
    }
    let result = mail_inbox_toolbar_v1(scope as u32, available as usize, rows.cast(), n as usize);
    if flag_order == JNI_TRUE {
        let facts = std::slice::from_raw_parts_mut(rows.cast::<u64>(), n as usize);
        if !mail_backend::inbox_session::flag_order(scope as u32, facts) {
            jni.ReleaseLongArrayElements.unwrap()(env, request, rows, JNI_ABORT);
            return 0;
        }
    }
    jni.ReleaseLongArrayElements.unwrap()(env, request, rows, if flag_order == JNI_TRUE { 0 } else { JNI_ABORT });
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_MessageReaderMailbox_chain(
    env: *mut JNIEnv, _: jobject, words: jintArray,
) -> jboolean {
    if words.is_null() { return 0; }
    let j = unsafe { &**env };
    let len = unsafe { j.GetArrayLength.unwrap()(env, words) } as usize;
    if len == 0 || len > isize::MAX as usize / 4 { return 0; }
    let ptr = unsafe { j.GetIntArrayElements.unwrap()(env, words, null_mut()) };
    if ptr.is_null() { return 0; }
    let data = unsafe { std::slice::from_raw_parts_mut(ptr, len) };
    let ok = mail_backend::inbox_session::reader::page_index(data);
    unsafe { j.ReleaseIntArrayElements.unwrap()(env, words, ptr, if ok { 0 } else { JNI_ABORT }) };
    ok as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxRowIndex_publishV2(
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
    // The Kotlin adapter owns fresh output buffers, never overlapping the prior index.
    let same = jni.IsSameObject.unwrap();
    if length(env, previous) != len || len <= 0 || old_cap < 4 || cap < 4
        || len as usize > isize::MAX as usize / 8 || old_len as usize > isize::MAX as usize / 8
        || cap as usize > isize::MAX as usize / 4 || old_cap as usize > isize::MAX as usize / 4
        || same(env, slots, old_slots) == JNI_TRUE || same(env, slots, previous) == JNI_TRUE
        || same(env, previous, old_slots) == JNI_TRUE
    {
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
        mail_backend::inbox_index::publish(
            std::slice::from_raw_parts(before, old_len as usize),
            std::slice::from_raw_parts(index_before, old_cap as usize),
            std::slice::from_raw_parts(after, len as usize),
            std::slice::from_raw_parts_mut(index_after, cap as usize),
            std::slice::from_raw_parts_mut(matches, len as usize),
        ).unwrap_or(-1)
    };
    if !matches.is_null() {
        release_int(env, previous, matches, if result < 0 { JNI_ABORT } else { 0 });
    }
    if !index_after.is_null() {
        release_int(env, slots, index_after, if result < 0 { JNI_ABORT } else { 0 });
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
