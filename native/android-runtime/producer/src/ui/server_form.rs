use crate::arrays::Ints;
use jni_sys::*;
use smallthingz_native_ui::server_form::*;

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_MailServerFormPresentation_incomingNative(
    _: *mut JNIEnv, _: jobject, connection: jboolean, creating: jboolean, imap: jboolean,
    auto_namespace: jboolean, client_info: jboolean, custom: jboolean, oauth: jboolean,
    password: jboolean, secure: jboolean, certificate: jboolean,
) -> jint {
    stui_mail_server_form_v1_incoming(connection != 0, creating != 0, imap != 0, auto_namespace != 0,
        client_info != 0, custom != 0, oauth != 0, password != 0, secure != 0, certificate != 0) as jint
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_MailServerFormPresentation_outgoingNative(
    _: *mut JNIEnv, _: jobject, username: jboolean, password: jboolean, secure: jboolean, certificate: jboolean,
) -> jint {
    stui_mail_server_form_v1_credentials(username != 0, password != 0, secure != 0, certificate != 0) as jint
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_MailServerFormPresentation_choiceNative(
    _: *mut JNIEnv, _: jobject, visible: jboolean, enabled: jboolean, count: jint, sole: jboolean,
) -> jint {
    stui_mail_server_form_v1_choice(visible != 0, enabled != 0, count as u32, sole != 0) as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MailServerFormPresentation_groupRows(
    env: *mut JNIEnv, _: jobject, kinds: jintArray, identity_only: jboolean,
) {
    let Some(mut rows) = Ints::borrow(env, kinds) else { return };
    stui_mail_server_form_v1_groups(rows.ptr, rows.len as usize, identity_only != 0);
    rows.commit();
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MailServerFormPresentation_keyboardOrder(
    env: *mut JNIEnv, _: jobject, flags: jintArray, lost_focus: jint,
) -> jint {
    let Some(mut rows) = Ints::borrow(env, flags) else { return -1 };
    let focus = stui_mail_server_form_v1_keyboard(rows.ptr, rows.len as usize, lost_focus);
    rows.commit();
    focus
}
