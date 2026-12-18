use jni_sys::*;
use smallthingz_native_ui::date_choice::*;

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeDateChoice_openNative(
    _: *mut JNIEnv, _: jclass, selected: jint,
) -> jlong {
    stui_mail_date_choice_v1_open(selected)
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeMailChoice_openNative(
    _: *mut JNIEnv, _: jclass, count: jint, selected: jint,
) -> jlong {
    stui_mail_choice_v1_open(count, selected)
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeDateChoice_eventNative(
    _: *mut JNIEnv, _: jclass, owner: jlong, event: jint, argument: jint,
) -> jint {
    stui_mail_date_choice_v1_event(owner, event, argument)
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeDateChoice_viewportNative(
    _: *mut JNIEnv, _: jclass, owner: jlong, above: jint, below: jint,
) -> jlong {
    stui_mail_date_choice_v1_viewport(owner, above, below) as jlong
}
