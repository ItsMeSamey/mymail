use crate::buffers::{env_table, exception_pending};
use jni_sys::{jboolean, jint, jlong, jlongArray, jobject, JNIEnv, JNI_TRUE};
use mail_backend::inbox_session::{
    loading::{self, Footer, LoadingInputs, RefreshAction},
    remote_search::{self, SearchEvent},
};

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxLoading_refresh(
    _: *mut JNIEnv, _: jobject, manual: jboolean, performed: jboolean, folder: jboolean,
    accounts: jboolean, push: jboolean, supported: jboolean, remote: jboolean,
) -> jint {
    let input = LoadingInputs {
        rows_loaded: true, manual_search: manual == JNI_TRUE, single_folder: folder == JNI_TRUE,
        has_accounts: accounts == JNI_TRUE, push_capable: push == JNI_TRUE,
        check_mail_supported: supported == JNI_TRUE, has_remote_folders: remote == JNI_TRUE,
        ..Default::default()
    };
    match input.refresh(performed == JNI_TRUE) {
        Some(RefreshAction::Synchronize) => 1,
        Some(RefreshAction::RemoteSearch) => 2,
        None => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxLoading_footer(
    _: *mut JNIEnv, _: jobject, loaded: jboolean, manual: jboolean, folder: jboolean,
    account: jboolean, loading: jboolean, more: jboolean,
) -> jint {
    let input = LoadingInputs {
        rows_loaded: loaded == JNI_TRUE, manual_search: manual == JNI_TRUE,
        single_folder: folder == JNI_TRUE, has_accounts: account == JNI_TRUE,
        folder_loading: loading == JNI_TRUE, folder_has_more: more == JNI_TRUE,
        ..Default::default()
    };
    match input.folder_footer(false) {
        Footer::FolderLoading => 1,
        Footer::LoadFolderPage => 2,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxLoading_remoteV1(
    _: *mut JNIEnv, _: jobject, word: jlong, event: jint, first: jint, second: jint,
) -> jlong {
    let Ok(first) = u32::try_from(first) else { return -1; };
    let limit = second.max(0) as u32;
    let event = match event {
        1 => SearchEvent::Begin,
        2 => SearchEvent::Started,
        3 => SearchEvent::QueryComplete { total: first, limit },
        4 => SearchEvent::Finished { remainder: first },
        5 => SearchEvent::Discard,
        6 => SearchEvent::NextPage { remainder: first, limit },
        _ => return -1,
    };
    remote_search::transition(word as u64, event).map(|state| state as jlong).unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxLoading_progress(
    _: *mut JNIEnv, _: jobject, completed: jint, total: jint, maximum: jint,
) -> jint {
    loading::progress(completed, total, maximum)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxLoading_recoverLocalV1(
    _: *mut JNIEnv, _: jobject, consumed: jlong, settled: jlong, rows: jint,
) -> jlong {
    use loading::{LocalRecovery, LocalRows};
    let (Ok(consumed_id), Ok(settled_id)) = (u64::try_from(consumed), u64::try_from(settled)) else {
        return 0;
    };
    let rows = match rows {
        0 => LocalRows::Pending,
        1 => LocalRows::Other,
        2 => LocalRows::EmptyUnsynced,
        _ => return 0,
    };
    match loading::recover_local(consumed_id, settled_id, rows) {
        LocalRecovery::Wait => 0,
        LocalRecovery::Acknowledge => settled,
        LocalRecovery::Requery => -settled,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxLoading_publishLocalV1(
    env: *mut JNIEnv, _: jobject, state: jlongArray, event: jint, owner: jlong, facts: jint,
) -> jboolean {
    use mail_backend::inbox_session::publication::{step, WORDS};
    if state.is_null() { return 0; }
    let jni = env_table(env);
    if jni.GetArrayLength.unwrap()(env, state) != WORDS as jint { return 0; }
    let mut input = [0; WORDS];
    jni.GetLongArrayRegion.unwrap()(env, state, 0, WORDS as jint, input.as_mut_ptr());
    if exception_pending(env) { return 0; }
    let mut next = input;
    if !step(&mut next, event, owner, facts) { return 0; }
    if next != input {
        jni.SetLongArrayRegion.unwrap()(env, state, 0, WORDS as jint, next.as_ptr());
        if exception_pending(env) { return 0; }
    }
    JNI_TRUE
}

use mail_backend::inbox_session::projections::{positions, Admission, Ledger};

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxLoading_projectionSlotsV1(
    env: *mut JNIEnv, _: jobject, count: jint, first: jint, second: jint,
) -> jni_sys::jintArray {
    let (slots, length) = positions(count, &[first, second]);
    let jni = env_table(env);
    let array = jni.NewIntArray.unwrap()(env, length as jint);
    if array.is_null() || exception_pending(env) { return core::ptr::null_mut(); }
    if length != 0 {
        jni.SetIntArrayRegion.unwrap()(env, array, 0, length as jint, slots.as_ptr());
        if exception_pending(env) { return core::ptr::null_mut(); }
    }
    array
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxLoading_projectionBindV1(
    _: *mut JNIEnv, _: jobject, ledger: jint, count: jint, mapping: jlong, same_list: jboolean,
    same_style: jboolean, active: jboolean, checked: jboolean,
) -> jint {
    match Ledger::from_bits(ledger as u32).and_then(|state| state.rebind(
        count as usize, mapping as u64, same_list == JNI_TRUE, same_style == JNI_TRUE,
        active == JNI_TRUE, checked == JNI_TRUE,
    )) {
        Some(Admission::Query(next)) => next.bits() as jint,
        Some(Admission::Skip) | None => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxLoading_projectionInspectV1(
    _: *mut JNIEnv, _: jobject, ledger: jint, earlier: jint, available: jint, different: jint,
    changed: jboolean, prune_changed: jboolean,
) -> jlong {
    let (Some(state), Some(earlier)) = (Ledger::from_bits(ledger as u32), Ledger::from_bits(earlier as u32))
        else { return -1; };
    let plan = state.inspect(earlier, available as u32, different as u32, changed == JNI_TRUE, prune_changed == JNI_TRUE);
    jlong::from(plan.keep) | (jlong::from(plan.probe) << 12) |
        (jlong::from(plan.revised) << 24) | (jlong::from(plan.prune) << 36)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxLoading_projectionRefreshV1(
    _: *mut JNIEnv, _: jobject, ledger: jint, revised: jint, evicted: jint,
) -> jint {
    let Some(state) = Ledger::from_bits(ledger as u32) else { return -1; };
    state.refresh(revised as u32, evicted as u32).bits() as jint
}
