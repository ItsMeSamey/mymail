//! Stable IDs use the settings storage names, not Kotlin enum ordinals.
use jni_sys::{jboolean, jint, jobject, jstring, JNIEnv, JNI_TRUE};
use mail_backend::settings_session::swipe::{self, Action, Flags};
use std::ffi::{CStr, CString};
use std::ptr::null_mut;
use mail_backend::inbox_session::swipe as gesture;

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxSwipeHost_capture(
    _: *mut JNIEnv, _: jobject, dx: f32, dy: f32, slop: jint,
) -> jint {
    gesture::capture(dx, dy, slop)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxSwipeHost_displacement(
    _: *mut JNIEnv, _: jobject, dx: f32, allowed: jint, limit: jint,
) -> f32 {
    gesture::displacement(dx, allowed, limit)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxSwipeHost_release(
    _: *mut JNIEnv, _: jobject, dx: f32, captured: jint, current: jint,
    width: jint, threshold: f32, cancelled: jboolean, removes: jboolean,
) -> jint {
    gesture::release(dx, captured, current, width, threshold, cancelled == JNI_TRUE, removes == JNI_TRUE) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxSwipeHost_advance(
    _: *mut JNIEnv, _: jobject, phase: jint, current: jboolean, busy: jboolean,
) -> jint {
    gesture::advance(phase, current == JNI_TRUE, busy == JNI_TRUE) as jint
}

// Decode by Rust discriminant. The JVM resolves every enum name once at
// startup so reordering either enum cannot turn Archive into Delete.
const ACTIONS: [Action; 10] = [
    Action::None, Action::ToggleSelection, Action::ToggleRead, Action::ToggleStar,
    Action::Archive, Action::ArchiveDisabled, Action::ArchiveSetupArchiveFolder,
    Action::Delete, Action::Spam, Action::Move,
];

fn action(id: jint) -> Option<Action> {
    ACTIONS.get(id as usize).copied().filter(|a| *a as jint == id)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_core_common_action_SwipePolicy_decode(
    env: *mut JNIEnv, _owner: jobject, value: jstring, storage: jboolean,
) -> jint {
    if value.is_null() { return -1; }
    let jni = unsafe { &**env };
    // Both vocabularies are fixed ASCII. Reject invalid or oversized values.
    if unsafe { jni.GetStringLength.unwrap()(env, value) } > 32 { return -1; }
    let ptr = unsafe { jni.GetStringUTFChars.unwrap()(env, value, null_mut()) };
    if ptr.is_null() { return -1; }
    let result = unsafe { CStr::from_ptr(ptr) }.to_str().ok().and_then(|s| {
        if storage == JNI_TRUE { Action::from_storage(s) } else { swipe::parse(s) }
    });
    unsafe { jni.ReleaseStringUTFChars.unwrap()(env, value, ptr) };
    result.map_or(-1, |a| a as jint)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_core_common_action_SwipePolicy_choice(
    env: *mut JNIEnv, _owner: jobject, id: jint,
) -> jstring {
    let Some(a) = action(id) else { return null_mut() };
    let Ok(value) = CString::new(swipe::selected_value(a)) else { return null_mut() };
    unsafe { (**env).NewStringUTF.unwrap()(env, value.as_ptr()) }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_core_common_action_SwipePolicy_resolve(
    _env: *mut JNIEnv, _owner: jobject, left: jint, right: jint,
    pop3: jboolean, folder: jboolean, setup: jboolean,
) -> jint {
    let (Some(left), Some(right)) = (action(left), action(right)) else { return -1 };
    let bind = |a: Action| a.for_account(pop3 == JNI_TRUE, folder == JNI_TRUE, setup == JNI_TRUE) as jint;
    bind(left) | (bind(right) << 8)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_core_common_action_SwipePolicy_effect(
    _env: *mut JNIEnv, _owner: jobject, id: jint, outbox: jboolean, archived: jboolean,
) -> jint {
    use mail_backend::inbox_session::{swipe_effect, SwipeEffect};
    let Some(action) = action(id) else { return 0 };
    match swipe_effect(action, outbox == JNI_TRUE, archived == JNI_TRUE) {
        SwipeEffect::None => 0,
        SwipeEffect::ToggleSelection => -1,
        SwipeEffect::ArchiveUnavailable => -2,
        SwipeEffect::SetupArchive => -3,
        SwipeEffect::Row(bit) => bit,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxSelection_rowCommand(
    _env: *mut JNIEnv, _owner: jobject, request: jint, outbox: jboolean,
    row: jni_sys::jlong, capabilities: jni_sys::jlong,
) -> jint {
    use mail_backend::inbox_session::{row_action, RowDecision};
    let caps = u64::try_from(capabilities).ok();
    match row_action(request, outbox == JNI_TRUE, row as u64, caps) {
        RowDecision::Deny => 0,
        RowDecision::NeedCapabilities => -1,
        RowDecision::Perform(bit) => bit,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_core_common_action_SwipePolicy_project(
    _env: *mut JNIEnv, _owner: jobject, start: jint, live: jint, read: jboolean, starred: jboolean,
    now_read: jboolean, now_starred: jboolean, selected: jboolean,
    displacement: jni_sys::jfloat, threshold: jni_sys::jfloat,
) -> jint {
    let (Some(start), Some(live)) = (action(start), action(live)) else { return -1 };
    let flags = |read, star| Flags { read: read == JNI_TRUE, starred: star == JNI_TRUE };
    let Some(g) = start.gesture(live, flags(read, starred), flags(now_read, now_starred), selected == JNI_TRUE)
    else { return -1 };
    (start as jint)
        | ((g.toggled_icon as jint) << 8)
        | ((g.toggled_label as jint) << 9)
        | ((g.animate_out as jint) << 10)
        | ((g.consume_selection as jint) << 11)
        | (((displacement.abs() > threshold) as jint) << 12)
}
