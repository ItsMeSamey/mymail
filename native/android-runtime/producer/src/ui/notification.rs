use jni_sys::*;
use smallthingz_native_ui::mail_notification::*;

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeMailNotification_singleNative(
    _: *mut JNIEnv, _: jclass, order: jint, cutoff: jint, flags: jint,
) -> jint {
    st_mail_notification_single_v1(order as u32, cutoff, flags as u32) as jint
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeMailNotification_summaryNative(
    _: *mut JNIEnv, _: jclass, active: jint, total: jint, flags: jint,
) -> jlong {
    st_mail_notification_summary_v1(active as u32, total as u32, flags as u32) as jlong
}
