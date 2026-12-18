use jni_sys::{jboolean, jint, jintArray, jobject, JNIEnv, JNI_ABORT, JNI_TRUE};
use mail_backend::notification::selection::{arrival_slot, removal_slots};

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_notification_AndroidNotificationActions_layoutV1(
    env: *mut JNIEnv, _: jobject,
) -> jni_sys::jstring {
    let text: Vec<u16> = mail_backend::notification::actions::android_catalog().encode_utf16().collect();
    let jni = unsafe { &**env };
    unsafe { jni.NewString.unwrap()(env, text.as_ptr(), text.len() as jint) }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_notification_NotificationDataStore_arrivalV1(
    _: *mut JNIEnv, _: jobject, active: jint, hit: jint, overflow: jboolean,
) -> jint {
    arrival_slot(active as usize, hit, overflow == JNI_TRUE).unwrap_or(i32::MIN)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_notification_NotificationDataStore_removalV1(
    env: *mut JNIEnv, _: jobject, active: jint, count: jint, words: jintArray,
) -> jint {
    if words.is_null() { return 0; }
    let jni = unsafe { &**env };
    let n = unsafe { jni.GetArrayLength.unwrap()(env, words) } as usize;
    if n < 2 || n > isize::MAX as usize / 4 { return 0; }
    let ptr = unsafe { jni.GetIntArrayElements.unwrap()(env, words, std::ptr::null_mut()) };
    if ptr.is_null() { return 0; }
    let data = unsafe { std::slice::from_raw_parts_mut(ptr, n) };
    let used = removal_slots(active as usize, count as usize, data).unwrap_or(0);
    unsafe { jni.ReleaseIntArrayElements.unwrap()(env, words, ptr, if used > 0 { 0 } else { JNI_ABORT }) };
    used as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_settings_notificationactions_NotificationOrderNative_orderV1(
    _: *mut JNIEnv, _: jni_sys::jclass, state: jint, operation: jint, row: jint, value: jint,
) -> jint {
    mail_backend::settings_session::notifications::order_event(state as u32, operation, row, value) as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_notification_NotificationIds_layoutV1(
    env: *mut JNIEnv, _: jobject,
) -> jintArray {
    let jni = unsafe { &**env };
    let packet = mail_backend::notification::ids::android_id_layout();
    let length = packet.len() as jint;
    let array = unsafe { jni.NewIntArray.unwrap()(env, length) };
    if !array.is_null() {
        unsafe { jni.SetIntArrayRegion.unwrap()(env, array, 0, length, packet.as_ptr()) };
    }
    array
}
