use crate::arrays::{Ints, Longs};
use jni_sys::*;
use smallthingz_native_ui::mail::folder_assignments::*;
use std::ptr::null_mut;

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_FolderAssignments_projectNative(
    env: *mut JNIEnv, _: jclass, assign: jboolean, shown: jboolean, expanded: jboolean,
    role: jint, toggle: jboolean, choices: jint, list: jint, output: jintArray,
) {
    let j = &**env;
    if output.is_null() || j.GetArrayLength.unwrap()(env, output) != 10 { return; }
    let mut frame = [0; 10];
    stui_mail_folder_assignments_v1_frame(assign != 0, shown != 0, expanded != 0, role as u8,
        toggle != 0, choices as u8, list as u8, frame.as_mut_ptr());
    j.SetIntArrayRegion.unwrap()(env, output, 0, 10, frame.as_ptr());
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_FolderAssignments_optionsNative(
    env: *mut JNIEnv, _: jclass, ids: jlongArray, loaded: jboolean, special: jboolean,
    has_automatic: jboolean, automatic: jlong, stored: jstring, enabled: jboolean, output: jintArray,
) -> jboolean {
    if ids.is_null() || stored.is_null() || output.is_null() { return JNI_FALSE; }
    let j = &**env;
    let Some(folders) = Longs::borrow(env, ids) else { return JNI_FALSE };
    let Some(mut rows) = Ints::borrow(env, output) else { return JNI_FALSE };
    let len = j.GetStringUTFLength.unwrap()(env, stored);
    if len < 0 { return JNI_FALSE; }
    let key = j.GetStringUTFChars.unwrap()(env, stored, null_mut());
    if key.is_null() { return JNI_FALSE; }
    let ok = stui_mail_folder_assignments_v1_options(
        folders.ptr, folders.len as usize, loaded != 0, special != 0, has_automatic != 0, automatic,
        key.cast(), len as usize, enabled != 0, rows.ptr, rows.len as usize,
    );
    j.ReleaseStringUTFChars.unwrap()(env, stored, key);
    if ok { rows.commit(); }
    ok as jboolean
}
