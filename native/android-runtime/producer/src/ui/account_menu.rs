use crate::arrays::{Bytes, Ints};
use jni_sys::*;
use smallthingz_native_ui::abi::account_menu::*;

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeAccountMenu_project(
    env: *mut JNIEnv, _: jclass, handle: jlong, snapshot: jbyteArray, rows: jintArray,
) -> jlong {
    if snapshot.is_null() || rows.is_null() { return -1; }
    let Some(input) = Bytes::borrow(env, snapshot) else { return -4 };
    let Some(mut out) = Ints::borrow(env, rows) else { return -4 };
    let result = stui_mail_menu_v1_project(
        handle as u64, input.ptr.cast(), input.len as usize, out.ptr, out.len as usize,
    );
    if result.status != 0 { return -i64::from(result.status); }
    if result.update == 1 { out.commit(); }
    if handle == 0 { result.handle as jlong } else { result.update.into() }
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeAccountMenu_finish(
    _: *mut JNIEnv, _: jclass, handle: jlong, kind: jint, high: jlong, low: jlong, present: jboolean,
) -> jboolean {
    (stui_mail_menu_v1_finish(handle as u64, kind as u32, high as u64, low as u64, u32::from(present == JNI_TRUE)) != 0) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeAccountMenu_close(_: *mut JNIEnv, _: jclass, handle: jlong) {
    stui_mail_menu_v1_close(handle as u64);
}
